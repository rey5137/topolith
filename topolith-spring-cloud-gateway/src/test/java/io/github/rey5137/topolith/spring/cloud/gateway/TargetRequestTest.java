package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.ByteArrayInputStream;
import java.io.IOException;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.web.error.ErrorPageRegistrar;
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
                beans.getBeanProvider(ErrorPageRegistrar.class), "/error");
        var response = target.handler(new GatewayRoute("mobile", "order", Mode.INTERNAL, "/api/mobile/order",
                "/mobile/order")).handle(ServerRequest.create(servlet, List.of(new ByteArrayHttpMessageConverter())));
        assertEquals(0, atForward.get());
        assertArrayEquals(body, received[0]);
        assertEquals(200, response.statusCode().value());
    }
}
