package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.OriginTrackedResource;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.boot.origin.PropertySourceOrigin;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.SpringBootContextLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTestContextBootstrapper;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate;
import org.springframework.test.context.support.DefaultBootstrapContext;
import org.springframework.test.context.support.TestPropertySourceUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Loaded packaged settings must agree with generated topology (R-TOPO-04). */
class TopologyPackagedConflictTest {
    private static final String MODE = "topolith.modules.sample.mode";
    private static final String GENERATED = TopologyEnvironmentPostProcessor.RESOURCE;

    @TempDir
    Path temp;

    @ParameterizedTest
    @ValueSource(strings = {"properties", "yml"})
    void ac_topo_13_packaged_properties_and_yaml_disagree(String extension) throws Exception {
        Path root = fixture(MODE + "=none\n");
        String name = "application." + extension;
        Fixtures.resource(root, name, modeConfig(extension, "internal"));
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/" + name).run(context ->
                    assertConflict(context.getStartupFailure(), MODE, "none", "internal", name + "] - 1:"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"properties", "yml"})
    void ac_topo_13_active_profile_disagrees(String extension) throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application." + extension, modeConfig(extension, "none"));
        String profile = "application-prod." + extension;
        Fixtures.resource(root, profile, modeConfig(extension, "internal"));
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/application." + extension)
                    .withPropertyValues("spring.profiles.active=prod")
                    .run(context -> assertConflict(context.getStartupFailure(), MODE,
                            "none", "internal", profile + "] - 1:"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"properties", "yml"})
    void ac_topo_13_classpath_import_disagrees(String extension) throws Exception {
        Path root = fixture(MODE + "=none\n");
        String imported = "imported." + extension;
        Fixtures.resource(root, "application.properties", "spring.config.import=classpath:/" + imported + "\n");
        Fixtures.resource(root, imported, modeConfig(extension, "internal"));
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).run(context -> assertConflict(context.getStartupFailure(), MODE,
                    "none", "internal", imported + "] - 1:"));
        }
    }

    @Test
    void ac_topo_13_default_properties_disagree_even_under_an_outside_override() throws Exception {
        Path root = fixture(MODE + "=none\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "optional:classpath:/application.properties", context -> {
                context.getEnvironment().getPropertySources().addLast(
                        new DefaultPropertiesPropertySource(Map.of(MODE, "internal")));
            }).withPropertyValues(MODE + "=none").run(context ->
                    assertConflict(context.getStartupFailure(), MODE, "none", "internal", "defaultProperties"));
        }
    }

    @Test
    void ac_topo_13_packaged_conflict_is_checked_beneath_an_outside_override() throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application.properties", MODE + "=internal\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues(MODE + "=none").run(context ->
                    assertConflict(context.getStartupFailure(), MODE, "none", "internal", "application.properties"));
        }
    }

    @Test
    void ac_topo_13_equal_profile_does_not_hide_a_conflicting_packaged_source() throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application.properties", MODE + "=internal\n");
        Fixtures.resource(root, "application-prod.properties", MODE + "=none\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("spring.profiles.active=prod").run(context ->
                    assertConflict(context.getStartupFailure(), MODE, "none", "internal", "application.properties"));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "topolith.modules.sample.expose.enabled, false, true",
            "topolith.modules.sample.remote.service-id, alpha, beta",
            "topolith.topology.deployable, host, other",
            "topolith.topology.sha256, abc123, def456"
    })
    void ac_topo_13_every_generated_key_is_checked(String key, String generated, String packaged) throws Exception {
        Path root = fixture(MODE + "=none\n" + key + "=" + generated + "\n");
        Fixtures.resource(root, "application.properties", key + "=" + packaged + "\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).run(context ->
                    assertConflict(context.getStartupFailure(), key, generated, packaged, "application.properties"));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "remote.service-id, remote.serviceId, alpha, beta, false",
            "remote.service-id, remote.service_id, alpha, beta, false",
            "mode, MODE, none, internal, false",
            "remote.service-id, remote.serviceId, alpha, beta, true",
            "remote.service-id, remote.service_id, alpha, beta, true",
            "mode, MODE, none, internal, true"
    })
    void ac_topo_13_relaxed_packaged_keys_are_checked_beneath_an_outside_override(
            String suffix, String alias, String generated, String packaged, boolean defaults) throws Exception {
        String key = "topolith.modules.sample." + suffix;
        String packagedKey = "topolith.modules.sample." + alias;
        Path root = fixture(MODE + "=none\n" + key + "=" + generated + "\n");
        Fixtures.resource(root, "application.properties", defaults ? "" : packagedKey + "=" + packaged + "\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/application.properties", context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.addFirst(new SimpleCommandLinePropertySource("--" + key + "=" + generated));
                if (defaults) {
                    sources.addLast(new DefaultPropertiesPropertySource(Map.of(packagedKey, packaged)));
                }
            }).run(context -> assertConflict(context.getStartupFailure(), key, generated, packaged,
                    defaults ? "defaultProperties" : "application.properties] - 1:"));
        }
    }

    @Test
    void ac_topo_13_repeated_processing_checks_later_packaged_config() throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application.properties", MODE + "=internal\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/application.properties", context ->
                    new TopologyEnvironmentPostProcessor().postProcessEnvironment(
                            context.getEnvironment(), application(loader)))
                    .run(context -> assertConflict(context.getStartupFailure(), MODE,
                            "none", "internal", "application.properties] - 1:"));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "expose.enabled, true, TRUE", "expose.enabled, false, off", "expose.enabled, true, 1",
            "remote.connect-timeout, 1s, 1000ms", "remote.read-timeout, PT1S, 1000"
    })
    void ac_topo_14_typed_values_use_binding_semantics(String suffix, String generated, String packaged)
            throws Exception {
        String key = "topolith.modules.sample." + suffix;
        Path root = fixture(MODE + "=internal\n" + key + "=" + generated + "\n");
        Fixtures.resource(root, "application.properties", key + "=" + packaged + "\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/application.properties", context ->
                    context.getEnvironment().getPropertySources().addLast(
                            new DefaultPropertiesPropertySource(Map.of(key, packaged))))
                    .run(context -> assertThat(context).hasNotFailed());
        }
    }

    @ParameterizedTest
    @CsvSource({"remote.service-id, 01, 1", "remote.service-id, true, TRUE",
            "remote.read-timeout, 1s, 2s", "expose.enabled, true, invalid", "expose.enabled, true, ''",
            "remote.read-timeout, 1s, invalid"})
    void ac_topo_13_strings_stay_exact_and_different_typed_values_conflict(
            String suffix, String generated, String packaged) throws Exception {
        String key = "topolith.modules.sample." + suffix;
        Path root = fixture(MODE + "=none\n" + key + "=" + generated + "\n");
        Fixtures.resource(root, "application.properties", key + "=" + packaged + "\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).run(context ->
                    assertConflict(context.getStartupFailure(), key, generated, packaged, "application.properties"));
        }
    }

    @Test
    void ac_topo_13_wrapped_classpath_origins_are_packaged() throws Exception {
        Path root = fixture(MODE + "=none\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            Resource resource = new ClassPathResource("wrapped.properties", loader);
            runner(loader, "optional:classpath:/application.properties", context ->
                    context.getEnvironment().getPropertySources().addFirst(wrappedSource(resource)))
                    .run(context -> assertConflict(context.getStartupFailure(), MODE,
                            "none", "internal", "wrapped.properties", "3:5"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", " NoNe "})
    void ac_topo_14_equal_packaged_and_default_modes_are_normalized(String mode) throws Exception {
        Path root = fixture(MODE + "=NoNe\n");
        Fixtures.resource(root, "application.properties", MODE + "=" + mode.stripLeading() + "\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/application.properties", context ->
                    context.getEnvironment().getPropertySources().addLast(
                            new DefaultPropertiesPropertySource(Map.of(MODE, mode))))
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.NONE);
                    });
        }
    }

    @Test
    void ac_topo_14_values_are_resolved_before_comparison_in_both_sources() throws Exception {
        Path root = fixture(MODE + "=${generated.mode}\ntopolith.topology.deployable=${host.name}\n");
        Fixtures.resource(root, "application.properties", MODE + "=${packaged.mode}\n"
                + "topolith.topology.deployable=${packaged.name}\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/application.properties", context ->
                    context.getEnvironment().getPropertySources().addLast(new DefaultPropertiesPropertySource(
                            Map.of(MODE, "${default.mode}", "topolith.topology.deployable", "${default.name}"))))
                    .withPropertyValues("generated.mode=none", "packaged.mode= NoNe ", "default.mode= NONE ",
                            "host.name=host", "packaged.name=host", "default.name=host")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.NONE);
                    });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ac_topo_13_unresolved_packaged_placeholders_are_compared_as_text(boolean equal) throws Exception {
        String key = "topolith.topology.deployable";
        String generated = "${missing.generated}";
        String packaged = equal ? generated : "${missing.packaged}";
        Path root = fixture(MODE + "=none\n" + key + "=" + generated + "\n");
        Fixtures.resource(root, "application.properties", key + "=" + packaged + "\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).run(context -> {
                if (equal) {
                    assertThat(context).hasNotFailed();
                } else {
                    assertConflict(context.getStartupFailure(), key, generated, packaged, "application.properties");
                }
            });
        }
    }

    @ParameterizedTest
    @CsvSource({"${cycle}/${alias}, ${cycle}/worker", "${cycle}/${alias}, ${cycle}/other",
            "${cycle}/${alias}, ${cycle}/${alias}", "${cycle}/${alias}, worker", "worker, ${cycle}/worker"})
    void ac_topo_14_circular_placeholders_defer_packaged_comparison(String generated, String packaged)
            throws Exception {
        String key = "topolith.topology.deployable";
        Path root = fixture(MODE + "=none\n" + key + "=" + generated + "\n");
        Fixtures.resource(root, "application.properties", key + "=" + packaged + "\ncycle=${cycle}\nalias=worker\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).run(context -> assertThat(context).hasNotFailed());
        }
    }

    @Test
    void ac_topo_13_main_application_checks_conflicts_with_a_source_named_bootstrap() throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application.properties", MODE + "=internal\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "classpath:/application.properties", context ->
                    context.getEnvironment().getPropertySources().addFirst(
                            new MapPropertySource("bootstrap", Map.of("spring.config.name", "application"))))
                    .run(context -> assertConflict(context.getStartupFailure(), MODE, "none", "internal",
                            "application.properties"));
        }
    }

    @ParameterizedTest
    @CsvSource({"url,http://sample:8080,http://different:8080", "service-id,sample,different"})
    void ac_topo_14_dynamic_property_source_can_resolve_a_packaged_comparison(
            String setting, String equal, String different) throws Exception {
        String key = "topolith.modules.sample.remote." + setting;
        Path root = fixture(MODE + "=external\n" + key + "=${late." + setting + "}\n");
        Fixtures.module(root, "sample", Fixtures.BASE + ".empty", List.of(Fixtures.BASE + ".empty.api"));
        Fixtures.resource(root, "late-topology.properties", key + "=" + equal + "\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var prepared = new AtomicBoolean();
            if (setting.equals("service-id")) {
                // With no Cloud integration, an equal comparison reaches the LoadBalancer prerequisite.
                assertThat(dynamicStartupFailure(loader, prepared))
                        .hasRootCauseInstanceOf(TopolithException.class).hasStackTraceContaining("TL0009:");
            } else {
                try (var context = dynamicContext(loader, prepared)) {
                    assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.EXTERNAL);
                    assertThat(context.getEnvironment().getProperty(key)).isEqualTo(equal);
                }
            }
        }

        Fixtures.resource(root, GENERATED, MODE + "=external\n" + key + "=" + different + "\n");
        Fixtures.resource(root, "late-topology.properties", key + "=${late." + setting + "}\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var prepared = new AtomicBoolean();
            assertConflict(dynamicStartupFailure(loader, prepared), key, different, equal, "late-topology.properties");
            assertThat(prepared).isTrue();
        }
    }

    private static Exception dynamicStartupFailure(ClassLoader loader, AtomicBoolean prepared) {
        return assertThrows(Exception.class, () -> {
            try (var context = dynamicContext(loader, prepared)) {
                assertThat(context.isActive()).isTrue();
            }
        });
    }

    private static ConfigurableApplicationContext dynamicContext(ClassLoader loader, AtomicBoolean prepared)
            throws Exception {
        var bootstrapper = new SpringBootTestContextBootstrapper();
        bootstrapper.setBootstrapContext(new DefaultBootstrapContext(DynamicHost.class,
                new DefaultCacheAwareContextLoaderDelegate()));
        var contextLoader = new SpringBootContextLoader() {
            @Override
            protected SpringApplication getSpringApplication() {
                SpringApplication application = application(loader);
                application.addInitializers(context -> prepared.set(true));
                return application;
            }
        };
        return (ConfigurableApplicationContext) contextLoader.loadContext(
                bootstrapper.buildMergedContextConfiguration());
    }

    @Test
    void ac_topo_14_generated_source_never_conflicts_with_itself_and_duplicate_processing_is_safe() throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application.properties", "remote.unused.url=https://unused.invalid\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).run(context -> {
                assertThat(context).hasNotFailed();
                var environment = context.getEnvironment();
                var original = environment.getPropertySources().get(TopologyEnvironmentPostProcessor.SOURCE_NAME);
                new TopologyEnvironmentPostProcessor().postProcessEnvironment(environment, application(loader));
                assertThat(environment.getPropertySources().get(TopologyEnvironmentPostProcessor.SOURCE_NAME))
                        .isSameAs(original);
                assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.NONE);
            });
        }
    }

    @Test
    void ac_topo_14_a_file_that_is_not_loaded_contributes_nothing() throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application.properties", MODE + "=none\n");
        Fixtures.resource(root, "application-unused.properties", MODE + "=internal\n");
        Fixtures.resource(root, "not-imported.yml", modeConfig("yml", "internal"));
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.NONE);
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"commandLine", "systemProperties", "environment", "testInline", "testFile", "properties"})
    void ac_topo_15_outside_sources_override_equal_packaged_and_generated_modes(String kind) throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, "application.properties", MODE + "=none\n");
        Fixtures.resource(root, "test-override.properties", MODE + "=internal\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            ApplicationContextRunner runner = runner(loader, "classpath:/application.properties", context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.addLast(new DefaultPropertiesPropertySource(Map.of(MODE, "none")));
                switch (kind) {
                    case "commandLine" -> sources.addFirst(new SimpleCommandLinePropertySource(
                            "--" + MODE + "=internal"));
                    case "environment" -> sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                            new SystemEnvironmentPropertySource(
                                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                                    Map.of("TOPOLITH_MODULES_SAMPLE_MODE", "internal")));
                    case "testInline" -> TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
                            context, MODE + "=internal");
                    case "testFile" -> TestPropertySourceUtils.addPropertiesFilesToEnvironment(
                            context, "classpath:/test-override.properties");
                    default -> { }
                }
            });
            if (kind.equals("systemProperties")) {
                runner = runner.withSystemProperties(MODE + "=internal");
            } else if (kind.equals("properties")) {
                runner = runner.withPropertyValues(MODE + "=internal");
            }
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getEnvironment().getProperty(MODE)).isEqualTo("internal");
                assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.INTERNAL);
            });
        }
    }

    @ParameterizedTest
    @CsvSource({"location, properties", "location, yml", "import, properties", "import, yml"})
    void ac_topo_15_filesystem_locations_and_imports_are_outside(String kind, String extension) throws Exception {
        Path root = fixture(MODE + "=none\n");
        Path outside = Fixtures.dir(temp, "outside");
        String name = "override." + extension;
        Fixtures.resource(outside, name, modeConfig(extension, "internal"));
        String location = outside.resolve(name).toUri().toString();
        Fixtures.resource(root, "application.properties", MODE + "=none\n"
                + (kind.equals("import") ? "spring.config.import=" + location + "\n" : ""));
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, kind.equals("location") ? location : "classpath:/application.properties").run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.INTERNAL);
            });
        }
    }

    @Test
    void ac_topo_15_wrapped_filesystem_origins_remain_outside() throws Exception {
        Path root = fixture(MODE + "=none\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            runner(loader, "optional:classpath:/application.properties", context ->
                    context.getEnvironment().getPropertySources().addFirst(
                            wrappedSource(new FileSystemResource(temp.resolve("outside.properties")))))
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context.getBean(Topology.class).mode("sample")).isEqualTo(Mode.INTERNAL);
                    });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_topo_15_outside_precedence_remains_command_line_then_system_then_environment(boolean commandLine)
            throws Exception {
        Path root = fixture(MODE + "=none\n");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            ApplicationContextRunner runner = runner(loader, "optional:classpath:/application.properties", context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                                Map.of("TOPOLITH_MODULES_SAMPLE_MODE", "internal")));
                if (commandLine) {
                    sources.addFirst(new SimpleCommandLinePropertySource("--" + MODE + "=internal"));
                }
            }).withSystemProperties(MODE + "=none");
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(Topology.class).mode("sample"))
                        .isEqualTo(commandLine ? Mode.INTERNAL : Mode.NONE);
            });
        }
    }

    private Path fixture(String generated) throws IOException {
        Path root = Fixtures.dir(temp, "host");
        Fixtures.module(root, "sample", Fixtures.BASE + ".empty", List.of());
        Fixtures.resource(root, GENERATED, generated);
        return root;
    }

    private static ApplicationContextRunner runner(ClassLoader loader) {
        return runner(loader, "classpath:/application.properties");
    }

    private static ApplicationContextRunner runner(ClassLoader loader, String location) {
        return runner(loader, location, context -> { });
    }

    private static ApplicationContextRunner runner(ClassLoader loader, String location,
                                                  Consumer<ConfigurableApplicationContext> beforeConfig) {
        return new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                .withPropertyValues("spring.config.location=" + location)
                .withInitializer(context -> {
                    beforeConfig.accept(context);
                    new ConfigDataApplicationContextInitializer().initialize(context);
                    new TopologyEnvironmentPostProcessor().postProcessEnvironment(
                            context.getEnvironment(), application(loader));
                });
    }

    private static SpringApplication application(ClassLoader loader) {
        return new SpringApplication(new DefaultResourceLoader(loader), Host.class);
    }

    private static String modeConfig(String extension, String mode) {
        return extension.equals("yml") ? "topolith.modules.sample.mode: " + mode + "\n" : MODE + "=" + mode + "\n";
    }

    private static OriginTrackedMapPropertySource wrappedSource(Resource resource) {
        Origin text = new TextResourceOrigin(resource, new TextResourceOrigin.Location(2, 4));
        Resource wrapped = OriginTrackedResource.of(OriginTrackedResource.of(resource, text), text);
        Origin origin = new TextResourceOrigin(wrapped, new TextResourceOrigin.Location(2, 4));
        var base = new MapPropertySource("base", Map.of());
        Origin nested = new PropertySourceOrigin(base, MODE, new PropertySourceOrigin(base, MODE, origin));
        return new OriginTrackedMapPropertySource("wrapped", Map.of(MODE, OriginTrackedValue.of("internal", nested)));
    }

    private static void assertConflict(Throwable failure, String key, String generated, String packaged,
                                       String... origins) {
        assertThat(failure).isNotNull();
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertThat(cause).isInstanceOf(TopolithException.class);
        assertThat(((TopolithException) cause).code()).isEqualTo(TopolithCode.TL0090);
        assertThat(cause.getMessage()).contains(key, "'" + generated + "'", "'" + packaged + "'",
                GENERATED, TopologyEnvironmentPostProcessor.SOURCE_NAME, "Remove", "regenerate");
        assertThat(cause.getMessage()).contains(origins);
    }

    @Configuration(proxyBeanMethods = false)
    @Import(TopolithAutoConfiguration.class)
    static class Host { }

    @SpringBootTest(classes = Host.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
            properties = "spring.config.location=classpath:/late-topology.properties")
    static class DynamicHost {
        @DynamicPropertySource
        static void lateProperties(DynamicPropertyRegistry registry) {
            registry.add("late.url", () -> "http://sample:8080");
            registry.add("late.service-id", () -> "sample");
        }
    }
}
