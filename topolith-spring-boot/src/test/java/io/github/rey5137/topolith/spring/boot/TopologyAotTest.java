package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import io.github.rey5137.topolith.spring.boot.internal.ResilienceSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.beans.factory.aot.AotProcessingException;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@CompileWithForkedClassLoader
public class TopologyAotTest {
    private static final String MODULE = Fixtures.BASE + ".aot";

    @TempDir
    Path temp;

    @Test
    void ac_aot_01_generated_code_records_internal_mode_exposure_and_listed_audiences() throws Exception {
        records("internal");
    }

    @Test
    void ac_aot_01_generated_code_records_external_mode_and_listed_audiences() throws Exception {
        records("external");
    }

    private void records(String mode) throws Exception {
        Map<String, Object> settings = new HashMap<>();
        settings.put("topolith.modules.sample.mode", mode);
        if (mode.equals("external")) {
            settings.put("topolith.modules.sample.remote.url", "http://localhost:8090");
        } else if (mode.equals("internal")) {
            settings.put("topolith.modules.sample.expose.enabled", "true");
        }
        aot(settings, (build, runtime) -> {
            RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
            assertEquals(Map.of("sample", mode), recorded.modes());
            assertEquals(mode.equals("external") ? Set.of() : Set.of("sample"), recorded.exposed());
            assertEquals(Map.of("sample", Set.of("mobile", "partner")), recorded.audiences());
            assertTrue(recorded.serviceIds().isEmpty());
            assertEquals(!mode.equals("external"), runtime.containsBean("aotModuleBean"));
            assertFalse(build.containsBean(RecordedTopology.BEAN_NAME));
        });
    }

    @Test
    void ac_aot_01_loopback_records_its_resolved_mode_and_default_exposure() throws Exception {
        aot(Map.of("topolith.modules.sample.mode", "loopback"), (build, runtime) -> {
            RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
            assertEquals(Map.of("sample", "loopback"), recorded.modes());
            assertEquals(Set.of("sample"), recorded.exposed());
            assertEquals(Map.of("sample", Set.of("mobile", "partner")), recorded.audiences());
            assertTrue(recorded.serviceIds().isEmpty());
        });
    }

    @Test
    void ac_aot_06_none_records_only_its_mode_with_leftover_module_settings() throws Exception {
        aot(Map.of("topolith.modules.sample.mode", "none",
                "topolith.modules.sample.expose.enabled", "false",
                "topolith.modules.sample.remote.service-id", "leftover-service",
                "topolith.modules.sample.remote.url", "http://leftover.invalid",
                "topolith.modules.sample.remote.read-timeout", "1s"), (build, runtime) -> {
                    RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
                    assertEquals(Map.of("sample", "none"), recorded.modes());
                    assertTrue(recorded.exposed().isEmpty());
                    assertTrue(recorded.audiences().isEmpty());
                    assertTrue(recorded.serviceIds().isEmpty());
                    assertFalse(build.containsBeanDefinition(MODULE + ".AotModuleConfiguration"));
                    assertFalse(runtime.containsBean("aotModuleBean"));
                    assertTrue(((Fixtures.RecordingLoader) build.getClassLoader()).requested(MODULE).isEmpty());
                    assertNull(build.getEnvironment().getProperty(
                            "spring.cloud.loadbalancer.eager-load.clients"));
                });
    }

    @Test
    void ac_aot_01_no_topolith_resolution_contributes_nothing() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            assertNull(new TopologyAotProcessor().processAheadOfTime(context.getDefaultListableBeanFactory()));
        }
    }

    @Test
    void ac_aot_01_recorded_values_are_immutable() {
        Map<String, String> modes = new HashMap<>(Map.of("sample", "internal"));
        Set<String> exposed = new HashSet<>(Set.of("sample"));
        Set<String> names = new HashSet<>(Set.of("mobile"));
        Map<String, Set<String>> audiences = new HashMap<>(Map.of("sample", names));
        Map<String, String> services = new HashMap<>(Map.of("other", "other-service"));
        RecordedTopology recorded = new RecordedTopology(modes, exposed, audiences, services);
        modes.clear();
        exposed.clear();
        names.clear();
        audiences.clear();
        services.clear();
        assertEquals(Map.of("sample", "internal"), recorded.modes());
        assertEquals(Set.of("sample"), recorded.exposed());
        assertEquals(Map.of("sample", Set.of("mobile")), recorded.audiences());
        assertEquals(Map.of("other", "other-service"), recorded.serviceIds());
        assertThrows(UnsupportedOperationException.class, () -> recorded.audiences().get("sample").clear());
    }

    @Test
    void ac_aot_02_changed_mode_fails_generated_startup_with_tl0063() throws Exception {
        drift(Map.of("topolith.modules.sample.mode", "none"), null, "internal", "none");
    }

    @Test
    void ac_aot_02_missing_mode_fails_generated_startup_with_tl0063() throws Exception {
        generated(Map.of("topolith.modules.sample.mode", "internal"), Map.of(), null, true,
                (build, runtime) -> failure(runtime.getStartupFailure(), TopolithCode.TL0063,
                        "sample", "internal", "<unset>"));
    }

    @Test
    void ac_aot_02_invalid_runtime_mode_fails_with_tl0063() throws Exception {
        drift(Map.of("topolith.modules.sample.mode", "internl"), null, "internal", "internl");
    }

    @Test
    void ac_aot_02_runtime_only_module_fails_with_tl0063() throws Exception {
        membership(true, false);
    }

    @Test
    void ac_aot_02_runtime_only_api_fails_with_tl0063() throws Exception {
        membership(true, true);
    }

    @Test
    void ac_aot_02_recorded_module_missing_at_runtime_fails_with_tl0063() throws Exception {
        membership(false, false);
    }

    private void membership(boolean present, boolean api) throws IOException {
        Path root = Fixtures.dir(temp, "membership");
        if (present) {
            if (api) {
                Fixtures.api(root, "sample", MODULE + ".api");
            } else {
                Fixtures.module(root, "sample", MODULE, List.of());
            }
        }
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            Map<String, String> modes = present ? Map.of() : Map.of("sample", "internal");
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                    .withPropertyValues("topolith.modules.sample.mode=internal")
                    .withInitializer(context -> context.getBeanFactory().registerSingleton(RecordedTopology.BEAN_NAME,
                            new RecordedTopology(modes, Set.of(), Map.of(), Map.of())))
                    .run(context -> failure(context.getStartupFailure(), TopolithCode.TL0063, "sample",
                            "recorded '" + (present ? "<absent>" : "internal") + "'",
                            "runtime '" + (present ? "internal" : "<absent>") + "'"));
        }
    }

    @Test
    void ac_aot_02_invalid_runtime_exposure_preserves_tl0003() throws Exception {
        generated(Map.of("topolith.modules.sample.mode", "internal"),
                Map.of("topolith.modules.sample.expose.enabled", "invalid"), null, false,
                (build, runtime) -> failure(runtime.getStartupFailure(), TopolithCode.TL0003,
                        "sample", "expose.enabled", "invalid"));
    }

    @Test
    void ac_aot_02_changed_exposure_fails_generated_startup_with_tl0063() throws Exception {
        drift(Map.of("topolith.modules.sample.expose.enabled", "true"), null, "false", "true");
    }

    @Test
    void ac_aot_02_changed_listed_audiences_fail_generated_startup_with_tl0063() throws Exception {
        drift(Map.of(), Set.of("mobile"), "partner", "[mobile]");
    }

    private void drift(Map<String, Object> runtime, Set<String> audiences, String recorded, String requested)
            throws IOException {
        generated(Map.of("topolith.modules.sample.mode", "internal"), runtime, audiences, false,
                (build, context) -> failure(context.getStartupFailure(), TopolithCode.TL0063,
                        "sample", "recorded", recorded, "runtime", requested));
    }

    @Test
    void ac_aot_02_unchanged_topology_starts_generated_host() throws Exception {
        aot(Map.of("topolith.modules.sample.mode", "internal"),
                (build, runtime) -> assertTrue(runtime.containsBean("aotModuleBean")));
    }

    @Test
    void ac_aot_03_runtime_endpoint_timeout_and_resilience_are_used_without_refresh() throws Exception {
        Map<String, Object> runtimeSettings = Map.of("topolith.modules.sample.remote.url", "http://localhost:9090",
                "topolith.modules.sample.remote.read-timeout", "9s",
                "topolith.modules.sample.remote.connect-timeout", "3s",
                "topolith.modules.sample.remote.retry.multiplier", "3");
        generated(Map.of("topolith.modules.sample.mode", "external",
                "topolith.modules.sample.remote.url", "http://localhost:8090"), runtimeSettings, null, false,
                (build, context) -> {
                    assertNull(context.getStartupFailure());
                    var environment = context.getEnvironment();
                    String group = ExternalClientProperties.groupPrefix("sample");
                    assertEquals("http://localhost:9090/sample", environment.getProperty(group + "base-url"));
                    assertEquals("9s", environment.getProperty(group + "read-timeout"));
                    assertEquals("3s", environment.getProperty(group + "connect-timeout"));
                    assertEquals(3, ResilienceSettings.retry(Binder.get(environment), "sample").multiplier());
                    environment.getPropertySources().addFirst(new MapPropertySource("later",
                            Map.of("topolith.modules.sample.remote.url", "http://localhost:9999")));
                    context.getBean(TopolithRefresh.class).apply(Set.of("topolith.modules.sample.remote.url"));
                    assertEquals("http://localhost:9090/sample", environment.getProperty(group + "base-url"));
                });
    }

    @Test
    void ac_aot_04_refresh_enabled_fails_aot_processing_with_tl0065() throws Exception {
        try (AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("refresh",
                    Map.of("spring.cloud.refresh.enabled", "true")));
            build.register(Host.class);
            failure(assertThrows(AotProcessingException.class, () -> new ApplicationContextAotGenerator()
                    .processAheadOfTime(build, new TestGenerationContext(TopologyAotTest.class))),
                    TopolithCode.TL0065, "spring.cloud.refresh.enabled");
        }
    }

    @Test
    void ac_aot_04_unset_refresh_without_cloud_allows_aot_processing() {
        new ApplicationContextRunner().withUserConfiguration(Host.class)
                .withInitializer(context -> context.addBeanFactoryPostProcessor(
                        factory -> new TopologyAotProcessor().processAheadOfTime(factory)))
                .run(context -> {
                    assertFalse(org.springframework.util.ClassUtils.isPresent(
                            "org.springframework.cloud.context.scope.refresh.RefreshScope",
                            getClass().getClassLoader()));
                    assertNull(context.getStartupFailure());
                });
    }

    @Test
    void ac_aot_05_topology_processor_precedes_bean_registration_in_either_factory_order() throws Exception {
        String topology = TopologyAotProcessor.class.getName();
        String registration = "org.springframework.beans.factory.aot.BeanRegistrationsAotProcessor";
        for (List<String> order : List.of(List.of(registration, topology), List.of(topology, registration))) {
            Path root = Fixtures.dir(temp, order.getFirst().equals(topology) ? "forward" : "reverse");
            String resource = "META-INF/topolith/test-aot.factories";
            Fixtures.resource(root, resource,
                    BeanFactoryInitializationAotProcessor.class.getName() + "=" + String.join(",", order));
            try (URLClassLoader loader = new URLClassLoader(new URL[] {root.toUri().toURL()},
                    getClass().getClassLoader())) {
                List<BeanFactoryInitializationAotProcessor> processors = SpringFactoriesLoader
                        .forResourceLocation(resource, loader).load(BeanFactoryInitializationAotProcessor.class);
                assertEquals(List.of(topology, registration),
                        processors.stream().map(processor -> processor.getClass().getName()).toList());
                assertEquals(Ordered.HIGHEST_PRECEDENCE, ((Ordered) processors.getFirst()).getOrder());
            }
        }
    }

    @Test
    void ac_aot_04_refresh_false_allows_aot_processing() throws Exception {
        aot(Map.of("topolith.modules.sample.mode", "none"),
                (build, runtime) -> assertNotNull(runtime.getBean(RecordedTopology.class)));
    }

    private static void failure(Throwable failure, TopolithCode code, String... details) {
        while (failure != null && !(failure instanceof TopolithException)) {
            failure = failure.getCause();
        }
        assertNotNull(failure);
        assertEquals(List.of(code), ((TopolithException) failure).diagnostics().stream().map(d -> d.code()).toList());
        for (String detail : details) {
            assertTrue(failure.getMessage().contains(detail), failure.getMessage());
        }
    }

    private void aot(Map<String, Object> settings,
            BiConsumer<AnnotationConfigApplicationContext, GenericApplicationContext> check) throws IOException {
        generated(settings, Map.of(), null, false, (build, runtime) -> {
            assertNull(runtime.getStartupFailure());
            check.accept(build, (GenericApplicationContext) runtime.getSourceApplicationContext());
        });
    }

    private void generated(Map<String, Object> settings, Map<String, Object> runtimeSettings,
            Set<String> runtimeAudiences, boolean removeMode,
            BiConsumer<AnnotationConfigApplicationContext, AssertableApplicationContext> check) throws IOException {
        Map<String, Object> properties = new HashMap<>(settings);
        properties.putIfAbsent("spring.cloud.refresh.enabled", "false");
        Path root = Fixtures.dir(temp, "module");
        for (String name : List.of("AotModuleConfiguration", "AotModuleConfiguration$MobileController",
                "AotModuleConfiguration$PartnerController")) {
            String resource = MODULE.replace('.', '/') + "/" + name + ".class";
            Path target = root.resolve(resource);
            Files.createDirectories(target.getParent());
            try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
                Files.copy(input, target);
            }
        }
        Path descriptor = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(descriptor.getParent());
        try (Writer writer = Files.newBufferedWriter(descriptor)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName(MODULE)
                    .apiPackages(List.of(MODULE + ".api")).apiVersion("1.0.0")
                    .audiences(Set.of("mobile", "partner")).build(), writer);
        }
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", properties));
            if (settings.get("topolith.modules.sample.mode").equals("loopback")) {
                // Exercise recording separately from the servlet server required for loopback activation.
                TopologyResolver.resolve(build.getBeanFactory(), build.getEnvironment(), loader);
            } else {
                build.register(Host.class);
            }
            TestGenerationContext generation = new TestGenerationContext(TopologyAotTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            if (runtimeAudiences != null) {
                try (Writer writer = Files.newBufferedWriter(descriptor)) {
                    Descriptors.write(ModuleDescriptor.builder("sample").packageName(MODULE)
                            .apiPackages(List.of(MODULE + ".api")).apiVersion("1.0.0")
                            .audiences(runtimeAudiences).build(), writer);
                }
            }
            TestCompiler.forSystem().with(generation).compile(compiled -> {
                new ApplicationContextRunner(GenericApplicationContext::new).withClassLoader(loader)
                        .withInitializer(runtime -> {
                            Map<String, Object> values = new HashMap<>(properties);
                            values.putAll(runtimeSettings);
                            if (removeMode) {
                                values.remove("topolith.modules.sample.mode");
                            }
                            runtime.getEnvironment().getPropertySources()
                                    .addFirst(new MapPropertySource("runtime", values));
                            ApplicationContextInitializer<GenericApplicationContext> generated = compiled.getInstance(
                                    ApplicationContextInitializer.class, initializer);
                            generated.initialize((GenericApplicationContext) runtime);
                        }).run(runtime -> check.accept(build, runtime));
            });
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(TopolithAutoConfiguration.class)
    public static class Host {
    }
}
