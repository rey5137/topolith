package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.generate.GeneratedFiles;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.context.SpringBootContextLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.util.ClassUtils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Module configuration under AOT: recorded presence and inventory, hints and drift (R-AOT-01, R-AOT-02). */
@CompileWithForkedClassLoader
public class ModuleConfigurationAotTest {
    private static final String MODULES = "config/modules/";
    private static final String SAMPLE = "topolith.modules.sample.mode";

    @TempDir
    Path temp;

    // The forked class loader intercepts @Test methods only, so each host kind gets its own method.
    @Test
    void ac_conf_07_jvm_records_presence_inventory_and_hints_and_starts_in_the_recorded_order() throws IOException {
        recordsAndStarts(false);
    }

    @Test
    void ac_conf_11_spring_test_aot_runtime_selects_module_configuration_from_copied_resources() throws IOException {
        Path module = Fixtures.dir(temp, "module");
        String packageName = Fixtures.BASE + ".configured.sample";
        Fixtures.module(module, "sample", packageName, List.of());
        ModuleDeclarationsAotTest.declaration(module, packageName, "sample", Set.of());
        Fixtures.resource(module, MODULES + "sample.yml", "sample: {key: from-module}");
        Path testClasses = Fixtures.dir(temp, "test-classes");
        Map<String, Object> properties = Map.of(SAMPLE, "internal", "spring.cloud.refresh.enabled", "false");

        URL[] classpath = {testClasses.toUri().toURL(), module.toUri().toURL()};
        try (var loader = new URLClassLoader(classpath, Fixtures.class.getClassLoader());
                var build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", properties));
            new TopologyEnvironmentPostProcessor().postProcessEnvironment(build.getEnvironment(),
                    application(loader, null));
            build.register(TopologyAotTest.Host.class);
            var generation = new TestGenerationContext(ModuleConfigurationAotTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            var resources = generation.getGeneratedFiles().getGeneratedFiles(GeneratedFiles.Kind.RESOURCE);
            for (String name : resources.keySet()) {
                if (name.startsWith("META-INF/native-image/")) {
                    copyGeneratedResource(generation, name, testClasses);
                }
            }

            var runtimeLoader = new NoScanLoader(loader);
            var contextLoader = new SpringBootContextLoader() {
                @Override
                protected SpringApplication getSpringApplication() {
                    return application(runtimeLoader, null);
                }
            };
            var merged = new MergedContextConfiguration(ModuleConfigurationAotTest.class, new String[0],
                    new Class<?>[] {TopologyAotTest.Host.class}, Set.of(), new String[0], List.of(),
                    new String[] {SAMPLE + "=internal", "spring.cloud.refresh.enabled=false"}, Set.of(),
                    contextLoader, null, null);
            TestCompiler.forSystem().with(generation).compile(compiled -> Fixtures.asGeneratedHost(() -> {
                ApplicationContextInitializer<GenericApplicationContext> generated =
                        compiled.getInstance(ApplicationContextInitializer.class, initializer);
                var context = assertDoesNotThrow(() -> contextLoader.loadContextForAotRuntime(merged,
                        runtime -> generated.initialize((GenericApplicationContext) runtime)));
                try (var runtime = (ConfigurableApplicationContext) context) {
                    assertEquals("from-module", runtime.getEnvironment().getProperty("sample.key"));
                    assertEquals(Map.of("sample", paths("sample.yml")),
                            ModuleConfiguration.selected(runtime.getEnvironment()));
                }
            }));
            assertTrue(Files.isRegularFile(testClasses.resolve(
                    "META-INF/native-image/io.github.rey5137/topolith/aot-module-configuration")));
        }
    }

    @Test
    void ac_conf_07_native_selection_from_the_recorded_inventory_starts_in_the_recorded_order() throws IOException {
        recordsAndStarts(true);
    }

    @Test
    void ac_conf_07_jvm_aot_records_and_replays_yaml_from_executable_classes() throws IOException {
        recordsExecutableYaml("BOOT-INF", false);
    }

    @Test
    void ac_conf_07_jvm_aot_records_and_replays_yaml_from_executable_war_classes() throws IOException {
        recordsExecutableYaml("WEB-INF", false);
    }

    @Test
    void ac_conf_07_native_replay_uses_the_recorded_yaml_digest_from_executable_classes() throws IOException {
        recordsExecutableYaml("BOOT-INF", true);
    }

    private void recordsExecutableYaml(String layout, boolean nativeImage) throws IOException {
        new Run(List.of(), List.of()).repackaged(layout).nativeImage(nativeImage)
                .beforeBuild(root -> Fixtures.resource(root, MODULES + "sample.yaml", "sample: {yaml: classes}"))
                .run((hints, context) -> {
                    assertNull(context.getStartupFailure(), () -> "" + context.getStartupFailure());
                    var config = context.getBean(RecordedTopology.class).moduleConfig();
                    assertEquals(Boolean.TRUE, config.presence().get("sample"));
                    assertEquals(paths("sample-a.yml", "sample-b.yml", "sample.properties", "sample.yaml",
                            "sample.yml"), config.candidates().get("sample"));
                    assertEquals(paths("sample.properties", "sample.yml", "sample.yaml"),
                            config.selected().get("sample"));
                    assertEquals(List.of(source("sample.properties"), source("sample.yml"), source("sample.yaml")),
                            moduleSources(context.getEnvironment()));
                    assertTrue(RuntimeHintsPredicates.resource().forResource(MODULES + "sample.yaml").test(hints));
                    assertEquals("classes", context.getEnvironment().getProperty("sample.yaml"));
                });
    }

    @Test
    void ac_conf_07_jvm_aot_replays_the_default_profile_yaml() throws IOException {
        replaysDefaultProfileYaml(false);
    }

    @Test
    void ac_conf_07_native_replays_the_default_profile_yaml() throws IOException {
        replaysDefaultProfileYaml(true);
    }

    private void replaysDefaultProfileYaml(boolean nativeImage) throws IOException {
        String file = "sample-x.yaml";
        new Run(List.of(), List.of()).nativeImage(nativeImage).defaultProfile("x")
                .onlySampleFile(file, "sample: {key: default-x}")
                .run((hints, context) -> {
                    assertNull(context.getStartupFailure(), () -> "" + context.getStartupFailure());
                    var config = context.getBean(RecordedTopology.class).moduleConfig();
                    assertEquals(paths(file), config.candidates().get("sample"));
                    assertEquals(paths(file), config.selected().get("sample"));
                    var environment = context.getEnvironment();
                    assertEquals(0, environment.getActiveProfiles().length);
                    assertEquals(List.of("x"), List.of(environment.getDefaultProfiles()));
                    assertEquals(List.of(source(file)), moduleSources(environment));
                    assertEquals("default-x", environment.getProperty("sample.key"));
                });
    }

    private void recordsAndStarts(boolean nativeImage) throws IOException {
        // Profile 'extra' would select plain-extra.yml as a variant of plain, but the longer id owns it (D-267).
        new Run(List.of("extra", "a"), List.of("extra", "a")).nativeImage(nativeImage).run((hints, context) -> {
            assertNull(context.getStartupFailure(), () -> "" + context.getStartupFailure());
            var config = context.getBean(RecordedTopology.class).moduleConfig();
            assertEquals(Map.of("other", true, "plain", false, "plain-extra", true, "sample", true),
                    config.presence());
            assertEquals(Map.of("plain", List.of(), "sample", paths("sample-a.yml", "sample-b.yml",
                    "sample.properties", "sample.yml")), config.candidates());
            assertEquals(List.of("sample"), config.selectedModules());
            assertEquals(Map.of("sample", paths("sample-a.yml", "sample.properties", "sample.yml")),
                    config.selected());
            assertEquals(List.of(source("sample-a.yml"), source("sample.properties"), source("sample.yml")),
                    moduleSources(context.getEnvironment()));
            assertEquals("a", context.getEnvironment().getProperty("sample.key"));
            assertEquals("base", context.getEnvironment().getProperty("sample.base"));
            // A none module records presence only: no inventory, hint or value (INV-2).
            assertNull(context.getEnvironment().getProperty("other.key"));
            assertNull(context.getEnvironment().getProperty("plain-extra.key"));
            for (String path : paths("sample-a.yml", "sample-b.yml", "sample.properties", "sample.yml")) {
                assertTrue(RuntimeHintsPredicates.resource().forResource(path).test(hints), path);
            }
            assertTrue(RuntimeHintsPredicates.resource().forResource(NativeModuleConfiguration.MANIFEST)
                    .test(hints));
            assertFalse(RuntimeHintsPredicates.resource().forResource(MODULES + "other.yaml").test(hints));
            assertFalse(RuntimeHintsPredicates.resource().forResource(MODULES + "plain-extra.yml").test(hints));
        });
    }

    @Test
    void ac_conf_11_jvm_aot_missing_descriptor_fails_with_tl0063_not_tl0095() throws IOException {
        // The module's JAR is gone at runtime, but its mode is still set: drift, not a late mode change.
        new Run(List.of("a"), List.of("a")).change(root -> Files.delete(root.resolve(DescriptorDiscovery.MODULES
                + "sample.properties"))).run((hints, context) -> {
                    TopolithException failure = topolith(context.getStartupFailure());
                    assertFalse(failure.diagnostics().isEmpty());
                    assertTrue(failure.diagnostics().stream().allMatch(d -> d.code() == TopolithCode.TL0063),
                            failure.getMessage());
                    assertTrue(failure.getMessage().contains("module 'sample'"), failure.getMessage());
                });
    }

    @Test
    void ac_conf_08_reversed_profiles_fail_with_tl0063_naming_the_module_and_both_lists() throws IOException {
        new Run(List.of("a", "b"), List.of("b", "a")).run((hints, context) -> drift(context,
                paths("sample-b.yml", "sample-a.yml", "sample.properties", "sample.yml"),
                paths("sample-a.yml", "sample-b.yml", "sample.properties", "sample.yml")));
    }

    @Test
    void ac_conf_08_jvm_runtime_profile_selecting_an_inventory_variant_fails_with_tl0063() throws IOException {
        selectsInventoryVariant(false);
    }

    @Test
    void ac_conf_08_native_runtime_profile_selecting_an_inventory_variant_fails_with_tl0063() throws IOException {
        selectsInventoryVariant(true);
    }

    private void selectsInventoryVariant(boolean nativeImage) throws IOException {
        new Run(List.of("a"), List.of("a", "c")).nativeImage(nativeImage)
                .beforeBuild(root -> Fixtures.resource(root, MODULES + "sample-c.yaml", "sample: {key: c}"))
                .run((hints, context) -> drift(context, paths("sample-a.yml", "sample.properties", "sample.yml"),
                        paths("sample-c.yaml", "sample-a.yml", "sample.properties", "sample.yml")));
    }

    @Test
    void ac_conf_08_jvm_aot_selecting_the_build_inventory_yml_variant_fails_with_tl0063() throws IOException {
        selectsInventoryYml(false);
    }

    @Test
    void ac_conf_08_native_selecting_the_build_inventory_yml_variant_fails_with_tl0063() throws IOException {
        selectsInventoryYml(true);
    }

    private void selectsInventoryYml(boolean nativeImage) throws IOException {
        new Run(List.of("a"), List.of("a", "b")).nativeImage(nativeImage)
                .run((hints, context) -> drift(context, paths("sample-a.yml", "sample.properties", "sample.yml"),
                        paths("sample-b.yml", "sample-a.yml", "sample.properties", "sample.yml")));
    }

    @Test
    void ac_aot_02_jvm_aot_reports_the_required_module_cycle_before_drift() throws IOException {
        new Run(List.of(), List.of()).change(root -> {
            Fixtures.module(root, "plain", Fixtures.BASE + ".configured.plain", List.of(), "sample");
            Fixtures.module(root, "sample", Fixtures.BASE + ".configured.sample", List.of(), "plain");
        }).run((hints, context) -> {
            var failure = topolith(context.getStartupFailure());
            assertEquals(List.of(TopolithCode.TL0008), failure.diagnostics().stream().map(d -> d.code()).toList());
            assertTrue(failure.getMessage().contains("plain -> sample -> plain"), failure.getMessage());
        });
    }

    @Test
    void ac_desc_08_ac_aot_02_jvm_aot_rejects_an_identical_descriptor_from_a_runtime_only_jar() throws IOException {
        String descriptor = DescriptorDiscovery.MODULES + "sample.properties";
        Path duplicate = temp.resolve("z-duplicate.jar");
        new Run(List.of(), List.of()).runtimeJar(duplicate)
                .beforeBuild(root -> Files.delete(root.resolve(MODULES + "sample.properties")))
                .change(root -> Files.write(duplicate, DescriptorDiscoveryTest.jar(true, Map.of(
                        descriptor, Files.readAllBytes(root.resolve(descriptor)),
                        MODULES + "sample.yml", "sample: {key: duplicate}".getBytes(StandardCharsets.UTF_8)))))
                .run((hints, context) -> assertDuplicateSample(context, "/module/" + descriptor,
                        "z-duplicate.jar!/" + descriptor));
    }

    @Test
    void ac_conf_01_jvm_aot_rejects_foreign_only_configuration_for_a_recorded_module() throws IOException {
        Path runtimeResources = Fixtures.dir(temp, "manifest");
        new Run(List.of(), List.of())
                .change(root -> Fixtures.resource(runtimeResources, MODULES + "plain.yaml", "plain: {key: foreign}"))
                .run((hints, context) -> {
                    var failure = topolith(context.getStartupFailure());
                    assertEquals(List.of(TopolithCode.TL0096), failure.diagnostics().stream().map(d -> d.code())
                            .toList());
                    assertTrue(failure.getMessage().contains("'plain'"), failure.getMessage());
                    assertTrue(failure.getMessage().contains(MODULES + "plain.yaml"), failure.getMessage());
                });
    }

    @Test
    void ac_conf_08_removed_resource_fails_with_tl0063() throws IOException {
        new Run(List.of("a"), List.of("a")).change(root -> Files.delete(root.resolve(MODULES + "sample.properties")))
                .run((hints, context) -> drift(context, paths("sample-a.yml", "sample.properties", "sample.yml"),
                        paths("sample-a.yml", "sample.yml")));
    }

    @Test
    void ac_conf_08_added_resource_fails_with_tl0063() throws IOException {
        new Run(List.of("a"), List.of("a")).change(root -> Fixtures.resource(root, MODULES + "sample-a.properties",
                "sample.added=yes")).run((hints, context) -> drift(context,
                paths("sample-a.yml", "sample.properties", "sample.yml"),
                paths("sample-a.properties", "sample-a.yml", "sample.properties", "sample.yml")));
    }

    @Test
    void ac_conf_09_jvm_aot_validates_the_runtime_contents_of_a_recorded_resource() throws IOException {
        new Run(List.of(), List.of()).change(root -> Fixtures.resource(root, MODULES + "sample.properties",
                "server.port=8123")).run((hints, context) -> {
                    var failure = topolith(context.getStartupFailure());
                    assertEquals(TopolithCode.TL0093, failure.code());
                    assertTrue(failure.getMessage().contains("'" + MODULES + "sample.properties'"));
                    assertTrue(failure.getMessage().contains("'server.port'"));
                });
    }

    @Test
    void ac_conf_09_native_selection_validates_an_inventory_variant_when_it_is_loaded() throws IOException {
        new Run(List.of(), List.of("invalid")).nativeImage(true)
                .beforeBuild(root -> Fixtures.resource(root, MODULES + "sample-invalid.yml", "server: {port: 8123}"))
                .run((hints, context) -> {
                    var failure = topolith(context.getStartupFailure());
                    assertEquals(TopolithCode.TL0093, failure.code());
                    assertTrue(failure.getMessage().contains("'" + MODULES + "sample-invalid.yml'"));
                    assertTrue(failure.getMessage().contains("'server.port'"));
                });
    }

    @Test
    void ac_conf_10_jvm_aot_rechecks_recorded_descriptor_roots_and_names_the_first_owner() throws IOException {
        String path = "config/application-dev.yml";
        new Run(List.of(), List.of()).change(root -> Fixtures.resource(root, path, "sample: {key: invalid}"))
                .run((hints, context) -> {
                    var failure = topolith(context.getStartupFailure());
                    assertEquals(TopolithCode.TL0094, failure.code());
                    assertTrue(failure.getMessage().contains(path), failure.getMessage());
                    assertTrue(failure.getMessage().contains("'" + MODULES + "other.yml'"), failure.getMessage());
                });
    }

    @Test
    void ac_conf_10_jvm_aot_exempts_the_main_class_root() throws IOException {
        new Run(List.of(), List.of()).sharedHostRoot()
                .change(root -> Fixtures.resource(root, "application.yml", "sample: {key: host}"))
                .run((hints, context) -> assertNull(context.getStartupFailure(),
                        () -> "" + context.getStartupFailure()));
    }

    @Test
    void ac_conf_11_jvm_aot_late_mode_fails_with_tl0095_before_tl0063() throws IOException {
        lateMode(false);
    }

    @Test
    void ac_conf_11_native_late_mode_fails_with_tl0095_before_tl0063() throws IOException {
        lateMode(true);
    }

    @Test
    void ac_conf_11_native_late_mode_detects_an_inactive_yml_as_the_only_configuration() throws IOException {
        new Run(List.of("a"), List.of("a")).mode("none").nativeImage(true).late("internal")
                .onlySampleFile("sample-b.yml", "sample: {key: b}")
                .run((hints, context) -> assertModeMismatch(context, "none"));
    }

    @Test
    void ac_conf_11_unprepared_aot_runtime_uses_recorded_presence_when_build_selected_no_file() throws IOException {
        String file = "sample-b.yml";
        new Run(List.of("a"), List.of("a")).onlySampleFile(file, "sample: {key: b}")
                .change(root -> Files.delete(root.resolve(MODULES + file))).skipRuntimePreparation()
                .beforeRefresh(runtime -> {
                    var recorded = (RecordedTopology) runtime.getDefaultListableBeanFactory()
                            .getSingleton(RecordedTopology.BEAN_NAME);
                    var config = recorded.moduleConfig();
                    assertEquals(Boolean.TRUE, config.presence().get("sample"));
                    assertEquals(paths(file), config.candidates().get("sample"));
                    assertEquals(List.of(), config.selectedModules());
                    assertEquals(Map.of(), config.selected());
                }).run((hints, context) -> assertModeMismatch(context, "<not selected>"));
    }

    @Test
    void ac_conf_08_extra_recorded_module_in_resource_order_fails_with_tl0063() throws IOException {
        new Run(List.of(), List.of()).beforeRefresh(runtime -> {
            var factory = runtime.getDefaultListableBeanFactory();
            String name = RecordedTopology.BEAN_NAME;
            var recorded = (RecordedTopology) factory.getSingleton(name);
            var config = recorded.moduleConfig();
            var malformed = new RecordedTopology.ModuleConfig(config.presence(), config.candidates(),
                    List.of("sample", "extra"), config.selected());
            factory.destroySingleton(name);
            factory.registerSingleton(name, new RecordedTopology(recorded.modes(), recorded.exposed(),
                    recorded.audiences(), recorded.serviceIds(), recorded.audiencePaths(), recorded.gateways(),
                    recorded.httpInterfaces(), malformed));
        }).run((hints, context) -> {
            var failure = topolith(context.getStartupFailure());
            assertEquals(TopolithCode.TL0063, failure.code());
            assertTrue(failure.getMessage().contains("module 'extra': module configuration resource order"),
                    failure.getMessage());
            assertTrue(failure.getMessage().contains("<absent>"), failure.getMessage());
        });
    }

    @Test
    void ac_desc_08_ac_conf_11_native_refresh_rejects_duplicate_recorded_descriptors_before_late_mode()
            throws IOException {
        String descriptor = DescriptorDiscovery.MODULES + "sample.properties";
        String duplicate = "recorded-copy/" + descriptor;
        new Run(List.of(), List.of("a")).mode("none").nativeImage(true).late("internal")
                .beforeRefresh(runtime -> {
                    var factory = runtime.getDefaultListableBeanFactory();
                    String name = RecordedDescriptors.BEAN_NAME;
                    var recorded = (RecordedDescriptors) factory.getSingleton(name);
                    var modules = new HashMap<>(recorded.modules());
                    String original = modules.keySet().stream().filter(source -> source.endsWith(descriptor))
                            .findFirst().orElseThrow();
                    modules.put(duplicate, modules.get(original));
                    factory.destroySingleton(name);
                    factory.registerSingleton(name, new RecordedDescriptors(modules, recorded.apis(),
                            recorded.importOwners(), recorded.listed()));
                }).run((hints, context) -> assertDuplicateSample(context, "/module/" + descriptor, duplicate));
    }

    private void lateMode(boolean nativeImage) throws IOException {
        new Run(List.of(), List.of("a")).mode("none").nativeImage(nativeImage).late("internal")
                .run((hints, context) -> assertModeMismatch(context, "none"));
    }

    private static void assertModeMismatch(AssertableApplicationContext context, String selected) {
        TopolithException failure = topolith(context.getStartupFailure());
        assertEquals(List.of(TopolithCode.TL0095), failure.diagnostics().stream().map(d -> d.code()).toList(),
                failure.getMessage());
        assertTrue(failure.getMessage().contains("module 'sample' has mode '" + selected + "' at module "
                + "configuration selection and 'internal' at context refresh"), failure.getMessage());
    }

    private static void drift(AssertableApplicationContext context, List<String> recorded, List<String> runtime) {
        TopolithException failure = topolith(context.getStartupFailure());
        assertEquals(List.of(TopolithCode.TL0063), failure.diagnostics().stream().map(d -> d.code()).toList(),
                failure.getMessage());
        assertTrue(failure.getMessage().contains("module 'sample': module configuration resources recorded '"
                + recorded + "', runtime '" + runtime + "'"), failure.getMessage());
    }

    private static TopolithException topolith(Throwable failure) {
        while (failure != null && !(failure instanceof TopolithException)) {
            failure = failure.getCause();
        }
        assertNotNull(failure);
        return (TopolithException) failure;
    }

    private static void assertDuplicateSample(AssertableApplicationContext context, String first, String second) {
        var failure = topolith(context.getStartupFailure());
        assertEquals(List.of(TopolithCode.TL0006), failure.diagnostics().stream().map(d -> d.code()).toList(),
                failure.getMessage());
        assertTrue(failure.getMessage().contains("'sample'"), failure.getMessage());
        assertTrue(failure.getMessage().contains(first), failure.getMessage());
        assertTrue(failure.getMessage().contains(second), failure.getMessage());
    }

    private static List<String> paths(String... files) {
        List<String> paths = new ArrayList<>();
        for (String file : files) {
            paths.add(MODULES + file);
        }
        return paths;
    }

    private static String source(String file) {
        return "topolith module config 'sample' [" + MODULES + file + "]";
    }

    private static List<String> moduleSources(ConfigurableEnvironment environment) {
        return environment.getPropertySources().stream().map(PropertySource::getName)
                .filter(name -> name.startsWith("topolith module config ")).toList();
    }

    private static void copyGeneratedResource(TestGenerationContext generation, String name, Path classpath)
            throws IOException {
        Path file = classpath.resolve(name);
        Files.createDirectories(file.getParent());
        try (var in = generation.getGeneratedFiles().getGeneratedFile(GeneratedFiles.Kind.RESOURCE, name)
                .getInputStream()) {
            Files.copy(in, file);
        }
    }

    private static SpringApplication application(ClassLoader loader, Class<?> main) {
        var application = new SpringApplication(new DefaultResourceLoader(loader), TopologyAotTest.Host.class);
        application.setMainApplicationClass(main);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        return application;
    }

    private interface RootChange {
        void apply(Path root) throws IOException;
    }

    private interface Check {
        void accept(RuntimeHints hints, AssertableApplicationContext context);
    }

    /**
     * Builds an AOT host over modules {@code sample} (files), {@code plain} (no files) and {@code other} ({@code none},
     * files), then starts the generated host. A native run selects files from the generated inventory alone.
     */
    private final class Run {
        private final List<String> buildProfiles;
        private final List<String> runtimeProfiles;
        private String mode = "internal";
        private String late;
        private boolean nativeImage;
        private boolean sharedHostRoot;
        private String archiveLayout;
        private String defaultProfile;
        private boolean prepareRuntime = true;
        private Map<String, String> sampleFiles = Map.of(
                "sample.yml", "sample:\n  key: base\n  base: base\n",
                "sample.properties", "sample.property=value\n",
                "sample-a.yml", "sample:\n  key: a\n",
                "sample-b.yml", "sample:\n  key: b\n");
        private Path runtimeJar;
        private RootChange beforeBuild = root -> { };
        private RootChange change = root -> { };
        private Consumer<GenericApplicationContext> beforeRefresh = context -> { };

        Run(List<String> buildProfiles, List<String> runtimeProfiles) {
            this.buildProfiles = buildProfiles;
            this.runtimeProfiles = runtimeProfiles;
        }

        Run mode(String value) {
            mode = value;
            return this;
        }

        Run late(String value) {
            late = value;
            return this;
        }

        Run nativeImage(boolean value) {
            nativeImage = value;
            return this;
        }

        Run sharedHostRoot() {
            sharedHostRoot = true;
            return this;
        }

        Run repackaged(String layout) {
            archiveLayout = layout;
            return this;
        }

        Run defaultProfile(String value) {
            defaultProfile = value;
            return this;
        }

        Run onlySampleFile(String file, String content) {
            sampleFiles = Map.of(file, content);
            return this;
        }

        Run skipRuntimePreparation() {
            prepareRuntime = false;
            return this;
        }

        Run beforeBuild(RootChange value) {
            beforeBuild = value;
            return this;
        }

        Run change(RootChange value) {
            change = value;
            return this;
        }

        Run runtimeJar(Path jar) {
            runtimeJar = jar;
            return this;
        }

        Run beforeRefresh(Consumer<GenericApplicationContext> action) {
            beforeRefresh = action;
            return this;
        }

        void run(Check check) throws IOException {
            Path root = Fixtures.dir(temp, "module");
            boolean repackaged = archiveLayout != null;
            Path descriptors = repackaged ? Fixtures.dir(temp, "descriptors") : root;
            for (String id : List.of("sample", "plain", "plain-extra", "other")) {
                String packageName = Fixtures.BASE + ".configured." + id.replace('-', '_');
                Fixtures.module(descriptors, id, packageName, List.of());
                ModuleDeclarationsAotTest.declaration(root, packageName, id, Set.of());
            }
            for (var file : sampleFiles.entrySet()) {
                Fixtures.resource(root, MODULES + file.getKey(), file.getValue());
            }
            Fixtures.resource(root, MODULES + "other.yaml", "other:\n  key: other\n");
            Fixtures.resource(root, MODULES + "plain-extra.yml", "plain-extra:\n  key: extra\n");
            beforeBuild.apply(root);
            String mainName = repackaged ? ModuleConfigurationTest.writeBootConfiguration(root, false) : null;
            if (repackaged) {
                Fixtures.resource(descriptors, MODULES + "sample.yaml", "sample: {yaml: outer}");
                Fixtures.resource(descriptors, MODULES + "sample-outer.yaml", "sample: {yaml: foreign}");
            }
            URL[] classpath = repackaged ? ModuleConfigurationTest.executableClasspath(temp, archiveLayout, root,
                    descriptors) : new URL[] {root.toUri().toURL()};
            Map<String, Object> properties = new HashMap<>(Map.of("spring.cloud.refresh.enabled", "false",
                    "spring.liquibase.enabled", "false", SAMPLE, mode, "topolith.modules.plain.mode", "internal",
                    "topolith.modules.other.mode", "none", "topolith.modules.plain-extra.mode", "none"));
            if (defaultProfile != null) {
                properties.put("spring.profiles.default", defaultProfile);
            }
            try (var loader = new URLClassLoader(classpath, Fixtures.class.getClassLoader());
                    var build = new AnnotationConfigApplicationContext()) {
                Class<?> main = repackaged ? ClassUtils.resolveClassName(mainName, loader)
                        : (sharedHostRoot ? ModuleConfigurationTest.hostMainClass(root) : null);
                build.setClassLoader(loader);
                build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", properties));
                build.getEnvironment().setActiveProfiles(buildProfiles.toArray(String[]::new));
                new TopologyEnvironmentPostProcessor().postProcessEnvironment(build.getEnvironment(),
                        application(loader, main));
                build.register(TopologyAotTest.Host.class);
                var generation = new TestGenerationContext(ModuleConfigurationAotTest.class);
                String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                        .canonicalName();
                generation.writeGeneratedContent();
                change.apply(root);
                Path manifestClasspath = Fixtures.dir(temp, "manifest");
                copyGeneratedResource(generation, NativeModuleConfiguration.MANIFEST, manifestClasspath);
                var runtimeClasspath = new ArrayList<>(Arrays.asList(classpath));
                runtimeClasspath.add(manifestClasspath.toUri().toURL());
                if (runtimeJar != null) {
                    runtimeClasspath.add(runtimeJar.toUri().toURL());
                }
                try (var runtimeLoader = new URLClassLoader(runtimeClasspath.toArray(URL[]::new), loader.getParent())) {
                    ClassLoader guarded = new NoScanLoader(runtimeLoader);
                    TestCompiler.forSystem().with(generation).compile(compiled -> new ApplicationContextRunner(
                            GenericApplicationContext::new).withClassLoader(guarded).withInitializer(runtime -> {
                                ConfigurableEnvironment environment = runtime.getEnvironment();
                                environment.getPropertySources().addFirst(new MapPropertySource("runtime",
                                        new HashMap<>(properties)));
                                environment.setActiveProfiles(runtimeProfiles.toArray(String[]::new));
                                if (prepareRuntime) {
                                    if (nativeImage) {
                                        ModuleConfiguration.load(environment, guarded, Set.of(), null, true);
                                    } else {
                                        Fixtures.asGeneratedHost(() -> new TopologyEnvironmentPostProcessor()
                                                .postProcessEnvironment(environment, application(guarded, main)));
                                    }
                                }
                                if (late != null) {
                                    environment.getPropertySources().addFirst(new MapPropertySource("late",
                                            Map.of(SAMPLE, late)));
                                }
                                ApplicationContextInitializer<GenericApplicationContext> generated =
                                        compiled.getInstance(ApplicationContextInitializer.class, initializer);
                                var generatedContext = (GenericApplicationContext) runtime;
                                generated.initialize(generatedContext);
                                beforeRefresh.accept(generatedContext);
                            }).run(context -> check.accept(generation.getRuntimeHints(), context)));
                }
            }
        }
    }

    /** Generated hosts look recorded descriptors up by name; enumerating their directories fails the test. */
    private static final class NoScanLoader extends ClassLoader {
        NoScanLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            if (name.equals(DescriptorDiscovery.MODULES) || name.equals(DescriptorDiscovery.APIS)) {
                throw new AssertionError("AOT runtime scanned descriptor resources: " + name);
            }
            return super.getResources(name);
        }
    }
}
