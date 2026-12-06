package io.github.rey5137.topolith.spring.test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.Test;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingTransportTest {
    private static final String HEADER = RecordingServletFilter.HEADER;

    @Test
    void ac_test_40_apache_native_redirects_strip_cross_host_and_return_hops() throws Exception {
        var redirects = new java.util.concurrent.atomic.AtomicInteger();
        var strategy = new DefaultRedirectStrategy() {
            @Override public URI getLocationURI(org.apache.hc.core5.http.HttpRequest request,
                    org.apache.hc.core5.http.HttpResponse response,
                    org.apache.hc.core5.http.protocol.HttpContext context)
                    throws org.apache.hc.core5.http.HttpException {
                redirects.incrementAndGet();
                return super.getLocationURI(request, response, context);
            }
        };
        try (var source = new Server(); var outside = new Server();
                var client = HttpClients.custom().setRedirectStrategy(strategy).build()) {
            var factory = new HttpComponentsClientHttpRequestFactory(client);
            var guarded = RecordingApacheRedirects.guard(factory, () -> source.uri);
            assertNotNull(guarded);
            assertSame(client, factory.getHttpClient());
            var rest = new RestTemplate(guarded);
            rest.getInterceptors().add((request, body, next) -> {
                request.getHeaders().set(HEADER, "opaque");
                return next.execute(request, body);
            });
            source.destination = outside.uri.resolve("/redirect");
            outside.destination = source.uri.resolve("/done");
            assertEquals("done", rest.getForObject(source.uri.resolve("/redirect"), String.class));
            assertEquals(List.of("/redirect:opaque", "/done:null"), source.seen);
            assertEquals(List.of("/redirect:null"), outside.seen);
            assertEquals(2, redirects.get());
            // Installing the hook must not change requests made outside the recording adapter.
            var direct = new RestTemplate(factory);
            direct.getInterceptors().add((request, body, next) -> {
                request.getHeaders().set(HEADER, "unchanged");
                return next.execute(request, body);
            });
            direct.getForObject(source.uri.resolve("/redirect"), String.class);
            assertEquals("/redirect:unchanged", outside.seen.get(1));
        }
    }

    @Test
    void ac_test_40_apache_retains_no_follow_policy_and_factory_response_timeout() throws Exception {
        var settings = RequestConfig.custom().setRedirectsEnabled(false)
                .setResponseTimeout(Timeout.ofSeconds(7)).build();
        try (var server = new Server(); var client = HttpClients.custom().setDefaultRequestConfig(settings).build()) {
            var factory = new HttpComponentsClientHttpRequestFactory(client);
            factory.setReadTimeout(Duration.ofMillis(80));
            var rest = new RestTemplate(RecordingApacheRedirects.guard(factory, () -> server.uri));
            assertEquals(302, rest.getForEntity(server.uri.resolve("/redirect"), String.class).getStatusCode().value());
            assertEquals(1, server.seen.size());
            assertThrows(org.springframework.web.client.ResourceAccessException.class,
                    () -> rest.getForObject(server.uri.resolve("/slow"), String.class));
            assertEquals(settings, ((org.apache.hc.client5.http.config.Configurable) client).getConfig());
        }
    }

    @Test
    void ac_test_40_netty_native_redirects_compose_callbacks_and_strip_cross_host_and_return_hops() throws Exception {
        var callbacks = new java.util.concurrent.atomic.AtomicInteger();
        var client = reactor.netty.http.client.HttpClient.create().responseTimeout(Duration.ofSeconds(3))
                .followRedirect((request, response) -> response.status().code() == 302,
                        (headers, request) -> callbacks.incrementAndGet());
        try (var source = new Server(); var outside = new Server()) {
            var connector = new ReactorClientHttpConnector(client);
            var guarded = RecordingNettyRedirects.guard(connector, () -> source.uri);
            var copy = (reactor.netty.http.client.HttpClient) RecordingTransports.field(guarded, "httpClient");
            assertEquals(client.configuration().responseTimeout(), copy.configuration().responseTimeout());
            assertSame(client.configuration().connectionProvider(), copy.configuration().connectionProvider());
            assertSame(client.configuration().sslProvider(), copy.configuration().sslProvider());
            var web = WebClient.builder().clientConnector(guarded).defaultHeader(HEADER, "opaque").build();
            source.destination = outside.uri.resolve("/redirect");
            outside.destination = source.uri.resolve("/done");
            assertEquals("done", web.get().uri(source.uri.resolve("/redirect")).retrieve().bodyToMono(String.class)
                    .block(Duration.ofSeconds(5)));
            assertEquals(List.of("/redirect:opaque", "/done:null"), source.seen);
            assertEquals(List.of("/redirect:null"), outside.seen);
            assertEquals(2, callbacks.get());
            source.status = 307;
            assertEquals(307, web.get().uri(source.uri.resolve("/redirect")).exchangeToMono(response ->
                    response.releaseBody().thenReturn(response.statusCode().value())).block(Duration.ofSeconds(5)));
            assertEquals(1, outside.seen.size());
        }
    }

    @Test
    void ac_test_40_netty_retains_no_follow_tls_and_response_timeout() throws Exception {
        var client = reactor.netty.http.client.HttpClient.create().responseTimeout(Duration.ofMillis(80));
        try (var server = new Server()) {
            var connector = RecordingNettyRedirects.guard(new ReactorClientHttpConnector(client), () -> server.uri);
            var web = WebClient.builder().clientConnector(connector).build();
            assertEquals(302, web.get().uri(server.uri.resolve("/redirect")).exchangeToMono(response ->
                    response.releaseBody().thenReturn(response.statusCode().value())).block(Duration.ofSeconds(5)));
            assertThrows(org.springframework.web.reactive.function.client.WebClientRequestException.class,
                    () -> web.get().uri(server.uri.resolve("/slow")).retrieve().bodyToMono(String.class)
                            .block(Duration.ofSeconds(5)));
            var tls = client.secure();
            var guarded = RecordingNettyRedirects.guard(new ReactorClientHttpConnector(tls), () -> server.uri);
            var copy = (reactor.netty.http.client.HttpClient) RecordingTransports.field(guarded, "httpClient");
            assertSame(tls.configuration().sslProvider(), copy.configuration().sslProvider());
        }
    }

    @Test
    void ac_test_40_simple_retains_boot_no_follow_policy_settings_and_tls_preparation() throws Exception {
        try (var server = new Server()) {
            var factory = ClientHttpRequestFactoryBuilder.simple().build(HttpClientSettings.defaults()
                    .withRedirects(HttpRedirects.DONT_FOLLOW)
                    .withTimeouts(Duration.ofMillis(123), Duration.ofMillis(456)));
            var settings = RecordingTransports.blocking(factory);
            var outgoing = settings.transport().createRequest(server.uri.resolve("/redirect"),
                    org.springframework.http.HttpMethod.GET);
            var connection = (java.net.HttpURLConnection) RecordingTransports.field(outgoing, "connection");
            assertEquals(123, connection.getConnectTimeout());
            assertEquals(456, connection.getReadTimeout());
            assertEquals(false, outgoing.getAttributes().get(RecordingTransports.SIMPLE_FOLLOW));
            var rest = new RestTemplate(new RecordingRedirectRequestFactory(() -> server.uri, factory));
            assertEquals(302, rest.getForEntity(server.uri.resolve("/redirect"), String.class).getStatusCode().value());
            var ssl = javax.net.ssl.SSLContext.getDefault().getSocketFactory();
            var prepared = new SimpleClientHttpRequestFactory() {
                @Override protected void prepareConnection(java.net.HttpURLConnection conn, String method)
                        throws java.io.IOException {
                    super.prepareConnection(conn, method);
                    if (conn instanceof javax.net.ssl.HttpsURLConnection https) { https.setSSLSocketFactory(ssl); }
                }
            };
            var tls = RecordingTransports.blocking(prepared).transport().createRequest(URI.create("https://localhost/"),
                    org.springframework.http.HttpMethod.GET);
            assertSame(ssl, ((javax.net.ssl.HttpsURLConnection) RecordingTransports.field(tls, "connection"))
                    .getSSLSocketFactory());
            server.destination = URI.create("https://localhost:1/done");
            rest = new RestTemplate(new RecordingRedirectRequestFactory(() -> server.uri, prepared));
            assertEquals(302, rest.getForEntity(server.uri.resolve("/redirect"), String.class).getStatusCode().value());
        }
    }

    @Test
    void ac_test_40_simple_retains_308_without_following() throws Exception {
        try (var server = new Server()) {
            server.status = 308;
            var factory = new SimpleClientHttpRequestFactory();
            var original = new RestTemplate(factory);
            assertEquals(308, original.getForEntity(server.uri.resolve("/redirect"), String.class)
                    .getStatusCode().value());
            var guarded = new RestTemplate(new RecordingRedirectRequestFactory(() -> server.uri, factory));
            assertEquals(308, guarded.getForEntity(server.uri.resolve("/redirect"), String.class)
                    .getStatusCode().value());
            assertEquals(List.of("/redirect:null", "/redirect:null"), server.seen);
        }
    }

    @Test
    void ac_test_40_apache_denied_final_field_write_keeps_requests_working_and_warns() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true);
                var apache = HttpClients.createDefault()) {
            var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RecordingHttpSupport.class);
            var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
            var previous = logger.getLevel();
            logger.setLevel(ch.qos.logback.classic.Level.WARN);
            events.start();
            logger.addAppender(events);
            try {
                var factory = new HttpComponentsClientHttpRequestFactory(apache);
                var rest = new RestTemplate(factory);
                var denied = new java.util.concurrent.atomic.AtomicInteger();
                try (var reflection = org.mockito.Mockito.mockStatic(org.springframework.util.ReflectionUtils.class,
                        invocation -> {
                            if (invocation.getMethod().getName().equals("setField")
                                    && ((java.lang.reflect.Field) invocation.getArgument(0))
                                            .getName().equals("handler")) {
                                denied.incrementAndGet();
                                throw new IllegalStateException("Final field mutation denied");
                            }
                            return invocation.callRealMethod();
                        })) {
                    TopolithRecordingHttpClients.restTemplate(host.context, host.uri, rest, true);
                }
                assertEquals(1, denied.get());
                assertSame(factory, RecordingTransports.unwrap(rest.getRequestFactory()));
                var run = host.begin("denied-apache-hook");
                assertEquals("none", rest.getForObject(host.uri.resolve("/call"), String.class));
                host.recorder.end();
                assertEquals(1, run.audit.snapshot().attributed());
                var warnings = events.list.stream().filter(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN)
                        .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).toList();
                assertEquals(1, warnings.size());
                assertTrue(warnings.getFirst().contains(HttpComponentsClientHttpRequestFactory.class.getName()));
            } finally { logger.detachAppender(events); logger.setLevel(previous); events.stop(); }
        }
    }

    @Test
    void ac_test_40_native_templates_and_derivatives_preserve_enabled_cookies() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true); var server = new Server()) {
            server.server.createContext("/cookies", exchange -> {
                try (exchange) {
                    var cookie = exchange.getRequestHeaders().getFirst("Cookie");
                    byte[] bytes = (cookie == null ? "none" : cookie)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Set-Cookie", "session=one; Path=/");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            var builder = new org.springframework.boot.restclient.RestTemplateBuilder()
                    .requestFactoryBuilder(ClientHttpRequestFactoryBuilder.httpComponents())
                    .rootUri(server.uri.toString());
            var original = new org.springframework.boot.resttestclient.TestRestTemplate(builder, null, null,
                    org.springframework.boot.resttestclient.TestRestTemplate.HttpClientOption.ENABLE_COOKIES);
            var decorated = RecordingRestClients.nativeClient(RecordingHttpSupport.get(host.context), original,
                    () -> server.uri);
            var derived = decorated.withBasicAuth("u", "p").withRedirects(HttpRedirects.DONT_FOLLOW);
            for (var client : List.of(decorated, derived)) {
                assertEquals("none", client.getForObject("/cookies", String.class));
                assertEquals("session=one", client.getForObject("/cookies", String.class));
            }
        }
    }

    @Test
    void ac_test_40_unsupported_factory_and_connector_work_and_warn_with_transport_names_once() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true)) {
            var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RecordingHttpSupport.class);
            var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
            var previous = logger.getLevel();
            logger.setLevel(ch.qos.logback.classic.Level.WARN);
            events.start();
            logger.addAppender(events);
            try {
                ClientHttpRequestFactory factory = new CustomFactory();
                var rest = new RestTemplate(factory);
                var interceptions = new java.util.concurrent.atomic.AtomicInteger();
                rest.getInterceptors().add((request, body, execution) -> {
                    interceptions.incrementAndGet();
                    request.getHeaders().add("X-Adopter", "once");
                    return execution.execute(request, body);
                });
                TopolithRecordingHttpClients.restTemplate(host.context, host.uri, rest, true);
                assertSame(factory, RecordingTransports.unwrap(rest.getRequestFactory()));
                var connector = new CustomConnector();
                var web = TopolithRecordingHttpClients.webClient(host.context, host.uri,
                        WebClient.builder().clientConnector(connector), true).build();
                var run = host.begin("unsupported");
                for (int i = 0; i < 2; i++) {
                    assertEquals("none", rest.getForObject(host.uri.resolve("/call"), String.class));
                    assertEquals("none", web.get().uri(host.uri.resolve("/call")).retrieve().bodyToMono(String.class)
                            .block(Duration.ofSeconds(5)));
                }
                host.recorder.end();
                assertEquals(2, interceptions.get());
                assertEquals(4, run.audit.snapshot().attributed());
                var warnings = events.list.stream().filter(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN)
                        .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).toList();
                assertEquals(1, warnings.size());
                assertTrue(warnings.getFirst().contains(CustomFactory.class.getName()));
                assertTrue(warnings.getFirst().contains(CustomConnector.class.getName()));
            } finally { logger.detachAppender(events); logger.setLevel(previous); events.stop(); }
        }
    }

    @Test
    void ac_test_40_native_lazy_unsupported_factory_warns_on_its_first_request() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true)) {
            var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RecordingHttpSupport.class);
            var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
            var previous = logger.getLevel();
            logger.setLevel(ch.qos.logback.classic.Level.WARN);
            events.start();
            logger.addAppender(events);
            try {
                var rest = new RestTemplate(new CustomFactory());
                RecordingRestClients.configureNative(RecordingHttpSupport.get(host.context), rest, () -> host.uri);
                var run = host.begin("native-unsupported");
                assertEquals("none", rest.getForObject(host.uri.resolve("/call"), String.class));
                host.recorder.end();
                assertEquals(1, run.audit.snapshot().attributed());
                var warnings = events.list.stream().filter(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN)
                        .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).toList();
                assertEquals(1, warnings.size());
                assertTrue(warnings.getFirst().contains(CustomFactory.class.getName()));
            } finally { logger.detachAppender(events); logger.setLevel(previous); events.stop(); }
        }
    }

    private static final class CustomFactory implements ClientHttpRequestFactory {
        private final SimpleClientHttpRequestFactory delegate = new SimpleClientHttpRequestFactory();
        @Override public org.springframework.http.client.ClientHttpRequest createRequest(URI uri,
                org.springframework.http.HttpMethod method) throws java.io.IOException {
            return delegate.createRequest(uri, method);
        }
    }

    private static final class CustomConnector
            implements org.springframework.http.client.reactive.ClientHttpConnector {
        private final org.springframework.http.client.reactive.JdkClientHttpConnector delegate =
                new org.springframework.http.client.reactive.JdkClientHttpConnector();
        @Override public reactor.core.publisher.Mono<org.springframework.http.client.reactive.ClientHttpResponse>
                connect(org.springframework.http.HttpMethod method, URI uri,
                java.util.function.Function<? super org.springframework.http.client.reactive.ClientHttpRequest,
                        reactor.core.publisher.Mono<Void>> callback) {
            return delegate.connect(method, uri, callback);
        }
    }

    private static final class Server implements AutoCloseable {
        private final HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        private final java.util.concurrent.ExecutorService executor = Executors.newCachedThreadPool();
        private final URI uri = URI.create("http://localhost:" + server.getAddress().getPort());
        private final List<String> seen = new CopyOnWriteArrayList<>();
        private volatile URI destination = uri.resolve("/done");
        private volatile int status = 302;
        Server() throws Exception {
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                try (exchange) {
                    var path = exchange.getRequestURI().getPath();
                    seen.add(path + ":" + exchange.getRequestHeaders().getFirst(HEADER));
                    if (path.equals("/redirect")) {
                        exchange.getResponseHeaders().set("Location", destination.toString());
                        exchange.sendResponseHeaders(status, -1);
                    } else {
                        if (path.equals("/slow")) {
                            try { Thread.sleep(500); }
                            catch (InterruptedException failure) { Thread.currentThread().interrupt(); return; }
                        }
                        byte[] bytes = "done".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                }
            });
            server.start();
        }
        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
