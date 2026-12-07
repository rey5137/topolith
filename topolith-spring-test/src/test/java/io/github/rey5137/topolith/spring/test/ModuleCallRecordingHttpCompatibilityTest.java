package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.core.Mode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.web.reactive.function.server.RequestPredicates.GET;

class ModuleCallRecordingHttpCompatibilityTest {
    @TempDir Path directory;

    @Test
    void ac_test_40_ssl_bundle_uses_boot_origin_and_keeps_self_signed_tls_transport() throws Exception {
        Path store = directory.resolve("server.p12");
        var generator = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "web", "-keyalg", "RSA", "-storetype", "PKCS12", "-keystore",
                store.toString(), "-storepass", "fixture-password", "-dname", "CN=localhost", "-validity", "1",
                "-ext", "SAN=dns:localhost").redirectErrorStream(true).redirectOutput(directory.resolve("keytool.log")
                        .toFile()).start();
        try {
            assertTrue(generator.waitFor(20, TimeUnit.SECONDS), "keytool timed out");
            assertEquals(0, generator.exitValue());
        } finally { if (generator.isAlive()) { generator.destroyForcibly(); } }
        var trust = java.security.KeyStore.getInstance("PKCS12");
        char[] password = "fixture-password".toCharArray();
        try (var input = java.nio.file.Files.newInputStream(store)) { trust.load(input, password); }
        trust.setCertificateEntry("trusted", trust.getCertificate("web"));
        try (var output = java.nio.file.Files.newOutputStream(store)) { trust.store(output, password); }
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RecordingHttpSupport.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        var previous = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.WARN);
        logger.addAppender(events);
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true, true, Map.of(
                "server.ssl.bundle", "web", "spring.ssl.bundle.jks.web.keystore.location", store.toUri().toString(),
                "spring.ssl.bundle.jks.web.keystore.password", "fixture-password",
                "spring.ssl.bundle.jks.web.truststore.location", store.toUri().toString(),
                "spring.ssl.bundle.jks.web.truststore.password", "fixture-password"))) {
            events.start();
            logger.setLevel(ch.qos.logback.classic.Level.WARN);
            logger.addAppender(events);
            assertEquals("https", host.uri.getScheme());
            var managed = host.context.getBean(TestRestTemplate.class);
            var target = (TestRestTemplate) ((org.springframework.aop.framework.Advised) managed)
                    .getTargetSource().getTarget();
            var original = RecordingTransports.unwrap(target.getRestTemplate().getRequestFactory());
            var client = managed.withBasicAuth("u", "p");
            var run = host.begin("https");
            assertEquals("none", client.getForObject(host.uri.resolve("/call"), String.class));
            host.recorder.end();
            assertEquals(1, run.audit.snapshot().attributed());
            assertEquals(0, host.recorder.contextAudit().unattributed());
            assertSame(original, RecordingTransports.unwrap(managed.getRestTemplate().getRequestFactory()));
            assertTrue(events.list.stream().anyMatch(event -> event.getFormattedMessage()
                    .contains("HTTPS retains its TLS transport; the redirect guard is skipped for HTTPS hosts")));
        } finally {
            logger.detachAppender(events);
            logger.setLevel(previous);
            events.stop();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void ac_test_40_managed_clients_build_their_decorated_client_once(boolean guard) {
        new ApplicationContextRunner().withPropertyValues("topolith.test.record-calls.redirect-guard=" + guard)
                .run(context -> {
            var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
            var application = context.getSourceApplicationContext();
            RecordingHttpSupport.install(application, recorder);
            var support = RecordingHttpSupport.get(application);
            var beans = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
            var host = URI.create("http://localhost:12345");
            RecordingReactiveClients.install(beans, support, () -> host);
            RecordingRestTestClients.install(beans, support, () -> host);
            var web = org.mockito.Mockito.mock(WebTestClient.class,
                    org.mockito.AdditionalAnswers.delegatesTo(WebTestClient.bindToServer().build()));
            var rest = org.mockito.Mockito.mock(RestTestClient.class,
                    org.mockito.AdditionalAnswers.delegatesTo(RestTestClient.bindToServer().build()));
            var managedWeb = (WebTestClient) beans.initializeBean(web, "web");
            var managedRest = (RestTestClient) beans.initializeBean(rest, "rest");
            for (int request = 0; request < 20; request++) {
                managedWeb.get();
                managedWeb.post();
                managedWeb.mutate();
                managedRest.get();
                managedRest.post();
                managedRest.mutate();
            }
            org.mockito.Mockito.verify(web, org.mockito.Mockito.times(1)).mutate();
            org.mockito.Mockito.verify(rest, org.mockito.Mockito.times(1)).mutate();
        });
    }

    @Test
    void ac_test_40_native_rest_template_is_decorated_in_place() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true)) {
            var client = new org.springframework.web.client.RestTemplate();
            RecordingRestClients.configureNative(RecordingHttpSupport.get(host.context), client, () -> host.uri);
            assertFalse(org.springframework.aop.support.AopUtils.isAopProxy(client));
            var run = host.begin("native");
            assertEquals("none", client.getForObject(host.uri.resolve("/call"), String.class));
            host.recorder.end();
            assertEquals(1, run.audit.snapshot().attributed());
            assertEquals(0, host.recorder.contextAudit().unattributed());
        }
    }

    @Test
    void ac_test_40_native_derived_templates_inherit_recording_and_redirect_policy() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true)) {
            var original = new TestRestTemplate(new org.springframework.boot.restclient.RestTemplateBuilder()
                    .requestFactoryBuilder(
                            org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder.simple())
                    .rootUri(host.uri.toString()));
            var client = RecordingRestClients.nativeClient(RecordingHttpSupport.get(host.context), original,
                    () -> host.uri);
            var derived = client.withBasicAuth("u", "p")
                    .withRedirects(org.springframework.boot.http.client.HttpRedirects.DONT_FOLLOW);
            assertFalse(org.springframework.aop.support.AopUtils.isAopProxy(derived));
            host.context.getBean(ModuleCallRecordingHttpClientsTest.Endpoint.class).destination =
                    host.uri.resolve("/call");
            for (String invocation : java.util.List.of("first", "second")) {
                var run = host.begin(invocation);
                assertEquals("none", client.getForObject("/call", String.class));
                assertEquals("none", derived.getForObject("/call", String.class));
                assertEquals(302, derived.getForEntity("/redirect", String.class).getStatusCode().value());
                host.recorder.end();
                assertEquals(2, run.audit.snapshot().attributed());
                assertEquals(0, host.recorder.contextAudit().unattributed());
            }
            var following = derived.withRedirects(org.springframework.boot.http.client.HttpRedirects.FOLLOW);
            var run = host.begin("following");
            assertEquals("none", following.getForObject("/redirect", String.class));
            host.recorder.end();
            assertEquals(1, run.audit.snapshot().attributed());
        }
    }

    @Test
    void ac_test_40_mock_mvc_builder_customization_is_idempotent_and_tokens_are_released() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true)) {
            var builder = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                    host.context.getBean(ModuleCallRecordingHttpClientsTest.MvcEndpoint.class));
            host.context.getBeanFactory().initializeBean(builder, "repeatBuilder");
            host.context.getBeanFactory().initializeBean(builder, "repeatBuilder");
            var mvc = builder.build();
            var filters = (jakarta.servlet.Filter[]) RecordingTransports.field(mvc, "filters");
            assertEquals(1, java.util.Arrays.stream(filters).filter(RecordingServletFilter.class::isInstance).count());
            var run = host.begin("mvc");
            for (int i = 0; i < 10; i++) {
                mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/mvc"))
                        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
                assertTrue(((Map<?, ?>) RecordingTransports.field(host.recorder, "httpTokens")).isEmpty());
            }
            host.recorder.end();
            assertEquals(10, run.audit.snapshot().attributed());
        }
    }

    @Test
    void ac_test_40_reactive_token_is_released_when_the_exchange_throws_before_returning() throws Exception {
        try (var host = new ModuleCallRecordingHttpClientsTest.Host(true)) {
            var support = host.context.getBean(RecordingHttpSupport.class);
            var filter = RecordingReactiveClients.filter(support, () -> host.uri);
            var request = org.springframework.web.reactive.function.client.ClientRequest
                    .create(org.springframework.http.HttpMethod.GET, host.uri.resolve("/reactive")).build();
            host.begin("throwing");
            var failure = new IllegalStateException("connector refused");
            var thrown = assertThrows(IllegalStateException.class, () -> filter.filter(request, outgoing -> {
                assertNotNull(outgoing.headers().getFirst(
                        io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader.NAME));
                throw failure;
            }));
            assertSame(failure, thrown);
            assertTrue(((Map<?, ?>) RecordingTransports.field(host.recorder, "httpTokens")).isEmpty());
            host.recorder.end();
        }
    }

    @Test
    void ac_test_40_http_runtime_hints_cover_proxies_and_transport_access() {
        var hints = new org.springframework.aot.hint.RuntimeHints();
        new SpringTestRuntimeHints().registerHints(hints, getClass().getClassLoader());
        assertEquals(0, hints.proxies().jdkProxyHints().count());
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var processor = new SpringTestRuntimeHints.RecordingHints();
        assertNull(processor.processAheadOfTime(factory));
        factory.registerBeanDefinition(TopolithContextCustomizerFactory.RecordingBootstrap.class.getName(),
                new org.springframework.beans.factory.support.RootBeanDefinition(
                        TopolithContextCustomizerFactory.RecordingBootstrap.class));
        var generation = org.mockito.Mockito.mock(org.springframework.aot.generate.GenerationContext.class);
        org.mockito.Mockito.when(generation.getRuntimeHints()).thenReturn(hints);
        processor.processAheadOfTime(factory).applyTo(generation, null);
        assertTrue(org.springframework.aot.hint.predicate.RuntimeHintsPredicates.proxies()
                .forInterfaces(WebTestClient.class).test(hints));
        assertTrue(org.springframework.aot.hint.predicate.RuntimeHintsPredicates.proxies()
                .forInterfaces(RestTestClient.class).test(hints));
        for (String type : java.util.List.of("org.springframework.web.client.DefaultRestClientBuilder",
                "org.springframework.test.web.reactive.server.DefaultWebTestClientBuilder",
                "org.springframework.test.web.servlet.client.DefaultRestTestClientBuilder",
                "org.springframework.http.client.JdkClientHttpRequestFactory",
                "org.springframework.http.client.SimpleClientHttpRequest",
                "org.springframework.http.client.HttpComponentsClientHttpRequest",
                "org.apache.hc.client5.http.impl.classic.InternalHttpClient",
                "org.apache.hc.client5.http.impl.classic.ExecChainElement",
                "org.springframework.http.client.reactive.ReactorClientHttpConnector",
                "org.springframework.boot.resttestclient.TestRestTemplate",
                "org.springframework.http.client.reactive.JdkClientHttpConnector")) {
            var hint = hints.reflection().getTypeHint(org.springframework.aot.hint.TypeReference.of(type));
            assertNotNull(hint, type);
            assertTrue(hint.getMemberCategories().contains(org.springframework.aot.hint.MemberCategory
                    .ACCESS_DECLARED_FIELDS), type);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void ac_test_40_mock_bound_clients_keep_connectors_and_do_not_warn(boolean guard) {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var web = WebTestClient.bindToRouterFunction(RouterFunctions.route(GET("/mock"),
                request -> ServerResponse.ok().bodyValue("mock"))).build();
        var rest = RestTestClient.bindToController(new MockEndpoint()).build();
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RecordingHttpSupport.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        var previous = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.WARN);
        logger.addAppender(events);
        try {
            new ApplicationContextRunner().withPropertyValues("topolith.test.record-calls.redirect-guard=" + guard)
                    .withInitializer(context -> context.addBeanFactoryPostProcessor(
                            beans -> RecordingHttpSupport.install(context, recorder)))
                    .withBean(WebTestClient.class, () -> web).withBean(RestTestClient.class, () -> rest)
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        context.getBean(WebTestClient.class).get().uri("/mock").exchange().expectStatus().isOk()
                            .expectBody(String.class).isEqualTo("mock");
                        context.getBean(RestTestClient.class).get().uri("/mock").exchange().expectStatus().isOk()
                                .expectBody(String.class).isEqualTo("mock");
                        var support = context.getBean(RecordingHttpSupport.class);
                        assertNull(support.token(URI.create("http://localhost/mock"), () -> null));
                    });
            assertTrue(events.list.isEmpty(), events.list.toString());
        } finally { logger.detachAppender(events); logger.setLevel(previous); events.stop(); }
    }

    @org.springframework.web.bind.annotation.RestController
    static class MockEndpoint {
        @org.springframework.web.bind.annotation.GetMapping("/mock") String mock() { return "mock"; }
    }
}
