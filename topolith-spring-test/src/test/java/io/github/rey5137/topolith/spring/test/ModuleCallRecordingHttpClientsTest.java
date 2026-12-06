package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class ModuleCallRecordingHttpClientsTest {
    private static final String HEADER = RecordingServletFilter.HEADER;

    @Test
    void ac_test_40_managed_and_explicit_clients_capture_each_request_from_cached_clients() throws Exception {
        try (var fixture = new Host(true)) {
            var template = fixture.context.getBean(TestRestTemplate.class);
            var web = fixture.context.getBean(WebTestClient.class);
            var mvc = fixture.context.getBean(MockMvc.class);
            var restTest = fixture.context.getBean(RestTestClient.class);
            var derived = template.withBasicAuth("u", "p")
                    .withRedirects(org.springframework.boot.http.client.HttpRedirects.FOLLOW);
            var rest = TopolithRecordingHttpClients.restTemplate(fixture.context, fixture.uri,
                    new RestTemplate(), true);
            var client = TopolithRecordingHttpClients.restClient(fixture.context, fixture.uri,
                    RestClient.builder(), true).build();
            var reactive = TopolithRecordingHttpClients.webClient(fixture.context, fixture.uri,
                    WebClient.builder(), true).build();
            for (String invocation : List.of("first", "second")) {
                var run = fixture.begin(invocation);
                assertEquals("none", template.getForObject(fixture.uri.resolve("/call?name=template"), String.class));
                web.get().uri(fixture.uri.resolve("/call?name=webtest")).exchange().expectStatus().isOk()
                        .expectBody(String.class).isEqualTo("none");
                assertEquals("none", mvc.perform(get("/mvc")).andReturn().getResponse().getContentAsString());
                assertEquals("none", rest.getForObject(fixture.uri.resolve("/call?name=resttemplate"), String.class));
                assertEquals("none", client.get().uri(fixture.uri.resolve("/call?name=restclient"))
                        .retrieve().body(String.class));
                assertEquals("none", reactive.get().uri(fixture.uri.resolve("/call?name=webclient"))
                        .retrieve().bodyToMono(String.class).block(Duration.ofSeconds(10)));
                assertEquals("none", derived.getForObject(fixture.uri.resolve("/call?name=derived"), String.class));
                restTest.get().uri(fixture.uri.resolve("/call?name=resttest")).exchange().expectStatus().isOk();
                fixture.recorder.end();
                assertEquals(8, run.count());
                for (String method : List.of("template", "webtest", "mvc", "resttemplate", "restclient", "webclient",
                        "derived", "resttest")) {
                    assertTrue(run.jsonl().contains("\"method\":\"" + method + "\""), run.jsonl());
                }
                assertTrue(run.jsonl().lines().allMatch(row -> row.contains("example.Http#" + invocation)));
                assertEquals(8, run.audit.snapshot().attributed());
                assertEquals(0, run.audit.snapshot().unattributed());
            }
            assertEquals(0, fixture.context.getBean(Endpoint.class).headers.get());
        }
    }

    @Test
    void ac_test_40_simultaneous_requests_attribute_to_exact_invocations() throws Exception {
        try (var fixture = new Host(true); var executor = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            var runs = new java.util.concurrent.ConcurrentHashMap<String, ModuleCallRecorder.Run>();
            var first = executor.submit(() -> simultaneous(fixture, "first", ready, start, runs));
            var second = executor.submit(() -> simultaneous(fixture, "second", ready, start, runs));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
            for (var entry : runs.entrySet()) {
                assertEquals(1, entry.getValue().count());
                String rows = entry.getValue().jsonl();
                assertTrue(rows.contains("example.Http#" + entry.getKey()), rows);
                assertTrue(rows.contains("\"method\":\"" + entry.getKey() + "\""), rows);
            }
        }
    }

    private void simultaneous(Host host, String name, CountDownLatch ready, CountDownLatch start,
            Map<String, ModuleCallRecorder.Run> runs) {
        runs.put(name, host.begin(name));
        ready.countDown();
        try {
            assertTrue(start.await(10, TimeUnit.SECONDS));
            var response = host.context.getBean(TestRestTemplate.class)
                    .getForEntity(host.uri.resolve("/call?name=" + name), String.class);
            assertEquals(org.springframework.http.HttpStatus.OK, response.getStatusCode(), response.toString());
            assertEquals("none", response.getBody(), response.toString());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        } finally { host.recorder.end(); }
    }

    @Test
    void ac_test_40_real_async_servlet_dispatch_restores_only_recorder_scope() throws Exception {
        try (var fixture = new Host(true)) {
            var run = fixture.begin("async");
            assertEquals("none", fixture.context.getBean(TestRestTemplate.class)
                    .getForObject(fixture.uri.resolve("/async"), String.class));
            fixture.recorder.end();
            assertEquals(1, run.count());
            assertTrue(run.jsonl().contains("example.Http#async"));
            assertTrue(fixture.context.getBean(Endpoint.class).asyncDispatched);
            assertEquals(0, fixture.context.getBean(Endpoint.class).headers.get());
        }
    }

    @Test
    void ac_test_40_guarded_cross_host_redirect_and_initial_external_request_never_carry_token() throws Exception {
        var seen = new AtomicReference<String>();
        var requests = new AtomicInteger();
        var leaked = new AtomicInteger();
        var outside = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        outside.createContext("/", exchange -> {
            seen.set(exchange.getRequestHeaders().getFirst(HEADER));
            if (seen.get() != null) { leaked.incrementAndGet(); }
            requests.incrementAndGet();
            byte[] body = "outside".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var stream = exchange.getResponseBody()) { stream.write(body); }
        });
        outside.start();
        try (var fixture = new Host(true)) {
            URI destination = URI.create("http://localhost:" + outside.getAddress().getPort() + "/");
            fixture.context.getBean(Endpoint.class).destination = destination;
            var managedRest = fixture.context.getBean(TestRestTemplate.class);
            var managedWeb = fixture.context.getBean(WebTestClient.class);
            var rest = TopolithRecordingHttpClients.restTemplate(fixture.context, fixture.uri,
                    new RestTemplate(), true);
            var client = TopolithRecordingHttpClients.restClient(fixture.context, fixture.uri,
                    RestClient.builder().requestFactory(
                            new org.springframework.http.client.JdkClientHttpRequestFactory()), true).build();
            var reactive = TopolithRecordingHttpClients.webClient(fixture.context, fixture.uri,
                    WebClient.builder(), true).build();
            fixture.begin("redirect");
            assertEquals("outside", managedRest.getForObject(fixture.uri.resolve("/redirect"), String.class));
            assertEquals(302, managedRest.withRedirects(org.springframework.boot.http.client.HttpRedirects.DONT_FOLLOW)
                    .getForEntity(fixture.uri.resolve("/redirect"), String.class).getStatusCode().value());
            managedWeb.get().uri(fixture.uri.resolve("/redirect")).exchange().expectStatus().isFound();
            assertEquals("outside", rest.getForObject(fixture.uri.resolve("/redirect"), String.class));
            assertEquals(302, client.get().uri(fixture.uri.resolve("/redirect")).retrieve()
                    .toBodilessEntity().getStatusCode().value());
            assertEquals(302, reactive.get().uri(fixture.uri.resolve("/redirect")).retrieve().toBodilessEntity()
                    .block(Duration.ofSeconds(10)).getStatusCode().value());
            assertNull(seen.get());
            assertEquals(302, managedRest.withBasicAuth("u", "p")
                    .withRedirects(org.springframework.boot.http.client.HttpRedirects.FOLLOW)
                    .getForEntity(fixture.uri.resolve("/redirect"), String.class).getStatusCode().value());
            assertEquals("outside", managedRest.withRedirects(org.springframework.boot.http.client.HttpRedirects.FOLLOW)
                    .getForObject(fixture.uri.resolve("/redirect"), String.class));
            fixture.context.getBean(RestTestClient.class).get().uri(fixture.uri.resolve("/redirect"))
                    .exchange().expectStatus().isFound();
            managedRest.getForObject(destination, String.class);
            managedWeb.get().uri(destination).exchange().expectStatus().isOk();
            rest.getForObject(destination, String.class);
            reactive.get().uri(destination).retrieve().toBodilessEntity().block(Duration.ofSeconds(10));
            assertEquals(7, requests.get());
            assertEquals(0, leaked.get());
            assertNull(seen.get());
            fixture.recorder.end();
        } finally { outside.stop(0); }
    }

    @Test
    void ac_test_40_unguarded_transports_are_retained_and_warn_once_per_context() throws Exception {
        try (var fixture = new Host(false)) {
            var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RecordingHttpSupport.class);
            var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
            events.start();
            var previousLevel = logger.getLevel();
            logger.setLevel(ch.qos.logback.classic.Level.WARN);
            logger.addAppender(events);
            try {
                var factory = new SimpleClientHttpRequestFactory();
                var rest = new RestTemplate(factory);
                TopolithRecordingHttpClients.restTemplate(fixture.context, fixture.uri, rest, false);
                assertSame(factory, ((org.springframework.http.client.InterceptingClientHttpRequestFactory)
                        rest.getRequestFactory()).getDelegate());
                fixture.begin("warning");
                for (int i = 0; i < 2; i++) {
                    rest.getForObject(fixture.uri.resolve("/call?name=rest"), String.class);
                    fixture.context.getBean(TestRestTemplate.class)
                            .getForObject(fixture.uri.resolve("/call?name=managed"), String.class);
                    fixture.context.getBean(WebTestClient.class).get().uri(fixture.uri.resolve("/call?name=web"))
                            .exchange().expectStatus().isOk();
                }
                var late = TopolithRecordingHttpClients.webClient(fixture.context, fixture.uri,
                        WebClient.builder(), false).build();
                late.get().uri(fixture.uri.resolve("/call?name=late-client")).retrieve().toBodilessEntity()
                        .block(Duration.ofSeconds(10));
                late.get().uri(fixture.uri.resolve("/call?name=late-client")).retrieve().toBodilessEntity()
                        .block(Duration.ofSeconds(10));
                fixture.recorder.end();
                var warnings = events.list.stream()
                        .filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN).toList();
                assertEquals(2, warnings.size());
                String warning = warnings.getLast().getFormattedMessage();
                assertTrue(warning.contains("TestRestTemplate"), warning);
                assertTrue(warning.contains("WebTestClient"), warning);
                var labels = List.of(warning.substring(warning.indexOf('[') + 1, warning.indexOf(']')).split(", "));
                assertTrue(labels.contains("RestTemplate"), warning);
                assertTrue(labels.contains("WebClient"), warning);
                assertTrue(warning.contains("RestTestClient("), warning);
                assertTrue(warning.contains("topolith.test.record-calls.redirect-guard=true"), warning);
            } finally { logger.detachAppender(events); logger.setLevel(previousLevel); events.stop(); }
        }
    }

    @Test
    void ac_test_40_per_client_guard_overrides_global_false() throws Exception {
        try (var fixture = new Host(false)) {
            var rest = TopolithRecordingHttpClients.restTemplate(fixture.context, fixture.uri,
                    new RestTemplate(), true);
            assertInstanceOf(RecordingRedirectRequestFactory.class,
                    ((org.springframework.http.client.InterceptingClientHttpRequestFactory)
                            rest.getRequestFactory()).getDelegate());
            var web = TopolithRecordingHttpClients.webClient(fixture.context, fixture.uri,
                    WebClient.builder().clientConnector(new JdkClientHttpConnector(java.net.http.HttpClient.newBuilder()
                            .followRedirects(java.net.http.HttpClient.Redirect.ALWAYS).build())), true).build();
            fixture.context.getBean(Endpoint.class).destination = fixture.uri.resolve("/call?name=redirected");
            var run = fixture.begin("perClient");
            assertEquals("none", rest.getForObject(fixture.uri.resolve("/redirect"), String.class));
            assertEquals("none", web.get().uri(fixture.uri.resolve("/redirect")).retrieve()
                    .bodyToMono(String.class).block(Duration.ofSeconds(10)));
            fixture.recorder.end();
            assertEquals(2, run.count());
            assertEquals(2, run.audit.snapshot().attributed());
        }
    }

    @Test
    void ac_test_40_all_guarded_clients_emit_no_warning() throws Exception {
        try (var fixture = new Host(true)) {
            var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RecordingHttpSupport.class);
            var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
            events.start();
            var previousLevel = logger.getLevel();
            logger.setLevel(ch.qos.logback.classic.Level.WARN);
            logger.addAppender(events);
            try {
                fixture.begin("guarded");
                fixture.context.getBean(TestRestTemplate.class)
                        .getForObject(fixture.uri.resolve("/call?name=managed"), String.class);
                fixture.context.getBean(WebTestClient.class).get().uri(fixture.uri.resolve("/call?name=web"))
                        .exchange().expectStatus().isOk();
                fixture.recorder.end();
                assertTrue(events.list.isEmpty());
            } finally { logger.detachAppender(events); logger.setLevel(previousLevel); events.stop(); }
        }
    }

    @Test
    void ac_test_47_recording_off_leaves_all_clients_undecorated() throws Exception {
        try (var fixture = new Host(true, false)) {
            assertFalse(fixture.context.containsBean(RecordingHttpSupport.class.getName()));
            assertFalse(fixture.context.containsBean(RecordingServletFilter.class.getName()));
            assertFalse(fixture.context.containsBean(RecordingMockMvc.class.getName()));
            var rest = fixture.context.getBean(TestRestTemplate.class);
            assertTrue(rest.getRestTemplate().getInterceptors().isEmpty());
            assertEquals("none", rest.getForObject(fixture.uri.resolve("/call?name=off"), String.class));
            fixture.context.getBean(WebTestClient.class).get().uri(fixture.uri.resolve("/call?name=off"))
                    .exchange().expectStatus().isOk();
            var request = fixture.context.getBean(MockMvc.class).perform(get("/mvc")).andReturn().getRequest();
            assertNull(request.getAttribute(RecordingServletFilter.TOKEN));
            var unmanaged = new RestTemplate();
            var factory = unmanaged.getRequestFactory();
            assertSame(unmanaged, TopolithRecordingHttpClients.restTemplate(fixture.context, fixture.uri,
                    unmanaged, false));
            assertSame(factory, unmanaged.getRequestFactory());
            assertTrue(unmanaged.getInterceptors().isEmpty());
            var blocking = RestClient.builder();
            assertSame(blocking, TopolithRecordingHttpClients.restClient(fixture.context, fixture.uri, blocking, true));
            var reactive = WebClient.builder();
            assertSame(reactive, TopolithRecordingHttpClients.webClient(fixture.context, fixture.uri, reactive, true));

        }
    }

    @Test
    void ac_test_40_class_fixture_http_preserves_activity_across_all_clients() throws Exception {
        try (var fixture = new Host(true);
                var scope = fixture.recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE)) {
            fixture.context.getBean(TestRestTemplate.class).getForObject(fixture.uri.resolve("/call"), String.class);
            fixture.context.getBean(WebTestClient.class).get().uri(fixture.uri.resolve("/call"))
                    .exchange().expectStatus().isOk();
            fixture.context.getBean(RestTestClient.class).get().uri(fixture.uri.resolve("/call"))
                    .exchange().expectStatus().isOk();
            fixture.context.getBean(MockMvc.class).perform(get("/mvc"));
            TopolithRecordingHttpClients.restTemplate(fixture.context, fixture.uri, new RestTemplate(), true)
                    .getForObject(fixture.uri.resolve("/call"), String.class);
            TopolithRecordingHttpClients.restClient(fixture.context, fixture.uri, RestClient.builder(), true)
                    .build().get().uri(fixture.uri.resolve("/call")).retrieve().toBodilessEntity();
            TopolithRecordingHttpClients.webClient(fixture.context, fixture.uri, WebClient.builder(), true)
                    .build().get().uri(fixture.uri.resolve("/call")).retrieve().toBodilessEntity()
                    .block(Duration.ofSeconds(10));
            assertEquals(7, fixture.recorder.contextAudit().fixture());
            assertEquals(0, fixture.recorder.contextAudit().unattributed());
            assertTrue(fixture.recorder.contextAudit().reasons().stream()
                    .filter(entry -> entry.reason().category().equals("fixture"))
                    .allMatch(entry -> entry.reason().code().equals("class-fixture")));
        }
    }

    @Test
    void ac_test_40_loopback_served_nested_internal_calls_are_excluded_without_tracing() throws Exception {
        try (var fixture = new Host(true)) {
            var topology = fixture.context.getBean("topolithTopology", Topology.class);
            when(topology.idsOf(Mode.LOOPBACK)).thenReturn(java.util.Set.of("ledger"));
            var run = fixture.begin("loopback");
            // A real loopback client strips the token; the handler starts with no parent observation.
            assertEquals("nested", new RestTemplate()
                    .getForObject(fixture.uri.resolve("/ledger/nested"), String.class));
            fixture.recorder.end();
            assertEquals(0, run.count());
            assertEquals(0, run.audit.snapshot().eligibleStarts());
            assertEquals(0, fixture.recorder.contextAudit().eligibleStarts());
        }
    }

    static final class Host implements AutoCloseable {
        final RecordingSession session = RecordingSession.open();
        final ConfigurableApplicationContext context;
        final ModuleCallRecorder recorder;
        final URI uri;

        Host(boolean guarded) { this(guarded, true); }

        Host(boolean guarded, boolean recording) { this(guarded, recording, Map.of()); }

        Host(boolean guarded, boolean recording, Map<String, Object> properties) {
            var application = new SpringApplication(Configuration.class);
            var defaults = new java.util.HashMap<String, Object>(properties);
            defaults.putAll(Map.of("server.port", "0", "spring.main.banner-mode", "off",
                    "topolith.test.record-calls.redirect-guard", guarded, "logging.level.root", "ERROR"));
            application.setDefaultProperties(defaults);
            if (recording) {
                application.addInitializers(ctx ->
                        ctx.addBeanFactoryPostProcessor(beans -> ModuleCallRecorder.install(ctx)));
            }
            try { context = application.run(); }
            catch (RuntimeException | Error failure) { session.close(); throw failure; }
            recorder = recording ? context.getBean(ModuleCallRecorder.class) : null;
            uri = URI.create(org.springframework.boot.test.http.server.LocalTestWebServer.obtain(context).uri());
        }

        ModuleCallRecorder.Run begin(String name) {
            var run = new ModuleCallRecorder.Run("example.Http");
            recorder.begin(run, name);
            return run;
        }

        @Override public void close() throws Exception {
            context.close();
            session.close();
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = "io.github.rey5137.topolith.spring.boot.TopolithAutoConfiguration")
    static class Configuration {
        @Bean("topolithTopology") Topology topology() {
            var topology = mock(Topology.class);
            when(topology.mode(org.mockito.ArgumentMatchers.anyString())).thenReturn(Mode.INTERNAL);
            return topology;
        }
        @Bean ObservationRegistry observations() { return ObservationRegistry.create(); }
        @Bean TestRestTemplate restTemplate(org.springframework.core.env.Environment environment,
                org.springframework.boot.ssl.SslBundles bundles) {
            var builder = new org.springframework.boot.restclient.RestTemplateBuilder();
            if (environment.getProperty("server.ssl.bundle") != null) {
                var ssl = bundles.getBundle("web").createSslContext();
                builder = builder.requestFactory(() -> new org.springframework.http.client.JdkClientHttpRequestFactory(
                        java.net.http.HttpClient.newBuilder().sslContext(ssl).build()));
            }
            return new TestRestTemplate(builder, null, null, TestRestTemplate.HttpClientOption.SSL);
        }
        @Bean RestTestClient restTestClient() {
            return RestTestClient.bindToServer(new org.springframework.http.client.JdkClientHttpRequestFactory())
                    .build();
        }
        @Bean WebTestClient webTestClient() {
            return WebTestClient.bindToServer(new JdkClientHttpConnector()).responseTimeout(Duration.ofSeconds(10))
                    .build();
        }
        @Bean MvcEndpoint mvcEndpoint(ObservationRegistry registry) { return new MvcEndpoint(registry); }
        @Bean StandaloneMockMvcBuilder mockMvcBuilder(MvcEndpoint endpoint) {
            return MockMvcBuilders.standaloneSetup(endpoint);
        }
        @Bean MockMvc mockMvc(StandaloneMockMvcBuilder builder) { return builder.build(); }
        @Bean Endpoint endpoint(ObservationRegistry registry) { return new Endpoint(registry); }
        @Bean ServletRegistrationBean<Endpoint> endpointRegistration(Endpoint endpoint) {
            var registration = new ServletRegistrationBean<>(endpoint, "/call", "/async", "/dispatch", "/redirect");
            registration.setAsyncSupported(true);
            return registration;
        }
    }

    static void call(ObservationRegistry registry, String method) {
        var context = new ModuleCallContext("alpha", Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, method);
        context.setCallerModule("_host");
        Observation.createNotStarted("topolith.module.call", () -> context, registry).start().stop();
    }

    static final class Endpoint extends HttpServlet {
        final ObservationRegistry registry;
        final AtomicInteger headers = new AtomicInteger();
        volatile boolean asyncDispatched;
        volatile URI destination;
        Endpoint(ObservationRegistry registry) { this.registry = registry; }

        @Override protected void doGet(HttpServletRequest request, HttpServletResponse response)
                throws ServletException, IOException {
            if (request.getHeader(HEADER) != null || request.getHeaders(HEADER).hasMoreElements()
                    || java.util.Collections.list(request.getHeaderNames()).contains(HEADER)) {
                headers.incrementAndGet();
            }
            if (request.getRequestURI().equals("/async")) {
                var async = request.startAsync();
                async.setTimeout(5000);
                async.start(() -> async.dispatch("/dispatch"));
                return;
            }
            if (request.getRequestURI().equals("/redirect")) {
                response.sendRedirect(destination.toString());
                return;
            }
            if (request.getDispatcherType() == DispatcherType.ASYNC) { asyncDispatched = true; }
            call(registry, request.getParameter("name") == null ? "async" : request.getParameter("name"));
            response.setContentType("text/plain");
            response.getWriter().write(request.getHeader(HEADER) == null ? "none" : "visible");
        }
    }

    @RestController
    static final class MvcEndpoint {
        final ObservationRegistry registry;
        MvcEndpoint(ObservationRegistry registry) { this.registry = registry; }
        @GetMapping("/ledger/nested") String nested() {
            call(registry, "nested");
            return "nested";
        }
        @GetMapping("/mvc") String mvc(HttpServletRequest request) {
            call(registry, "mvc");
            return request.getHeader(HEADER) == null ? "none" : "visible";
        }
    }
}
