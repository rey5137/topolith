package io.github.rey5137.topolith.spring.test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingRedirectTest {
    private static final String HEADER = RecordingServletFilter.HEADER;

    private static org.springframework.http.client.JdkClientHttpRequestFactory followingFactory() {
        return new org.springframework.http.client.JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder()
                .followRedirects(java.net.http.HttpClient.Redirect.ALWAYS).build());
    }

    private static org.springframework.http.client.reactive.JdkClientHttpConnector followingConnector() {
        return new org.springframework.http.client.reactive.JdkClientHttpConnector(java.net.http.HttpClient.newBuilder()
                .followRedirects(java.net.http.HttpClient.Redirect.ALWAYS).build());
    }

    @Test
    void ac_test_40_guards_replay_307_bodies_rewrite_302_and_bound_redirect_loops() throws Exception {
        try (var fixture = new RedirectHost()) {
            var rest = new RestTemplate(new RecordingRedirectRequestFactory(() -> fixture.uri, followingFactory()));
            var reactive = WebClient.builder().clientConnector(
                        new RecordingRedirectConnector(() -> fixture.uri, followingConnector()))
                    .defaultHeader(HEADER, "opaque").build();
            for (int status : List.of(302, 307)) {
                var headers = new org.springframework.http.HttpHeaders();
                headers.set(HEADER, "opaque");
                assertEquals("done", rest.exchange(fixture.uri.resolve("/redirect?" + status), HttpMethod.POST,
                        new org.springframework.http.HttpEntity<>("payload", headers), String.class).getBody());
                assertEquals("done", reactive.post().uri(fixture.uri.resolve("/redirect?" + status))
                        .bodyValue("payload").retrieve().bodyToMono(String.class).block(Duration.ofSeconds(10)));
                var expected = status == 302 ? "GET::opaque" : "POST:payload:opaque";
                assertEquals(List.of(expected, expected), List.copyOf(fixture.seen));
                fixture.seen.clear();
            }
            assertThrows(org.springframework.web.client.ResourceAccessException.class,
                    () -> rest.getForObject(fixture.uri.resolve("/loop"), String.class));
            assertEquals(11, fixture.loops.get());
            fixture.loops.set(0);
            var failure = assertThrows(org.springframework.web.reactive.function.client.WebClientRequestException.class,
                    () -> reactive.get().uri(fixture.uri.resolve("/loop")).retrieve().toBodilessEntity()
                            .block(Duration.ofSeconds(10)));
            assertTrue(failure.getMessage().contains("redirect limit exceeded"), failure.getMessage());
            assertEquals(11, fixture.loops.get());
        }
    }

    @Test
    void ac_test_40_guards_never_restore_token_after_leaving_test_host() throws Exception {
        try (var fixture = new RedirectHost()) {
            var outside = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            outside.createContext("/", exchange -> {
                fixture.seen.add("outside:" + exchange.getRequestHeaders().getFirst(HEADER));
                exchange.getResponseHeaders().set("Location", fixture.uri.resolve("/done").toString());
                exchange.sendResponseHeaders(307, -1);
                exchange.close();
            });
            outside.start();
            try {
                fixture.destination = URI.create("http://localhost:" + outside.getAddress().getPort() + "/");
                var rest = new RestTemplate(new RecordingRedirectRequestFactory(() -> fixture.uri, followingFactory()));
                rest.getInterceptors().add((request, body, next) -> {
                    request.getHeaders().set(HEADER, "opaque");
                    return next.execute(request, body);
                });
                assertEquals("done", rest.getForObject(fixture.uri.resolve("/redirect?307"), String.class));
                var reactive = WebClient.builder().clientConnector(
                        new RecordingRedirectConnector(() -> fixture.uri, followingConnector()))
                        .defaultHeader(HEADER, "opaque").build();
                assertEquals("done", reactive.get().uri(fixture.uri.resolve("/redirect?307")).retrieve()
                        .bodyToMono(String.class).block(Duration.ofSeconds(10)));
                assertEquals(List.of("outside:null", "GET::null", "outside:null", "GET::null"), fixture.seen);
            } finally { outside.stop(0); }
        }
    }

    @Test
    void ac_test_40_guards_keep_no_follow_policy_and_transport_timeouts() throws Exception {
        var jdk = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(61)).build();
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(jdk);
        factory.setReadTimeout(Duration.ofSeconds(62));
        var blocking = RecordingTransports.blocking(factory);
        assertEquals(java.net.http.HttpClient.Redirect.NEVER, blocking.redirects());
        assertSame(jdk, RecordingTransports.field(blocking.transport(), "httpClient"));
        assertEquals(Duration.ofSeconds(62), RecordingTransports.field(blocking.transport(), "readTimeout"));
        var connector = new org.springframework.http.client.reactive.JdkClientHttpConnector(jdk);
        connector.setReadTimeout(Duration.ofSeconds(63));
        var reactive = RecordingTransports.reactive(connector);
        assertEquals(java.net.http.HttpClient.Redirect.NEVER, reactive.redirects());
        assertSame(jdk, RecordingTransports.field(reactive.transport(), "httpClient"));
        assertEquals(Duration.ofSeconds(63), RecordingTransports.field(reactive.transport(), "readTimeout"));
        var following = new org.springframework.http.client.JdkClientHttpRequestFactory(java.net.http.HttpClient
                .newBuilder().connectTimeout(Duration.ofSeconds(64))
                .followRedirects(java.net.http.HttpClient.Redirect.NORMAL).build());
        following.setReadTimeout(Duration.ofSeconds(65));
        var copied = RecordingTransports.blocking(following);
        var http = (java.net.http.HttpClient) RecordingTransports.field(copied.transport(), "httpClient");
        assertEquals(Duration.ofSeconds(64), http.connectTimeout().orElseThrow());
        assertEquals(Duration.ofSeconds(65), RecordingTransports.field(copied.transport(), "readTimeout"));
        try (var fixture = new RedirectHost()) {
            var rest = new RestTemplate(new RecordingRedirectRequestFactory(() -> fixture.uri, factory));
            assertEquals(302, rest.getForEntity(fixture.uri.resolve("/redirect?302"), String.class)
                    .getStatusCode().value());
            var web = WebClient.builder().clientConnector(new RecordingRedirectConnector(() -> fixture.uri, connector))
                    .build();
            assertEquals(302, web.get().uri(fixture.uri.resolve("/redirect?302")).retrieve().toBodilessEntity()
                    .block(Duration.ofSeconds(10)).getStatusCode().value());
            assertTrue(fixture.seen.isEmpty());
        }
    }

    @Test
    void ac_test_40_guard_keeps_reactive_response_timeouts_longer_than_thirty_seconds() throws Exception {
        try (var fixture = new RedirectHost()) {
            var connector = new org.springframework.http.client.reactive.JdkClientHttpConnector(java.net.http.HttpClient
                    .newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
            connector.setReadTimeout(Duration.ofSeconds(45));
            var client = org.springframework.test.web.reactive.server.WebTestClient.bindToServer(
                    new RecordingRedirectConnector(() -> fixture.uri, connector))
                    .responseTimeout(Duration.ofSeconds(60)).build();
            client.get().uri(fixture.uri.resolve("/slow")).exchange().expectStatus().isOk();
        }
    }

    @Test
    void ac_test_40_host_matching_includes_scheme_host_and_effective_port() {
        assertTrue(RecordingHttpSupport.sameHost(URI.create("http://LOCALHOST/path"),
                URI.create("http://localhost:80")));
        for (String other : List.of("https://localhost:80", "http://127.0.0.1", "http://localhost:81")) {
            assertFalse(RecordingHttpSupport.sameHost(URI.create("http://localhost"), URI.create(other)));
        }
    }

    static final class RedirectHost implements AutoCloseable {
        final HttpServer server;
        final URI uri;
        final List<String> seen = Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicInteger loops = new java.util.concurrent.atomic.AtomicInteger();
        volatile URI destination;

        RedirectHost() throws Exception {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            uri = URI.create("http://localhost:" + server.getAddress().getPort());
            destination = uri.resolve("/done");
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/slow")) {
                    try { Thread.sleep(31_000); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException(interrupted);
                    }
                }
                if (path.equals("/redirect") || path.equals("/loop")) {
                    if (path.equals("/loop")) { loops.incrementAndGet(); }
                    exchange.getResponseHeaders().set("Location",
                            path.equals("/loop") ? "/loop" : destination.toString());
                    exchange.sendResponseHeaders(path.equals("/loop") ? 302
                            : Integer.parseInt(exchange.getRequestURI().getQuery()), -1);
                } else {
                    seen.add(exchange.getRequestMethod() + ":"
                            + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                            + ":" + exchange.getRequestHeaders().getFirst(HEADER));
                    byte[] body = "done".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            server.start();
        }

        @Override public void close() { server.stop(0); }
    }
}
