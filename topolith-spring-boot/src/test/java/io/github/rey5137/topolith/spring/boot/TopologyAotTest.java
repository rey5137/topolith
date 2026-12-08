package io.github.rey5137.topolith.spring.boot;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.errorfixture.clock.api.ClockContract;
import io.github.rey5137.topolith.spring.boot.errorfixture.host.ErrorHost;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import io.github.rey5137.topolith.spring.boot.internal.RecordedEntityClasses;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import io.github.rey5137.topolith.spring.boot.internal.ResilienceSettings;
import io.micrometer.observation.ObservationRegistry;
import liquibase.integration.spring.SpringLiquibase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.boot.SpringApplication;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.beans.factory.BeanDefinitionStoreException;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
    void ac_topo_17_generated_file_records_settings_and_unchanged_jvm_aot_starts() throws IOException {
        generatedFile(Map.of("topolith.modules.sample.mode", "internal",
                "topolith.modules.sample.expose.enabled", "true"), Map.of(), (build, runtime) -> {
                    assertNull(runtime.getStartupFailure());
                    RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
                    assertEquals(Map.of("sample", "internal"), recorded.modes());
                    assertEquals(Set.of("sample"), recorded.exposed());
                    assertTrue(runtime.containsBean("aotModuleBean"));
                });
    }

    @Test
    void ac_topo_17_aot_processing_rechecks_packaged_conflicts_with_late_placeholders() throws IOException {
        String key = "topolith.modules.sample.remote.url";
        String placeholder = "topolith.test.payment-url";
        topologyFile(temp, Map.of(key, "${" + placeholder + "}"));
        try (var loader = new Fixtures.RecordingLoader(temp);
                var build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            var sources = build.getEnvironment().getPropertySources();
            sources.addLast(new MapPropertySource("defaultProperties", Map.of(key, "http://payment:8080")));
            loadTopology(build);
            sources.addFirst(new MapPropertySource("late", Map.of(placeholder, "http://different:8080")));
            build.register(Host.class);
            failure(assertThrows(BeanDefinitionStoreException.class, () -> new ApplicationContextAotGenerator()
                    .processAheadOfTime(build, new TestGenerationContext(TopologyAotTest.class))),
                    TopolithCode.TL0090, key, "http://payment:8080", "http://different:8080");
        }
    }

    @Test
    void ac_topo_17_generated_file_changed_mode_fails_tl0063() throws IOException {
        generatedFile(Map.of("topolith.modules.sample.mode", "internal"),
                Map.of("topolith.modules.sample.mode", "none"), (build, runtime) ->
                        failure(runtime.getStartupFailure(), TopolithCode.TL0063, "sample", "internal", "none"));
    }

    @Test
    void ac_topo_17_generated_file_changed_expose_fails_tl0063() throws IOException {
        generatedFile(Map.of("topolith.modules.sample.mode", "internal",
                "topolith.modules.sample.expose.enabled", "true"),
                Map.of("topolith.modules.sample.expose.enabled", "false"), (build, runtime) ->
                        failure(runtime.getStartupFailure(), TopolithCode.TL0063, "sample", "true", "false"));
    }

    @Test
    void ac_topo_17_generated_file_url_and_timeout_are_runtime_settings() throws IOException {
        generatedFile(Map.of("topolith.modules.sample.mode", "external",
                "topolith.modules.sample.remote.url", "http://localhost:8090"),
                Map.of("topolith.modules.sample.remote.url", "http://localhost:9090",
                        "topolith.modules.sample.remote.read-timeout", "9s"), (build, runtime) -> {
                    assertNull(runtime.getStartupFailure());
                    assertTrue(runtime.getBean(RecordedTopology.class).serviceIds().isEmpty());
                    String group = ExternalClientProperties.groupPrefix("sample");
                    assertEquals("http://localhost:9090/sample",
                            runtime.getEnvironment().getProperty(group + "base-url"));
                    assertEquals("9s", runtime.getEnvironment().getProperty(group + "read-timeout"));
                });
    }

    @Test
    void ac_topo_18_generated_none_keeps_host_resource_hint_without_implementation_activation() throws IOException {
        generatedFile(Map.of("topolith.modules.sample.mode", "none"), Map.of(), (build, runtime) -> {
            assertNull(runtime.getStartupFailure());
            RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
            assertEquals(Map.of("sample", "none"), recorded.modes());
            assertTrue(recorded.exposed().isEmpty());
            assertTrue(recorded.serviceIds().isEmpty());
            assertTrue(recorded.audiences().isEmpty());
            assertFalse(runtime.containsBean("aotModuleBean"));
        });
    }

    @Test
    void ac_aot_07_runtime_uses_generated_content_without_scanning_or_package_info_reads() throws IOException {
        aot(Map.of("topolith.modules.sample.mode", "internal"), (build, runtime) -> {
            TopologyResolver.Resolution resolution = runtime.getBean(TopologyResolver.RESOLUTION_BEAN,
                    TopologyResolver.Resolution.class);
            assertEquals(Set.of("sample"), resolution.topology().internal());
            assertEquals(Set.of(), resolution.listed("sample"));
        });
    }

    @Test
    void ac_aud_24_generated_context_does_not_need_module_class_resources() throws IOException {
        generated(Map.of("topolith.modules.sample.mode", "internal"), Map.of(), null, false, Set.of(), root -> {
            for (String name : List.of("AotModuleConfiguration", "AotModuleConfiguration$MobileController",
                    "AotModuleConfiguration$PartnerController")) {
                Files.delete(root.resolve(MODULE.replace('.', '/') + "/" + name + ".class"));
            }
            return root;
        }, (build, runtime) -> assertNull(runtime.getStartupFailure(), () -> "" + runtime.getStartupFailure()));
    }

    @Test
    void ac_aud_24_aot_processing_checks_descriptor_even_without_handler_beans() throws IOException {
        audienceBuild(MODULE, List.of("AotModuleConfiguration$MobileController"), "internal",
                List.of(TopolithCode.TL0060), "sample", "mobile");
    }

    @Test
    void ac_aud_01_aot_processing_checks_invalid_names_without_handler_beans() throws IOException {
        audienceBuild("io.github.rey5137.topolith.spring.boot.audiencefixture.badname", List.of("BadController"),
                "internal", List.of(TopolithCode.TL0050, TopolithCode.TL0050, TopolithCode.TL0050), "Invalid");
    }

    @Test
    void ac_aud_03_aot_processing_checks_misplaced_annotations_without_handler_beans() throws IOException {
        audienceBuild("io.github.rey5137.topolith.spring.boot.audiencefixture.nonhandler", List.of("BadController"),
                "internal", List.of(TopolithCode.TL0050), "helper");
    }

    @Test
    void ac_aud_24_none_module_contributes_no_aot_declaration_check() throws IOException {
        audienceBuild(MODULE, List.of("AotModuleConfiguration$MobileController"), "none", List.of());
    }

    private void audienceBuild(String modulePackage, List<String> classes, String mode, List<TopolithCode> codes,
            String... details) throws IOException {
        Path root = Fixtures.dir(temp, "audience-build");
        Fixtures.module(root, "sample", modulePackage, List.of(modulePackage + ".api"));
        ModuleDeclarationsAotTest.declaration(root, modulePackage, "sample", Set.of());
        for (String name : classes) {
            String resource = modulePackage.replace('.', '/') + "/" + name + ".class";
            Path target = root.resolve(resource);
            Files.createDirectories(target.getParent());
            try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
                Files.copy(input, target);
            }
        }
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader)
                    .withPropertyValues("topolith.modules.sample.mode=" + mode, "spring.cloud.refresh.enabled=false")
                    .withInitializer(context -> context.addBeanFactoryPostProcessor(factory -> {
                        TopologyResolver.resolve(factory, context.getEnvironment(), loader);
                        new TopologyAotProcessor().processAheadOfTime(factory);
                    })).run(context -> {
                        if (codes.isEmpty()) {
                            assertNull(context.getStartupFailure());
                            assertTrue(loader.requested(modulePackage).isEmpty());
                        } else {
                            failure(context.getStartupFailure(), codes, details);
                        }
                    });
        }
    }

    @Test
    void ac_aot_07_generated_resolution_does_not_scan_api_exception_classes() throws IOException {
        aot(Map.of("topolith.modules.sample.mode", "internal"), (build, runtime) -> {
            ClassLoader loader = new AotRuntimeLoader(runtime.getClassLoader()) {
                @Override
                public java.util.Enumeration<URL> getResources(String name) throws IOException {
                    if (name.startsWith(MODULE.replace('.', '/') + "/api")) {
                        throw new AssertionError("AOT runtime scanned API classes: " + name);
                    }
                    return super.getResources(name);
                }
            };
            new ApplicationContextRunner().withClassLoader(loader)
                    .withPropertyValues("topolith.modules.sample.mode=internal", "spring.cloud.refresh.enabled=false")
                    .withInitializer(context -> {
                        context.getBeanFactory().registerSingleton(RecordedTopology.BEAN_NAME,
                                runtime.getBean(RecordedTopology.class));
                        context.getBeanFactory().registerSingleton(RecordedDescriptors.BEAN_NAME,
                                runtime.getBean(RecordedDescriptors.class));
                        context.addBeanFactoryPostProcessor(factory ->
                                TopologyResolver.resolve(factory, context.getEnvironment(), loader));
                    }).run(context -> assertNull(context.getStartupFailure()));
        });
    }

    @Test
    void ac_aot_07_none_module_migration_ownership_uses_runtime_resource_roots() throws IOException {
        Path runtimeRoot = temp.resolve("runtime-module");
        generated(Map.of("topolith.modules.sample.mode", "none"), Map.of(), null, false, Set.of(),
                root -> {
                    Fixtures.resource(root, "db/migration/V1__legacy.sql", "select 1;");
                    Fixtures.resource(root, "db/master.yaml", "databaseChangeLog: []\n");
                    return Files.move(root, runtimeRoot);
                }, (build, runtime) -> {
                    assertNull(runtime.getStartupFailure());
                    TopologyResolver.Resolution resolution = runtime.getBean(TopologyResolver.RESOLUTION_BEAN,
                            TopologyResolver.Resolution.class);
                    assertEquals(Map.of(runtimeRoot.toFile().toURI().toString(), "sample"), resolution.rootOwners());
                    assertEquals(Set.of(), resolution.topology().internal());
                    ApplicationContextRunner migrations = new ApplicationContextRunner()
                            .withClassLoader(runtime.getClassLoader()).withUserConfiguration(MigrationHost.class)
                            .withPropertyValues("topolith.modules.sample.mode=none",
                                    "spring.cloud.refresh.enabled=false")
                            .withInitializer(context -> {
                                for (String name : List.of(RecordedTopology.BEAN_NAME, RecordedDescriptors.BEAN_NAME)) {
                                    context.getBeanFactory().registerSingleton(name,
                                            runtime.getBeanFactory().getSingleton(name));
                                }
                            });
                    migrations.withBean(Flyway.class, () -> Flyway.configure(runtime.getClassLoader())
                                    .locations("classpath:db/migration").load())
                            .run(context -> failure(context.getStartupFailure(), TopolithCode.TL0020,
                                    "artifact of module 'sample'"));
                    migrations.withBean(SpringLiquibase.class, () -> {
                        SpringLiquibase liquibase = new SpringLiquibase();
                        liquibase.setChangeLog("classpath:db/master.yaml");
                        liquibase.setShouldRun(false);
                        return liquibase;
                    }).run(context -> failure(context.getStartupFailure(), TopolithCode.TL0020,
                            "artifact of module 'sample'"));
                });
    }

    @Test
    void ac_aot_07_generated_listed_contract_still_requires_a_provider() throws IOException {
        generatedClock("missing", new CallObservationTest.Recorder(), context ->
                failure(context.getStartupFailure(), TopolithCode.TL0044,
                        "module 'clock' lists " + ClockContract.class.getName() + " in provides", "Declare one @Bean"));
    }

    @Test
    void ac_aot_07_generated_listed_contract_keeps_boundary_and_observation_ownership() throws IOException {
        CallObservationTest.Recorder recorder = new CallObservationTest.Recorder();
        generatedClock("outside", recorder, context -> {
            assertNull(context.getStartupFailure());
            TransactionTemplate caller = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            caller.setName("caller");
            ClockContract clock = context.getBean(ClockContract.class);
            assertEquals("inactive:null", caller.execute(status -> clock.now()));
            assertEquals(1, recorder.calls().size());
            assertEquals("clock", recorder.calls().get(0).getLowCardinalityKeyValue("module.id").getValue());
            assertEquals(ClockContract.class.getName(),
                    recorder.calls().get(0).getLowCardinalityKeyValue("contract").getValue());
        });
    }

    private void generatedClock(String provider, CallObservationTest.Recorder recorder,
            Consumer<AssertableApplicationContext> check) throws IOException {
        Path root = Fixtures.dir(temp, "clock");
        ContractExceptionsTest.contracts(root, "clock", ClockContract.class);
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build",
                    Map.of("topolith.modules.clock.mode", "internal", "spring.cloud.refresh.enabled", "false")));
            build.registerBean("topolithEntityCheck", JpaModulesAutoConfiguration.EntityCheck.class);
            TopologyResolver.resolve(build.getBeanFactory(), build.getEnvironment(), loader);
            TestGenerationContext generation = new TestGenerationContext(TopologyAotTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            TestCompiler.forSystem().with(generation).compile(compiled -> {
                try (GenericApplicationContext recorded = new GenericApplicationContext()) {
                    ApplicationContextInitializer<GenericApplicationContext> generated = compiled.getInstance(
                            ApplicationContextInitializer.class, initializer);
                    generated.initialize(recorded);
                    new ApplicationContextRunner().withClassLoader(new AotRuntimeLoader(loader))
                            .withUserConfiguration(ErrorHost.class)
                            .withBean(ObservationRegistry.class, recorder::registry)
                            .withPropertyValues("spring.liquibase.enabled=false",
                                    "spring.data.jpa.repositories.enabled=false",
                                    "spring.autoconfigure.exclude="
                                            + "org.springframework.boot.hibernate.autoconfigure."
                                            + "HibernateJpaAutoConfiguration",
                                    "topolith.modules.clock.mode=internal", "test.clock.provider=" + provider)
                            .withInitializer(runtime -> {
                                for (String name : List.of(RecordedTopology.BEAN_NAME, RecordedDescriptors.BEAN_NAME,
                                        RecordedEntityClasses.BEAN_NAME)) {
                                    runtime.getBeanFactory().registerSingleton(name,
                                            recorded.getBeanFactory().getSingleton(name));
                                }
                            }).run(check::accept);
                }
            });
        }
    }

    @Test
    void ac_aot_07_generated_code_records_internal_listed_contracts_and_descriptor_content() throws IOException {
        recordsDescriptors("internal");
    }

    @Test
    void ac_aot_07_generated_code_records_loopback_listed_contracts_and_descriptor_content() throws IOException {
        recordsDescriptors("loopback");
    }

    private void recordsDescriptors(String mode) throws IOException {
        String contract = MODULE + ".api.ListedContract";
        generated(Map.of("topolith.modules.sample.mode", mode), Map.of(), null, false, Set.of(contract),
                (build, runtime) -> {
                    assertNull(runtime.getStartupFailure());
                    RecordedDescriptors recorded = runtime.getBean(RecordedDescriptors.class);
                    assertEquals(Map.of("sample", Set.of(contract)), recorded.listed());
                    assertEquals(recorded.listed(), TopologyResolver.resolve(runtime.getBeanFactory(),
                            runtime.getEnvironment(), runtime.getClassLoader()).listed());
                    DescriptorDiscovery.Found found = DescriptorDiscovery.discover(build.getClassLoader());
                    assertEquals(found.modules(), recorded.modules().entrySet().stream()
                            .map(entry -> Descriptors.parseModule(entry.getKey(), new ByteArrayInputStream(
                                    entry.getValue().getBytes(StandardCharsets.US_ASCII)))).toList());
                    assertEquals(found.apis(), recorded.apis().entrySet().stream()
                            .map(entry -> Descriptors.parseApi(entry.getKey(), new ByteArrayInputStream(
                                    entry.getValue().getBytes(StandardCharsets.US_ASCII)))).toList());
                    assertEquals(found.importOwners(), recorded.importOwners());
                    assertFalse(build.containsBean(RecordedDescriptors.BEAN_NAME));
                });
    }

    @Test
    void ac_aot_07_none_generates_no_listed_set_or_declaration_read() throws IOException {
        aot(Map.of("topolith.modules.sample.mode", "none"), (build, runtime) -> {
            assertTrue(runtime.getBean(RecordedDescriptors.class).listed().isEmpty());
            assertFalse(runtime.containsBean("aotModuleBean"));
        });
    }

    @Test
    void ac_aot_07_external_generates_no_listed_set_or_declaration_read() throws IOException {
        aot(Map.of("topolith.modules.sample.mode", "external",
                "topolith.modules.sample.remote.url", "http://localhost:8090"), (build, runtime) -> {
                    assertTrue(runtime.getBean(RecordedDescriptors.class).listed().isEmpty());
                    assertFalse(runtime.containsBean("aotModuleBean"));
                });
    }

    @Test
    void ac_aot_08_hand_written_descriptor_fails_aot_processing_with_module_named_tl0064() throws IOException {
        Path root = Fixtures.dir(temp, "hand-written");
        Fixtures.module(root, "hand-written", "com.example.handwritten", List.of("com.example.handwritten.api"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            for (String mode : List.of("internal", "loopback")) {
                new ApplicationContextRunner().withClassLoader(loader)
                        .withPropertyValues("topolith.modules.hand-written.mode=" + mode,
                                "spring.cloud.refresh.enabled=false")
                        .withInitializer(context -> context.addBeanFactoryPostProcessor(factory -> {
                            TopologyResolver.resolve(factory, context.getEnvironment(), loader);
                            new TopologyAotProcessor().processAheadOfTime(factory);
                        }))
                        .run(context -> failure(context.getStartupFailure(), TopolithCode.TL0064,
                                "module 'hand-written'", "@TopolithModule"));
            }
        }
    }

    @Test
    void ac_aot_07_recorded_descriptors_are_deeply_immutable() {
        Map<String, String> modules = new HashMap<>(Map.of("module", "content"));
        Map<String, String> apis = new HashMap<>(Map.of("api", "content"));
        Map<String, String> imports = new HashMap<>(Map.of("configuration", "sample"));
        Set<String> contracts = new HashSet<>(Set.of("contract"));
        Map<String, Set<String>> listed = new HashMap<>(Map.of("sample", contracts));
        RecordedDescriptors recorded = new RecordedDescriptors(modules, apis, imports, listed);
        modules.clear();
        apis.clear();
        imports.clear();
        contracts.clear();
        listed.clear();
        assertEquals(Map.of("module", "content"), recorded.modules());
        assertEquals(Map.of("api", "content"), recorded.apis());
        assertEquals(Map.of("configuration", "sample"), recorded.importOwners());
        assertEquals(Map.of("sample", Set.of("contract")), recorded.listed());
        assertThrows(UnsupportedOperationException.class, () -> recorded.modules().clear());
        assertThrows(UnsupportedOperationException.class, () -> recorded.apis().clear());
        assertThrows(UnsupportedOperationException.class, () -> recorded.importOwners().clear());
        assertThrows(UnsupportedOperationException.class, () -> recorded.listed().clear());
        assertThrows(UnsupportedOperationException.class, () -> recorded.listed().get("sample").clear());
    }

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
                    assertTrue(recorded.gateways().isEmpty());
                    assertTrue(recorded.httpInterfaces().isEmpty());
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
        RecordedTopology recorded = new RecordedTopology(modes, exposed, audiences, services, Map.of(),
                Map.of(), Map.of());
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
        generated(Map.of("topolith.modules.sample.mode", "internal"),
                present ? Map.of("topolith.modules.added.mode", "internal") : Map.of(), null, false, Set.of(),
                root -> {
                    if (!present) {
                        Files.delete(root.resolve("META-INF/topolith/modules/sample.properties"));
                    } else if (api) {
                        Fixtures.api(root, "added", Fixtures.BASE + ".added.api");
                    } else {
                        Fixtures.module(root, "added", Fixtures.BASE + ".added", List.of());
                    }
                    return root;
                }, (build, runtime) -> failure(runtime.getStartupFailure(), TopolithCode.TL0063,
                        present ? "added" : "sample", "recorded '" + (present ? "<absent>" : "internal") + "'",
                        "runtime '" + (present ? "internal" : "<absent>") + "'"));
    }

    @Test
    void ac_aot_02_missing_generated_descriptor_snapshot_fails_with_tl0063() {
        new ApplicationContextRunner().withUserConfiguration(Host.class)
                .withInitializer(context -> context.getBeanFactory().registerSingleton(RecordedTopology.BEAN_NAME,
                        new RecordedTopology(Map.of("sample", "internal"), Set.of(), Map.of(), Map.of(),
                                Map.of(), Map.of(), Map.of())))
                .run(context -> failure(context.getStartupFailure(), TopolithCode.TL0063,
                        "generated descriptor snapshot missing", "rebuild the AOT host"));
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
        failure(failure, List.of(code), details);
    }

    private static void failure(Throwable failure, List<TopolithCode> codes, String... details) {
        while (failure != null && !(failure instanceof TopolithException)) {
            failure = failure.getCause();
        }
        assertNotNull(failure);
        assertEquals(codes, ((TopolithException) failure).diagnostics().stream().map(d -> d.code()).toList());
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
        generated(settings, runtimeSettings, runtimeAudiences, removeMode, Set.of(), check);
    }

    private void generated(Map<String, Object> settings, Map<String, Object> runtimeSettings,
            Set<String> runtimeAudiences, boolean removeMode, Set<String> provides,
            BiConsumer<AnnotationConfigApplicationContext, AssertableApplicationContext> check) throws IOException {
        generated(settings, runtimeSettings, runtimeAudiences, removeMode, provides, root -> root, check);
    }

    private void generated(Map<String, Object> settings, Map<String, Object> runtimeSettings,
            Set<String> runtimeAudiences, boolean removeMode, Set<String> provides, RuntimeResources resources,
            BiConsumer<AnnotationConfigApplicationContext, AssertableApplicationContext> check) throws IOException {
        generated(settings, runtimeSettings, runtimeAudiences, removeMode, provides, resources, false, check);
    }

    private void generatedFile(Map<String, Object> settings, Map<String, Object> runtimeSettings,
            BiConsumer<AnnotationConfigApplicationContext, AssertableApplicationContext> check) throws IOException {
        generated(settings, Map.of(), null, false, Set.of(), root -> {
            Map<String, Object> values = new HashMap<>(settings);
            values.putAll(runtimeSettings);
            topologyFile(root, values);
            return root;
        }, true, check);
    }

    private static void topologyFile(Path root, Map<String, Object> settings) throws IOException {
        java.util.Properties values = new java.util.Properties();
        settings.forEach((key, value) -> values.setProperty(key, value.toString()));
        Path file = root.resolve(TopologyEnvironmentPostProcessor.RESOURCE);
        Files.createDirectories(file.getParent());
        try (Writer writer = Files.newBufferedWriter(file)) {
            values.store(writer, null);
        }
    }

    private static void loadTopology(org.springframework.context.ConfigurableApplicationContext context) {
        new TopologyEnvironmentPostProcessor().postProcessEnvironment(context.getEnvironment(),
                new SpringApplication(new DefaultResourceLoader(context.getClassLoader()), Host.class));
    }

    private void generated(Map<String, Object> settings, Map<String, Object> runtimeSettings,
            Set<String> runtimeAudiences, boolean removeMode, Set<String> provides, RuntimeResources resources,
            boolean fromFile,
            BiConsumer<AnnotationConfigApplicationContext, AssertableApplicationContext> check) throws IOException {
        Map<String, Object> properties = new HashMap<>(settings);
        properties.putIfAbsent("spring.cloud.refresh.enabled", "false");
        Path root = Fixtures.dir(temp, "module");
        Set<String> declared = new HashSet<>(provides);
        declared.add(MODULE + ".api.OmittedContract");
        ModuleDeclarationsAotTest.declaration(root, MODULE, "sample", declared);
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
                    .provides(provides).audiences(Set.of("mobile", "partner")).build(), writer);
        }
        if (!provides.isEmpty()) {
            Path api = root.resolve("META-INF/topolith/apis/sample.properties");
            Files.createDirectories(api.getParent());
            try (Writer writer = Files.newBufferedWriter(api)) {
                Descriptors.write(ModuleDescriptor.builder("sample").packageName(MODULE)
                        .apiPackages(List.of(MODULE + ".api")).apiVersion("1.0.0").provides(provides).build().api(),
                        writer);
            }
        }
        ClassLoader parent = getClass().getClassLoader();
        if (Set.of("none", "external").contains(settings.get("topolith.modules.sample.mode"))) {
            parent = new ClassLoader(parent) {
                @Override
                public java.util.Enumeration<URL> getResources(String name) throws IOException {
                    if (name.equals(MODULE.replace('.', '/') + "/package-info.class")) {
                        throw new AssertionError("Inactive module declaration was read: " + name);
                    }
                    return super.getResources(name);
                }
            };
        }
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(parent, root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            if (fromFile) {
                topologyFile(root, settings);
                build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build",
                        Map.of("spring.cloud.refresh.enabled", "false")));
                loadTopology(build);
            } else {
                build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", properties));
            }
            if (settings.get("topolith.modules.sample.mode").equals("loopback") || !provides.isEmpty()) {
                // Exercise generated recording without activating contract providers or the loopback server.
                TopologyResolver.resolve(build.getBeanFactory(), build.getEnvironment(), loader);
            } else {
                build.register(Host.class);
            }
            TestGenerationContext generation = new TestGenerationContext(TopologyAotTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            if (fromFile) {
                assertTrue(RuntimeHintsPredicates.resource().forResource(TopologyEnvironmentPostProcessor.RESOURCE)
                        .test(generation.getRuntimeHints()));
            }
            if (runtimeAudiences != null) {
                try (Writer writer = Files.newBufferedWriter(descriptor)) {
                    Descriptors.write(ModuleDescriptor.builder("sample").packageName(MODULE)
                            .apiPackages(List.of(MODULE + ".api")).apiVersion("1.0.0")
                            .audiences(runtimeAudiences).build(), writer);
                }
            }
            Path runtimeRoot = resources.change(root);
            try (Fixtures.RecordingLoader runtimeLoader =
                    new Fixtures.RecordingLoader(loader.getParent(), runtimeRoot)) {
                TestCompiler.forSystem().with(generation).compile(compiled -> {
                    new ApplicationContextRunner(GenericApplicationContext::new)
                            .withClassLoader(new AotRuntimeLoader(runtimeLoader))
                            .withInitializer(runtime -> {
                                Map<String, Object> values = new HashMap<>(properties);
                                values.putAll(runtimeSettings);
                                if (removeMode) {
                                    values.remove("topolith.modules.sample.mode");
                                }
                                if (fromFile) {
                                    values.keySet().removeIf(key -> key.startsWith("topolith."));
                                }
                                runtime.getEnvironment().getPropertySources()
                                        .addFirst(new MapPropertySource("runtime", values));
                                if (fromFile) {
                                    Fixtures.asGeneratedHost(() -> loadTopology(runtime));
                                }
                                ApplicationContextInitializer<GenericApplicationContext> generated =
                                        compiled.getInstance(ApplicationContextInitializer.class, initializer);
                                generated.initialize((GenericApplicationContext) runtime);
                            }).run(runtime -> check.accept(build, runtime));
                });
            }
        }
    }

    private interface RuntimeResources {
        Path change(Path root) throws IOException;
    }

    private static class AotRuntimeLoader extends ClassLoader {
        AotRuntimeLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        public URL getResource(String name) {
            check(name);
            return super.getResource(name);
        }

        @Override
        public java.util.Enumeration<URL> getResources(String name) throws IOException {
            check(name);
            return super.getResources(name);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            check(name);
            return super.getResourceAsStream(name);
        }

        private static void check(String name) {
            // The architecture check may locate a known descriptor root; discovery enumerates these directories.
            if (name.endsWith("package-info.class") || name.equals(DescriptorDiscovery.MODULES)
                    || name.equals(DescriptorDiscovery.APIS)) {
                throw new AssertionError("AOT runtime scanned declaration or descriptor resources: " + name);
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import({TopolithAutoConfiguration.class, FlywayModulesAutoConfiguration.class,
            LiquibaseModulesAutoConfiguration.class})
    public static class MigrationHost {
    }

    @Configuration(proxyBeanMethods = false)
    @Import(TopolithAutoConfiguration.class)
    public static class Host {
    }
}
