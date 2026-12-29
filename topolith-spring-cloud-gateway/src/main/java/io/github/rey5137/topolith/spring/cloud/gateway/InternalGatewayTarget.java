package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.handler.GatewayServerResponse;
import org.springframework.boot.web.error.ErrorPage;
import org.springframework.boot.web.error.ErrorPageRegistrar;
import org.springframework.boot.web.error.ErrorPageRegistry;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerHttpObservationDocumentation;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationConvention;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.filter.ServerHttpObservationFilter;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The internal target (R-AUD-03, R-AUD-05, D-156 to D-158): it forwards a {@link TargetRequest} built from the final
 * request to the source path in this host, into a {@link CapturedResponse}, and answers with the captured response
 * as SCG's proxy does, the body in SCG's client-response stream attribute and the headers through SCG's response
 * header filters, so the response-side filters work as with an HTTP target. A multipart request answers 415: it
 * cannot be parsed again from a consumed stream. The target sees the final headers through SCG's request header
 * filters. A target that sends an error or fails before committing its response gets the host's error page, when it
 * has one, as from the HTTP target's container; one that fails after answers as a broken
 * connection, 502. A target that starts asynchronous processing, which a forward cannot wait for, answers 502. The
 * forward records one {@code http.server.requests} observation when the host has an observation registry.
 */
final class InternalGatewayTarget implements GatewayTarget, ApplicationListener<ContextRefreshedEvent> {
    private static final Logger LOG = LoggerFactory.getLogger(InternalGatewayTarget.class);

    private static final ServerRequestObservationConvention DEFAULT_CONVENTION =
            new DefaultServerRequestObservationConvention();
    /** Tomcat's request attributes for the type and path of the next dispatch, as its error page handling sets. */
    private static final String DISPATCHER_TYPE = "org.apache.catalina.core.DISPATCHER_TYPE";
    private static final String DISPATCHER_PATH = "org.apache.catalina.core.DISPATCHER_REQUEST_PATH";

    private final ObjectProvider<HttpHeadersFilter.RequestHttpHeadersFilter> requestHeaderFilters;
    private final ObjectProvider<HttpHeadersFilter.ResponseHttpHeadersFilter> responseFilters;
    private final ObjectProvider<ErrorPageRegistrar> errorPageRegistrars;
    private final ObjectProvider<ObservationRegistry> registry;
    private final ServerRequestObservationConvention convention;
    private final long maxFormSize;
    private volatile List<HttpHeadersFilter.RequestHttpHeadersFilter> requestFilters = List.of();
    private volatile List<HttpHeadersFilter.ResponseHttpHeadersFilter> filters = List.of();
    private volatile String errorPath;
    private volatile ObservationRegistry observations;

    /**
     * @param convention the server request convention Boot's observation filter uses
     * @param maxFormSize Tomcat's {@code max-http-form-post-size} in bytes, negative for no limit, {@code 0} when
     *     SCG's form filter keeps form bodies as bodies
     */
    InternalGatewayTarget(ObjectProvider<HttpHeadersFilter.RequestHttpHeadersFilter> requestHeaderFilters,
            ObjectProvider<HttpHeadersFilter.ResponseHttpHeadersFilter> responseFilters,
            ObjectProvider<ObservationRegistry> registry, ServerRequestObservationConvention convention,
            long maxFormSize, ObjectProvider<ErrorPageRegistrar> errorPageRegistrars) {
        this.requestHeaderFilters = requestHeaderFilters;
        this.errorPageRegistrars = errorPageRegistrars;
        this.responseFilters = responseFilters;
        this.registry = registry;
        this.convention = convention;
        this.maxFormSize = maxFormSize;
    }

    @Override
    public HandlerFunction<ServerResponse> handler(GatewayRoute route) {
        PathContainer prefix = PathContainer.parsePath(route.clientPrefix());
        return request -> {
            String type = request.headers().firstHeader(HttpHeaders.CONTENT_TYPE);
            if (type != null && type.toLowerCase(Locale.ROOT).startsWith("multipart/")) {
                LOG.warn("Gateway audience '{}' answered 415 to a multipart request for internal module '{}': a "
                        + "multipart body cannot be parsed again in-process.", route.audience(), route.module());
                return ServerResponse.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).build();
            }
            HttpServletRequest servlet = request.servletRequest();
            String path = HttpGatewayTarget.servletPrefix(request)
                    + HttpGatewayTarget.sourcePath(request, route, prefix);
            RequestDispatcher dispatcher = servlet.getRequestDispatcher(path);
            if (dispatcher == null) {
                return ServerResponse.status(HttpStatus.BAD_REQUEST).build(); // a path no container accepts
            }
            TargetRequest target = new TargetRequest(request, headers(request, servlet.getContextPath() + path),
                    maxFormSize);
            CapturedResponse captured =
                    new CapturedResponse(servlet.getServletContext().getResponseCharacterEncoding());
            try {
                target.resetFilterMarkers();
                Throwable failure = forward(dispatcher, target, captured);
                if (servlet.isAsyncStarted()) {
                    servlet.getAsyncContext().complete();
                    LOG.error("Internal module '{}' started asynchronous processing on gateway audience '{}', which "
                            + "an in-process target cannot wait for (TL0062).", route.module(), route.audience());
                    return ServerResponse.status(HttpStatus.BAD_GATEWAY).build();
                }
                if (failure != null) {
                    LOG.error("Internal module '{}' failed on gateway audience '{}'.", route.module(), route.audience(),
                            failure);
                    if (captured.isCommitted()) {
                        throw new ResourceAccessException("internal module '" + route.module() + "' failed after it "
                                + "committed its response", failure instanceof IOException io ? io
                                        : new IOException(failure));
                    }
                }
                if (failure != null || captured.errorSent()) {
                    errorPage(servlet, target, captured, servlet.getContextPath() + path, failure, errorPath);
                }
            } finally {
                target.restoreAttributes();
            }
            return answer(request, captured);
        };
    }

    /**
     * The final request's headers through SCG's request header filters, as SCG's proxy sends them to an HTTP target
     * (forwarded headers, hop-by-hop headers removed); the Host stays, as the forward stays on this host.
     */
    private HttpHeaders headers(ServerRequest request, String uri) {
        ServerRequest hop = ServerRequest.from(request)
                .uri(UriComponentsBuilder.fromUri(request.uri()).replacePath(uri).build(true).toUri()).build();
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(request.headers().asHttpHeaders());
        for (HttpHeadersFilter.RequestHttpHeadersFilter filter : requestFilters) {
            headers = filter.apply(headers, hop);
        }
        String host = request.headers().firstHeader(HttpHeaders.HOST);
        if (host != null) {
            headers.set(HttpHeaders.HOST, host);
        }
        return headers;
    }

    /**
     * The forward to the target, observed as Boot observes a request on the HTTP target hop: its server observation
     * filter does not run on a forward. The failure the forward ends with, if any, answers 500.
     */
    private Throwable forward(RequestDispatcher dispatcher, TargetRequest target, CapturedResponse captured) {
        ObservationRegistry registry = observations;
        Observation observation = null;
        if (registry != null) {
            ServerRequestObservationContext context = new ServerRequestObservationContext(target, captured);
            target.setAttribute(ServerHttpObservationFilter.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE, context);
            observation = ServerHttpObservationDocumentation.HTTP_SERVLET_SERVER_REQUESTS
                    .observation(convention, DEFAULT_CONVENTION, () -> context, registry).start();
        }
        Throwable failure = null;
        try (Observation.Scope scope = observation == null ? null : observation.openScope()) {
            dispatcher.forward(target, captured);
        } catch (ServletException | IOException | RuntimeException e) {
            failure = e instanceof ServletException servlet && servlet.getRootCause() != null
                    ? servlet.getRootCause() : e;
            if (!captured.isCommitted()) {
                captured.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            }
            if (observation != null) {
                observation.error(failure);
            }
        } finally {
            if (observation != null) {
                observation.stop();
            }
        }
        return failure;
    }

    /**
     * The host's error page for a target that sent an error or failed, dispatched as Tomcat dispatches it after the
     * HTTP target hop: an {@code ERROR} dispatch with the servlet error attributes, so the client gets the same
     * status and body in both placements (R-AUD-05).
     */
    private void errorPage(HttpServletRequest servlet, TargetRequest target, CapturedResponse captured, String uri,
            Throwable failure, String errorPath) {
        if (captured.isCommitted()) {
            return;
        }
        RequestDispatcher dispatcher = errorPath == null ? null : servlet.getRequestDispatcher(errorPath);
        HttpHeaders targetHeaders = captured.prepareErrorPage();
        if (dispatcher == null) {
            captured.setContentType(null);
            return;
        }
        target.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, captured.status());
        target.setAttribute(RequestDispatcher.ERROR_MESSAGE, failure != null ? failure.getMessage()
                : captured.errorMessage() == null ? "" : captured.errorMessage());
        target.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, uri);
        target.setAttribute(RequestDispatcher.ERROR_QUERY_STRING, target.getQueryString());
        target.setAttribute(RequestDispatcher.ERROR_METHOD, target.getMethod());
        target.setAttribute(RequestDispatcher.ERROR_SERVLET_NAME, servlet.getHttpServletMapping().getServletName());
        if (failure != null) {
            target.setAttribute(RequestDispatcher.ERROR_EXCEPTION, failure);
            target.setAttribute(RequestDispatcher.ERROR_EXCEPTION_TYPE, failure.getClass());
        }
        target.setAttribute(DISPATCHER_TYPE, DispatcherType.ERROR);
        target.setAttribute(DISPATCHER_PATH, errorPath);
        int status = captured.status();
        try {
            dispatcher.forward(target, captured);
        } catch (ServletException | IOException | RuntimeException e) {
            captured.restoreErrorStatus(status, targetHeaders);
            LOG.error("The error page {} failed for an internal gateway target.", errorPath, e);
            return;
        }
        if (captured.errorSent()) {
            captured.restoreErrorStatus(status, targetHeaders);
        }
    }

    private ServerResponse answer(ServerRequest request, CapturedResponse captured) {
        MvcUtils.putAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, captured.body());
        ServerResponse response = GatewayServerResponse.status(captured.status()).build((ignored, servlet) -> {
            InputStream body = MvcUtils.getAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR);
            if (body != null) {
                body.transferTo(servlet.getOutputStream());
            }
            return null;
        });
        HttpHeaders headers = captured.headers();
        for (HttpHeadersFilter.ResponseHttpHeadersFilter filter : filters) {
            headers = filter.apply(headers, response);
        }
        response.headers().putAll(headers);
        return response;
    }

    /**
     * SCG's header filters, the observation registry and the global error page, read on refresh as SCG's
     * proxy reads its filters.
     */
    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        requestFilters = requestHeaderFilters.orderedStream().toList();
        filters = responseFilters.orderedStream().toList();
        var pages = new LinkedHashSet<ErrorPage>();
        ErrorPageRegistry collector = added -> pages.addAll(List.of(added));
        errorPageRegistrars.orderedStream().forEach(registrar -> registrar.registerErrorPages(collector));
        errorPath = pages.stream().filter(ErrorPage::isGlobal).map(ErrorPage::getPath)
                .reduce((first, last) -> last).orElse(null);
        observations = registry.getIfAvailable();
    }
}
