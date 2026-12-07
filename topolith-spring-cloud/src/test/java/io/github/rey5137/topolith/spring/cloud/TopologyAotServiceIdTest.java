package io.github.rey5137.topolith.spring.cloud;

import java.io.Writer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import com.sun.net.httpserver.HttpServer;
import reactor.core.publisher.Mono;
import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.TopolithAutoConfiguration;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import io.github.rey5137.topolith.spring.cloud.fixture.host.Host;
import io.github.rey5137.topolith.spring.cloud.fixture.aot.api.AotContract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@CompileWithForkedClassLoader
public class TopologyAotServiceIdTest {
    @TempDir
    Path temp;

    @Test
    void ac_topo_17_generated_file_service_id_records_and_unchanged_jvm_aot_starts() throws Exception {
        generated(settings(), Map.of(), false, true, (build, runtime) -> {
            assertNull(runtime.getStartupFailure());
            RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
            assertEquals(Map.of("sample", "external"), recorded.modes());
            assertEquals(Map.of("sample", "sample-service"), recorded.serviceIds());
        });
    }

    @Test
    void ac_topo_17_generated_file_service_id_change_fails_tl0063_with_both_values() throws Exception {
        generated(settings(), Map.of("topolith.modules.sample.remote.service-id", "other-service"), false, true,
                (build, runtime) -> drift(runtime, "other-service"));
    }

    @Test
    void ac_aot_01_external_service_id_is_recorded_in_generated_code() throws Exception {
        generated(settings(), Map.of(), false, (build, runtime) -> {
            assertNull(runtime.getStartupFailure());
            RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
            assertEquals(Map.of("sample", "external"), recorded.modes());
            assertEquals(Map.of("sample", "sample-service"), recorded.serviceIds());
            assertEquals(Set.of(), recorded.exposed());
            assertTrue(recorded.audiences().isEmpty());
        });
    }

    @Test
    void ac_aot_02_changed_service_id_fails_generated_startup_with_tl0063() throws Exception {
        generated(settings(), Map.of("topolith.modules.sample.remote.service-id", "other-service"), false,
                (build, runtime) -> drift(runtime, "other-service"));
    }

    @Test
    void ac_aot_02_removing_service_id_fails_generated_startup_with_tl0063() throws Exception {
        generated(settings(), Map.of("topolith.modules.sample.remote.service-id", "",
                "topolith.modules.sample.remote.url", "http://localhost:8090"), false,
                (build, runtime) -> drift(runtime, "null"));
    }

    private static void drift(AssertableApplicationContext runtime, String requested) {
        Throwable failure = runtime.getStartupFailure();
        while (failure != null && !(failure instanceof TopolithException)) {
            failure = failure.getCause();
        }
        assertNotNull(failure);
        assertEquals(List.of(TopolithCode.TL0063),
                ((TopolithException) failure).diagnostics().stream().map(d -> d.code()).toList());
        for (String value : List.of("sample", "service-id", "recorded", "sample-service", "runtime", requested)) {
            assertTrue(failure.getMessage().contains(value), failure.getMessage());
        }
    }

    @Test
    void ac_aot_03_ac_aot_05_generated_children_retain_host_clients_and_use_runtime_settings() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sample/ping", exchange -> {
            int count = calls.incrementAndGet();
            byte[] body = "pong".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(count < 3 ? 503 : 200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            Map<String, Object> settings = new HashMap<>(settings());
            settings.put("topolith.modules.other.mode", "external");
            settings.put("topolith.modules.other.remote.service-id", "other-service");
            settings.put("topolith.modules.absent.mode", "none");
            settings.put("topolith.modules.absent.remote.service-id", "leftover-service");
            settings.put("spring.cloud.loadbalancer.eager-load.clients[0]", "host-service");
            settings.put("spring.cloud.loadbalancer.eager-load.clients[1]", "sample-service");
            settings.put("topolith.modules.sample.remote.retry.max-attempts", "2");
            settings.put("topolith.modules.sample.remote.retry.initial-backoff", "1ms");
            settings.put("topolith.modules.sample.remote.connect-timeout", "1s");
            settings.put("topolith.modules.sample.remote.read-timeout", "1s");
            settings.put("spring.cloud.discovery.client.simple.instances.sample-service[0].uri", "http://127.0.0.1:1");
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
            generated(settings, Map.of("topolith.modules.sample.remote.retry.max-attempts", "3",
                    "spring.cloud.discovery.client.simple.instances.sample-service[0].uri", endpoint,
                    "spring.cloud.discovery.client.simple.instances.other-service[0].uri", endpoint), true,
                    (build, runtime) -> {
                        org.assertj.core.api.Assertions.assertThat(runtime).hasNotFailed();
                        assertEquals(List.of("host-service", "sample-service", "other-service"),
                                Binder.get(build.getEnvironment()).bind(
                                        "spring.cloud.loadbalancer.eager-load.clients", Bindable.listOf(String.class))
                                        .orElseThrow(AssertionError::new));
                        LoadBalancerClientFactory factory = runtime.getBean(LoadBalancerClientFactory.class);
                        Map<?, ?> initializers = (Map<?, ?>) ReflectionTestUtils.getField(factory,
                                "applicationContextInitializers");
                        assertNotNull(initializers);
                        assertEquals(Set.of("host-service", "sample-service", "other-service"), initializers.keySet());
                        assertEquals("pong", runtime.getBean(AotContract.class).ping());
                        assertEquals(3, calls.get());
                        assertTrue(Mono.from(factory.getInstance("other-service").choose()).block(Duration.ofSeconds(2))
                                .hasServer());
                        assertFalse(factory.getContextNames().contains("leftover-service"));
                        assertFalse(runtime.getBean(RecordedTopology.class).serviceIds().containsKey("absent"));
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void ac_aot_06_none_keeps_host_clients_and_records_no_leftover_service_id() throws Exception {
        Map<String, Object> settings = new HashMap<>(settings());
        settings.put("topolith.modules.sample.mode", "none");
        settings.put("spring.cloud.loadbalancer.eager-load.clients", "host-service");
        generated(settings, Map.of("topolith.modules.sample.remote.service-id", "runtime-leftover"), false,
                (build, runtime) -> {
            assertNull(runtime.getStartupFailure());
            assertEquals("host-service", build.getEnvironment()
                    .getProperty("spring.cloud.loadbalancer.eager-load.clients"));
            RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
            assertEquals(Map.of("sample", "none"), recorded.modes());
            assertTrue(recorded.serviceIds().isEmpty());
            assertTrue(recorded.exposed().isEmpty());
            assertTrue(recorded.audiences().isEmpty());
        });
    }

    @Test
    void ac_aot_04_unset_refresh_with_cloud_fails_with_tl0065() {
        new ApplicationContextRunner().withUserConfiguration(TopolithAutoConfiguration.class)
                .withInitializer(context -> context.addBeanFactoryPostProcessor(factory -> SpringFactoriesLoader
                        .forResourceLocation("META-INF/spring/aot.factories", context.getClassLoader())
                        .load(BeanFactoryInitializationAotProcessor.class).stream()
                        .filter(processor -> processor.getClass().getName().equals(
                                "io.github.rey5137.topolith.spring.boot.TopologyAotProcessor"))
                        .forEach(processor -> processor.processAheadOfTime(factory))))
                .run(context -> {
                    assertTrue(org.springframework.util.ClassUtils.isPresent(
                            "org.springframework.cloud.context.scope.refresh.RefreshScope",
                            getClass().getClassLoader()));
                    Throwable failure = context.getStartupFailure();
                    while (failure != null && !(failure instanceof TopolithException)) {
                        failure = failure.getCause();
                    }
                    assertNotNull(failure);
                    assertEquals(List.of(TopolithCode.TL0065), ((TopolithException) failure).diagnostics().stream()
                            .map(diagnostic -> diagnostic.code()).toList());
                    assertTrue(failure.getMessage().contains("spring.cloud.refresh.enabled"), failure.getMessage());
                });
    }

    private static Map<String, Object> settings() {
        return Map.of("topolith.modules.sample.mode", "external",
                "topolith.modules.sample.remote.service-id", "sample-service", "spring.cloud.refresh.enabled", "false");
    }

    Class<?> hostConfiguration() { return Host.class; }
    Map<String, Object> hostProperties() { return Map.of(); }

    private void generated(Map<String, Object> settings, Map<String, Object> runtimeSettings, boolean clients,
            BiConsumer<AnnotationConfigApplicationContext, AssertableApplicationContext> check) throws IOException {
        generated(settings, runtimeSettings, clients, false, check);
    }

    private void generated(Map<String, Object> settings, Map<String, Object> runtimeSettings, boolean clients,
            boolean fromFile,
            BiConsumer<AnnotationConfigApplicationContext, AssertableApplicationContext> check) throws IOException {
        for (String key : settings.keySet()) {
            if (!key.startsWith("topolith.modules.") || !key.endsWith(".mode")) {
                continue;
            }
            String id = key.substring("topolith.modules.".length(), key.length() - ".mode".length());
            Path descriptor = temp.resolve("META-INF/topolith/apis/" + id + ".properties");
            Files.createDirectories(descriptor.getParent());
            try (Writer writer = Files.newBufferedWriter(descriptor)) {
                var api = ApiDescriptor.builder(id).apiVersion("1.0.0")
                        .apiPackages(List.of("fixture.sample.api"));
                if (clients && id.equals("sample")) {
                    api.apiPackages(List.of(AotContract.class.getPackageName()))
                            .provides(List.of(AotContract.class.getName()))
                            .idempotent(List.of(AotContract.class.getName() + "#ping"));
                }
                Descriptors.write(api.build(), writer);
            }
        }
        try (URLClassLoader loader = new URLClassLoader(new URL[] {temp.toUri().toURL()}, getClass().getClassLoader());
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            Map<String, Object> buildSettings = new HashMap<>(settings);
            if (clients) { buildSettings.putAll(hostProperties()); }
            if (fromFile) {
                topologyFile(settings);
                buildSettings.keySet().removeIf(key -> key.startsWith("topolith."));
            }
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", buildSettings));
            if (fromFile) { loadTopology(build); }
            build.register(clients ? hostConfiguration() : TopolithAutoConfiguration.class);
            TestGenerationContext generation = new TestGenerationContext(TopologyAotServiceIdTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            if (fromFile) {
                Map<String, Object> values = new HashMap<>(settings);
                values.putAll(runtimeSettings);
                topologyFile(values);
            }
            TestCompiler.forSystem().with(generation).compile(compiled -> {
                new ApplicationContextRunner(GenericApplicationContext::new).withClassLoader(loader)
                        .withInitializer(runtime -> {
                            Map<String, Object> values = new HashMap<>(settings);
                            if (clients) { values.putAll(hostProperties()); }
                            values.putAll(runtimeSettings);
                            if (fromFile) { values.keySet().removeIf(key -> key.startsWith("topolith.")); }
                            runtime.getEnvironment().getPropertySources()
                                    .addFirst(new MapPropertySource("runtime", values));
                            if (fromFile) { loadTopology(runtime); }
                            ApplicationContextInitializer<GenericApplicationContext> generated = compiled.getInstance(
                                    ApplicationContextInitializer.class, initializer);
                            generated.initialize((GenericApplicationContext) runtime);
                        }).run(runtime -> check.accept(build, runtime));
            });
        }
    }

    private void topologyFile(Map<String, Object> settings) throws IOException {
        java.util.Properties values = new java.util.Properties();
        settings.forEach((key, value) -> {
            if (key.startsWith("topolith.")) { values.setProperty(key, value.toString()); }
        });
        Path file = temp.resolve("META-INF/topolith/topology.properties");
        Files.createDirectories(file.getParent());
        try (Writer writer = Files.newBufferedWriter(file)) {
            values.store(writer, null);
        }
    }

    private static void loadTopology(ConfigurableApplicationContext context) {
        EnvironmentPostProcessor processor = (EnvironmentPostProcessor) org.springframework.beans.BeanUtils
                .instantiateClass(org.springframework.util.ClassUtils.resolveClassName(
                        "io.github.rey5137.topolith.spring.boot.TopologyEnvironmentPostProcessor",
                        context.getClassLoader()));
        processor.postProcessEnvironment(context.getEnvironment(),
                new SpringApplication(new DefaultResourceLoader(context.getClassLoader()),
                        TopolithAutoConfiguration.class));
    }
}
