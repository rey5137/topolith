package io.github.rey5137.topolith.spring.boot;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TestRecordingHeaderTest {
    @Test
    void ac_test_40_stripping_preserves_streaming_and_does_not_buffer_body() throws Exception {
        class StreamingRequest implements org.springframework.http.client.ClientHttpRequest,
                org.springframework.http.StreamingHttpOutputMessage {
            final org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
            Body body;
            boolean executed;
            @Override public org.springframework.http.HttpHeaders getHeaders() { return headers; }
            @Override public org.springframework.http.HttpMethod getMethod() {
                return org.springframework.http.HttpMethod.POST;
            }
            @Override public URI getURI() { return URI.create("http://localhost/upload"); }
            @Override public java.util.Map<String, Object> getAttributes() { return java.util.Map.of(); }
            @Override public java.io.OutputStream getBody() { throw new AssertionError("body must remain deferred"); }
            @Override public void setBody(Body body) { this.body = body; }
            @Override public org.springframework.http.client.ClientHttpResponse execute() {
                executed = true;
                assertNull(headers.getFirst(TestRecordingHeader.NAME));
                return null;
            }
        }
        var target = new StreamingRequest();
        target.headers.set(TestRecordingHeader.NAME, "token");
        var factory = TestRecordingHeader.strip((uri, method) -> target);
        var request = factory.createRequest(target.getURI(), target.getMethod());
        var streaming = org.junit.jupiter.api.Assertions.assertInstanceOf(
                org.springframework.http.StreamingHttpOutputMessage.class, request);
        org.springframework.http.StreamingHttpOutputMessage.Body body = output -> output.write(42);
        streaming.setBody(body);
        org.junit.jupiter.api.Assertions.assertSame(body, target.body);
        org.junit.jupiter.api.Assertions.assertFalse(target.executed);
        request.execute();
        org.junit.jupiter.api.Assertions.assertTrue(target.executed);
    }

    @Test
    void ac_test_40_outbound_requests_strip_recording_header_before_redirect() throws Exception {
        var firstHeader = new AtomicReference<String>();
        var secondHeader = new AtomicReference<String>();
        var visits = new AtomicInteger();
        HttpServer destination = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer source = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            destination.createContext("/end", exchange -> {
                visits.incrementAndGet();
                secondHeader.set(exchange.getRequestHeaders().getFirst(TestRecordingHeader.NAME));
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            destination.start();
            source.createContext("/start", exchange -> {
                visits.incrementAndGet();
                firstHeader.set(exchange.getRequestHeaders().getFirst(TestRecordingHeader.NAME));
                exchange.getResponseHeaders().set("Location",
                        "http://127.0.0.1:" + destination.getAddress().getPort() + "/end");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            source.start();
            var factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(3000);
            factory.setReadTimeout(3000);
            URI start = URI.create("http://127.0.0.1:" + source.getAddress().getPort() + "/start");
            client(factory).get().uri(start).retrieve().toBodilessEntity();
            assertEquals("opaque-token", firstHeader.get());
            assertEquals("opaque-token", secondHeader.get());
            client(TestRecordingHeader.strip(factory)).get().uri(start).retrieve().toBodilessEntity();
            assertEquals(4, visits.get());
            assertNull(firstHeader.get());
            assertNull(secondHeader.get());
        } finally {
            source.stop(0);
            destination.stop(0);
        }
    }

    @Test
    void ac_test_40_loopback_and_external_clients_strip_recording_header() throws Exception {
        var header = new AtomicReference<String>();
        var visits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/", exchange -> {
                visits.incrementAndGet();
                header.set(exchange.getRequestHeaders().getFirst(TestRecordingHeader.NAME));
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            server.start();
            var env = new MockEnvironment().withProperty("server.address", "127.0.0.1")
                    .withProperty(ExternalClientProperties.groupPrefix("wallet") + "base-url",
                            "http://127.0.0.1:" + server.getAddress().getPort());
            var loopback = new LoopbackEndpoints(env);
            var loopbackBuilder = RestClient.builder();
            loopback.install("wallet", loopbackBuilder, new SimpleClientHttpRequestFactory());
            loopback.listen(server.getAddress().getPort(), "");
            client(loopbackBuilder).get().uri("/start").retrieve().toBodilessEntity();
            assertEquals(1, visits.get());
            assertNull(header.get());

            var external = new ExternalClientEndpoints(env, null, null);
            var externalBuilder = RestClient.builder();
            external.install("wallet", externalBuilder, HttpClientSettings.defaults(),
                    ClientHttpRequestFactoryBuilder.simple());
            client(externalBuilder).get().uri("/start").retrieve().toBodilessEntity();
            assertEquals(2, visits.get());
            assertNull(header.get());
        } finally {
            server.stop(0);
        }
    }

    private RestClient client(org.springframework.http.client.ClientHttpRequestFactory factory) {
        return client(RestClient.builder().requestFactory(factory));
    }

    private RestClient client(RestClient.Builder builder) {
        return builder.requestInterceptor((request, body, execution) -> {
            request.getHeaders().set(TestRecordingHeader.NAME, "opaque-token");
            return execution.execute(request, body);
        }).build();
    }
}
