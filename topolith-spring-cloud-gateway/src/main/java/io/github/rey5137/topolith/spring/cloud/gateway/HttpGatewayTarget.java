package io.github.rey5137.topolith.spring.cloud.gateway;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.DispatcherServletMapping;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import io.github.rey5137.topolith.spring.boot.internal.Outcomes;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction;
import org.springframework.cloud.gateway.server.mvc.handler.RestClientProxyExchange;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.PathContainer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The loopback and external target (R-AUD-03, D-152): SCG Server MVC's proxy handler over the module's own client
 * from {@link GatewayTargets}, so the module's endpoint, timeouts and loopback faults apply and SCG's header filters
 * and response attributes stay as for its own proxy. A service id is resolved per request through Spring Cloud
 * LoadBalancer. SCG's {@code http()} handler is not used: it shares one client across routes.
 */
final class HttpGatewayTarget implements GatewayTarget, ApplicationListener<ContextRefreshedEvent> {
    private static final String ENDPOINT = HttpGatewayTarget.class.getName() + ".endpoint";

    private final GatewayTargets targets;
    private final ObjectProvider<HttpHeadersFilter.RequestHttpHeadersFilter> requestFilters;
    private final ObjectProvider<HttpHeadersFilter.ResponseHttpHeadersFilter> responseFilters;
    private final GatewayMvcProperties properties;
    private final ObjectProvider<LoadBalancerClient> balancer;
    private final List<ProxyExchangeHandlerFunction> proxies = new CopyOnWriteArrayList<>();
    private final GatewayBypass bypass;

    HttpGatewayTarget(GatewayTargets targets,
            ObjectProvider<HttpHeadersFilter.RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<HttpHeadersFilter.ResponseHttpHeadersFilter> responseFilters,
            GatewayMvcProperties properties, ObjectProvider<LoadBalancerClient> balancer, GatewayBypass bypass) {
        this.targets = targets;
        this.requestFilters = requestFilters;
        this.responseFilters = responseFilters;
        this.properties = properties;
        this.balancer = balancer;
        this.bypass = bypass;
    }

    @Override
    public HandlerFunction<ServerResponse> handler(GatewayRoute route) {
        GatewayTargets.HttpTarget target = targets.http(route);
        RestClientProxyExchange exchange = new RestClientProxyExchange(target.client(), properties) {
            @Override
            public ServerResponse exchange(Request request) {
                HttpHeaders headers = new HttpHeaders();
                headers.putAll(request.getHeaders());
                headers.remove(GatewayBypass.HEADER);
                if (route.mode() == Mode.LOOPBACK) {
                    bypass.authorize(headers);
                }
                RequestBuilder copy = request(request.getServerRequest()).uri(request.getUri())
                        .method(request.getMethod()).headers(headers);
                request.getResponseConsumers().forEach(copy::responseConsumer);
                return super.exchange(copy.build());
            }
        };
        ProxyExchangeHandlerFunction proxy = new ProxyExchangeHandlerFunction(
                exchange, requestFilters, responseFilters,
                request -> (URI) request.attribute(ENDPOINT).orElseThrow());
        proxies.add(proxy);
        PathContainer prefix = PathContainer.parsePath(route.clientPrefix());
        return request -> {
            URI base = target.base().get();
            if (base == null) {
                throw new ResourceAccessException("loopback module '" + route.module() + "' was called before the "
                        + "server listens", new ConnectException("the server does not listen yet"));
            }
            String basePath = base.getRawPath() == null ? "" : base.getRawPath().replaceAll("/+$", "");
            URI uri = UriComponentsBuilder.fromUri(request.uri())
                    .replacePath(basePath + sourcePath(request, route, prefix)).build(true).toUri();
            ServerRequest copy = ServerRequest.from(request).uri(uri).build();
            ServerRequest rewritten = (ServerRequest) Proxy.newProxyInstance(ServerRequest.class.getClassLoader(),
                    new Class<?>[] {ServerRequest.class}, (ignored, method, args) -> {
                        if (method.getName().equals("attributes")) {
                            return request.attributes();
                        }
                        if (method.getName().equals("attribute")) {
                            return request.attribute((String) args[0]);
                        }
                        try {
                            return method.invoke(copy, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            rewritten.attributes().put(ENDPOINT, "lb".equalsIgnoreCase(base.getScheme())
                    ? instance(base.getAuthority()) : base);
            return proxy.handle(rewritten);
        };
    }

    /**
     * The raw path within the dispatcher servlet that {@code request} reaches at the target: the route's source
     * prefix and the rest after the client prefix. The servlet path ({@code spring.mvc.servlet.path}) is no part of
     * it, as Spring MVC parses the path (D-165). A path a filter rewrote is kept whole.
     */
    static String sourcePath(ServerRequest request, GatewayRoute route, PathContainer prefix) {
        String original = request.servletRequest().getRequestURI();
        String rawPath = request.uri().getRawPath();
        String base = request.servletRequest().getContextPath() + servletPrefix(request);
        String withinServlet = !base.isEmpty() && rawPath.startsWith(base + "/")
                ? rawPath.substring(base.length()) : rawPath;
        PathContainer path = PathContainer.parsePath(withinServlet);
        return route.sourcePrefix() + (rawPath.equals(original) ? rest(path, prefix) : withinServlet);
    }

    /** The dispatcher servlet's path prefix ({@code spring.mvc.servlet.path}), {@code ""} when it serves the root. */
    static String servletPrefix(ServerRequest request) {
        return DispatcherServletMapping.servletPath(request.servletRequest()); // the router runs only in the dispatcher
    }

    /**
     * The raw rest of {@code path} after {@code prefix}, matched as the route's pattern matches: segment by segment,
     * decoded and without {@code ;} parameters, so {@code /api/m%6Fbile;v=1/order/x} loses {@code /api/mobile/order}.
     * A path whose leading segments no longer match (a filter rewrote it) is kept whole.
     */
    static String rest(PathContainer path, PathContainer prefix) {
        List<PathContainer.Element> elements = path.elements();
        List<PathContainer.Element> expected = prefix.elements();
        if (elements.size() < expected.size()) {
            return path.value();
        }
        for (int i = 0; i < expected.size(); i++) {
            PathContainer.Element element = elements.get(i);
            PathContainer.Element want = expected.get(i);
            boolean same = element instanceof PathContainer.PathSegment segment
                    ? want instanceof PathContainer.PathSegment wanted
                            && segment.valueToMatch().equals(wanted.valueToMatch())
                    : want instanceof PathContainer.Separator;
            if (!same) {
                return path.value();
            }
        }
        return path.subPath(expected.size()).value();
    }

    /** One instance of {@code serviceId}, as Spring Cloud LoadBalancer chooses it (R-EXT-02). */
    private URI instance(String serviceId) {
        LoadBalancerClient client = balancer.getIfAvailable();
        ServiceInstance instance = client == null ? null : client.choose(serviceId);
        if (instance == null) {
            throw new IllegalStateException(Outcomes.NO_INSTANCES + " " + serviceId);
        }
        return instance.getUri();
    }

    /** SCG's proxy handler reads its header filters on refresh, as when it is a bean. */
    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        proxies.forEach(proxy -> proxy.onApplicationEvent(event));
    }
}
