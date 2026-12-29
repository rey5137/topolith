package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import jakarta.servlet.ReadListener;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.web.error.ErrorPage;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.web.error.ErrorPageRegistrar;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.ServerRequest;

import io.micrometer.observation.ObservationRegistry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** M9.7: the internal target streams the request body to the target (D-156). */
class TargetRequestTest {
    @Test
    void ac_aud_31_failed_page_discards_pending_writer_and_headers() throws IOException {
        CapturedResponse response = new CapturedResponse(null);
        var headers = response.prepareErrorPage();
        response.setContentType("text/plain");
        response.setContentLength(100);
        response.getWriter().write("partial");
        response.restoreErrorStatus(500, headers);
        assertEquals(500, response.status());
        assertEquals(0, response.body().readAllBytes().length);
        assertEquals(0, response.headers().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-global", "no-dispatcher", "no-dispatcher-failure", "throws", "send-error",
            "set-status"})
    void ac_aud_31_error_dispatch_status(String page) throws Exception {
        MockHttpServletRequest servlet = new MockHttpServletRequest("GET", "/api/mobile/order/bytes") {
            @Override
            public RequestDispatcher getRequestDispatcher(String path) {
                boolean initial = path.equals("/mobile/order/bytes");
                if (!initial) {
                    assertEquals("/page", path);
                    if (page.startsWith("no-dispatcher")) {
                        return null;
                    }
                }
                return new RequestDispatcher() {
                    @Override
                    public void forward(ServletRequest request, ServletResponse response) throws IOException {
                        var http = (HttpServletResponse) response;
                        if (initial) {
                            if (page.equals("no-dispatcher-failure")) {
                                http.setContentType("text/plain");
                                http.setContentLength(100);
                                http.getWriter().write("partial");
                                throw new IOException("target failed");
                            }
                            http.setHeader("X-Target", "original");
                            http.setContentType("text/plain");
                            http.setContentLength(100);
                            http.sendError(503);
                        } else if (page.equals("send-error")) {
                            http.addHeader("X-Target", "appended");
                            http.setHeader("X-Page", "added");
                            http.sendError(404);
                        } else {
                            http.setStatus(418);
                            if (page.equals("throws")) {
                                http.setHeader("X-Target", "overwritten");
                                throw new IOException("page failed");
                            }
                        }
                    }

                    @Override
                    public void include(ServletRequest request, ServletResponse response) {
                        throw new UnsupportedOperationException();
                    }
                };
            }
        };
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("pages", (ErrorPageRegistrar) registry -> {
            if (!page.equals("no-global")) {
                registry.addErrorPages(new ErrorPage("/first"), new ErrorPage("/page"));
            }
            registry.addErrorPages(new ErrorPage(IOException.class, "/exception"));
        });
        InternalGatewayTarget target = new InternalGatewayTarget(
                beans.getBeanProvider(HttpHeadersFilter.RequestHttpHeadersFilter.class),
                beans.getBeanProvider(HttpHeadersFilter.ResponseHttpHeadersFilter.class),
                beans.getBeanProvider(ObservationRegistry.class), new DefaultServerRequestObservationConvention(), 0,
                beans.getBeanProvider(ErrorPageRegistrar.class));
        target.onApplicationEvent(null);
        var request = ServerRequest.create(servlet, List.of(new ByteArrayHttpMessageConverter()));
        var response = target.handler(new GatewayRoute("mobile", "order", Mode.INTERNAL, "/api/mobile/order",
                "/mobile/order")).handle(request);
        if (page.equals("no-dispatcher-failure")) {
            assertEquals(500, response.statusCode().value());
            assertEquals(0, response.headers().size());
        } else {
            assertEquals(page.equals("set-status") ? 418 : 503, response.statusCode().value());
            assertEquals(List.of("original"), response.headers().get("X-Target"));
            if (!page.equals("set-status")) {
                assertEquals(1, response.headers().size());
            }
        }
        if (!page.equals("set-status")) {
            InputStream body = MvcUtils.getAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR);
            assertEquals(0, body.readAllBytes().length);
        }
    }

    @Test
    void ac_aud_18_the_internal_target_reads_no_request_byte_before_the_forward() throws Exception {
        byte[] body = new byte[1024 * 1024];
        new Random(3).nextBytes(body);
        AtomicLong read = new AtomicLong();
        AtomicLong atForward = new AtomicLong(-1);
        byte[][] received = new byte[1][];
        MockHttpServletRequest servlet = new MockHttpServletRequest("POST", "/api/mobile/order/bytes") {
            private final ByteArrayInputStream in = new ByteArrayInputStream(body);

            @Override
            public ServletInputStream getInputStream() {
                return new ServletInputStream() {
                    @Override
                    public int read() {
                        int b = in.read();
                        read.addAndGet(b < 0 ? 0 : 1);
                        return b;
                    }

                    @Override
                    public boolean isFinished() {
                        return in.available() == 0;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public void setReadListener(ReadListener listener) {
                    }
                };
            }

            @Override
            public RequestDispatcher getRequestDispatcher(String path) {
                return new RequestDispatcher() {
                    @Override
                    public void forward(ServletRequest request, ServletResponse response) throws IOException {
                        assertEquals("/mobile/order/bytes", path);
                        atForward.set(read.get());
                        received[0] = request.getInputStream().readAllBytes();
                    }

                    @Override
                    public void include(ServletRequest request, ServletResponse response) {
                        throw new UnsupportedOperationException();
                    }
                };
            }
        };
        servlet.setContentType("application/octet-stream");
        servlet.addHeader("Content-Length", body.length);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        InternalGatewayTarget target = new InternalGatewayTarget(
                beans.getBeanProvider(HttpHeadersFilter.RequestHttpHeadersFilter.class),
                beans.getBeanProvider(HttpHeadersFilter.ResponseHttpHeadersFilter.class),
                beans.getBeanProvider(ObservationRegistry.class), new DefaultServerRequestObservationConvention(), 0,
                beans.getBeanProvider(ErrorPageRegistrar.class));
        var response = target.handler(new GatewayRoute("mobile", "order", Mode.INTERNAL, "/api/mobile/order",
                "/mobile/order")).handle(ServerRequest.create(servlet, List.of(new ByteArrayHttpMessageConverter())));
        assertEquals(0, atForward.get());
        assertArrayEquals(body, received[0]);
        assertEquals(200, response.statusCode().value());
    }
}
