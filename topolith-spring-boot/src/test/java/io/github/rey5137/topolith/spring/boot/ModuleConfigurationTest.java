package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipOutputStream;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.asm.ClassWriter;
import org.springframework.asm.Opcodes;
import org.springframework.asm.Type;
import org.springframework.beans.factory.BeanDefinitionStoreException;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.loader.net.protocol.Handlers;
import org.springframework.boot.loader.net.protocol.jar.JarUrl;
import org.springframework.boot.origin.PropertySourceOrigin;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.DefaultResourceLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleConfigurationTest {
    private static final String MODE = "topolith.modules.sample.mode";
    private static final String MODULES = "config/modules/";

    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(strings = {"internal", " LOOPBACK "})
    void ac_conf_01_loads_all_formats_from_the_descriptor_root_without_generated_topology(String mode)
            throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample.yml", "sample: {shared: yml, format: yml}");
        Fixtures.resource(root, MODULES + "sample.yaml", "sample: {shared: yaml, format: yaml, only-yaml: present}");
        Fixtures.resource(root, MODULES + "sample.properties", "sample.shared=properties");
        Fixtures.resource(root, MODULES + "sample-a.yml", "sample: {profile-shared: yml, profile-format: yml}");
        Fixtures.resource(root, MODULES + "sample-a.yaml", "sample: {profile-format: yaml, profile-only: present}");
        Fixtures.resource(root, MODULES + "sample-a.properties", "sample.profile-shared=properties");
        Path other = Fixtures.dir(root, "other");
        Fixtures.resource(other, MODULES + "sample.yml", "sample: {foreign: wrong}");
        Fixtures.resource(other, MODULES + "sample-b.properties", "sample.foreign=wrong");
        try (var loader = new Fixtures.RecordingLoader(other, root)) {
            var environment = prepared(loader, Map.of(MODE, mode), "a", "b");
            assertEquals("properties", environment.getProperty("sample.shared"));
            assertEquals("yml", environment.getProperty("sample.format"));
            assertEquals("present", environment.getProperty("sample.only-yaml"));
            assertEquals("properties", environment.getProperty("sample.profile-shared"));
            assertEquals("yml", environment.getProperty("sample.profile-format"));
            assertEquals("present", environment.getProperty("sample.profile-only"));
            assertNull(environment.getProperty("sample.foreign"));
            assertFalse(environment.getPropertySources().contains(TopologyEnvironmentPostProcessor.SOURCE_NAME));
            assertEquals(List.of(source("sample-a.properties"), source("sample-a.yml"), source("sample-a.yaml"),
                    source("sample.properties"), source("sample.yml"), source("sample.yaml")),
                    moduleSources(environment));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"BOOT-INF", "WEB-INF"})
    void ac_conf_01_ac_topo_16_loads_from_executable_classes_with_an_outer_root_descriptor(String layout)
            throws Exception {
        Path classes = Fixtures.dir(root, "classes");
        Path descriptors = Fixtures.dir(root, "descriptors");
        module(descriptors, "sample");
        String mainName = writeBootConfiguration(classes, false);
        Fixtures.resource(classes, MODULES + "sample.yml", "sample: {key: classes}");
        Fixtures.resource(descriptors, MODULES + "sample.yml", "sample: {key: outer, foreign: wrong}");
        URL[] urls = executableClasspath(root, layout, classes, descriptors);
        try (var loader = new URLClassLoader(urls, getClass().getClassLoader())) {
            var application = application(loader);
            application.setMainApplicationClass(loader.loadClass(mainName));
            var environment = new StandardEnvironment();
            environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of(MODE, "internal")));
            new TopologyEnvironmentPostProcessor().postProcessEnvironment(environment, application);
            assertEquals(List.of(source("sample.yml")), moduleSources(environment));
            assertEquals("classes", environment.getProperty("sample.key"));
            assertNull(environment.getProperty("sample.foreign"));
            assertFalse(environment.getPropertySources().contains(TopologyEnvironmentPostProcessor.SOURCE_NAME));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_conf_01_rejects_foreign_only_configuration_in_an_executable_jar(boolean nested) throws Exception {
        String path = MODULES + "sample.yml";
        String classesPath = "BOOT-INF/classes/";
        String dependencyPath = "BOOT-INF/lib/dependency.jar";
        Path classes = Fixtures.dir(root, "classes");
        Path descriptors = Fixtures.dir(root, "descriptors");
        module(descriptors, "sample");
        String mainName = writeBootConfiguration(classes, false);
        Path archive = root.resolve("app.jar");
        byte[] config = bytes("sample: {key: misplaced}");
        try (var out = new JarOutputStream(Files.newOutputStream(archive))) {
            archiveEntries(out, classesPath, classes);
            archiveEntries(out, "", descriptors);
            if (nested) {
                DescriptorDiscoveryTest.stored(out, dependencyPath,
                        DescriptorDiscoveryTest.jar(false, Map.of(path, config)));
            } else {
                out.putNextEntry(new JarEntry(path));
                out.write(config);
                out.closeEntry();
            }
        }
        Handlers.register();
        URL classesUrl = JarUrl.create(archive.toFile(), classesPath);
        URL archiveUrl = archive.toUri().toURL();
        URL[] urls = nested ? new URL[] {archiveUrl, classesUrl, JarUrl.create(archive.toFile(), dependencyPath)}
                : new URL[] {archiveUrl, classesUrl};
        try (var loader = new URLClassLoader(urls, getClass().getClassLoader())) {
            var application = application(loader);
            application.setMainApplicationClass(loader.loadClass(mainName));
            URL misplaced = loader.getResource(path);
            assertNotNull(misplaced);
            configurationStartup(loader, application, MODE + "=internal").run(context -> {
                var failure = topolith(context.getStartupFailure());
                assertEquals(List.of(TopolithCode.TL0096), failure.diagnostics().stream().map(d -> d.code()).toList());
                assertTrue(failure.getMessage().contains("Module 'sample' has module configuration outside its root "
                        + classesUrl + ": [" + misplaced + "]"), failure.getMessage());
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "none", "external"})
    void ac_conf_01_ac_conf_02_split_roots_fail_in_every_mode_before_loading_configuration(String mode)
            throws IOException {
        Path classes = Fixtures.dir(root, "classes");
        Path resources = Fixtures.dir(root, "resources");
        module(classes, "sample");
        Fixtures.resource(resources, MODULES + "sample.yml", "sample: {key: misplaced}");
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of(MODE, mode)));
        try (var loader = new Fixtures.RecordingLoader(classes, resources)) {
            new ApplicationContextRunner().withClassLoader(loader).withInitializer(context -> {
                context.setEnvironment(environment);
                new TopologyEnvironmentPostProcessor().postProcessEnvironment(environment, application(loader));
            }).run(context -> assertMisplaced(context.getStartupFailure(), "sample.yml"));
        }
        assertEquals(List.of(), moduleSources(environment));
        assertNull(environment.getProperty("sample.key"));
    }

    @ParameterizedTest
    @CsvSource({"sample,sample-extra", "sample-extra,sample"})
    void ac_conf_01_configuration_owned_by_one_module_is_not_misplaced_for_the_other(String owner, String other)
            throws IOException {
        Path ownRoot = Fixtures.dir(root, "owner");
        Path otherRoot = Fixtures.dir(root, "other");
        module(ownRoot, owner);
        module(otherRoot, other);
        Fixtures.resource(ownRoot, MODULES + "sample-extra.yml", owner + ": {key: owned}");
        try (var loader = new Fixtures.RecordingLoader(ownRoot, otherRoot)) {
            var environment = prepared(loader, Map.of("topolith.modules." + owner + ".mode", "internal",
                    "topolith.modules." + other + ".mode", "none"), "extra");
            assertEquals(List.of(source(owner, "sample-extra.yml")), moduleSources(environment));
            assertEquals("owned", environment.getProperty(owner + ".key"));
            assertNull(environment.getProperty(other + ".key"));
        }
    }

    @ParameterizedTest
    @CsvSource({"<absent>,default", "x,x"})
    void ac_conf_01_loads_the_default_profile_variant_with_no_active_profile(String configured, String expected)
            throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample-default.yml", "sample: {key: default}");
        Fixtures.resource(root, MODULES + "sample-x.yml", "sample: {key: x}");
        var properties = configured.equals("<absent>") ? Map.<String, Object>of(MODE, "internal")
                : Map.<String, Object>of(MODE, "internal", "spring.profiles.default", configured);
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var environment = prepared(loader, properties);
            assertEquals(0, environment.getActiveProfiles().length);
            assertEquals(expected, environment.getProperty("sample.key"));
            assertEquals(List.of(source("sample-" + expected + ".yml")), moduleSources(environment));
        }
    }

    @Test
    void ac_conf_01_loads_only_from_its_own_nested_jar_in_a_boot_fat_jar() throws Exception {
        Path app = root.resolve("app.jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(app))) {
            // Neither nested JAR has directory entries for config/modules.
            DescriptorDiscoveryTest.stored(out, "BOOT-INF/lib/sample.jar", DescriptorDiscoveryTest.jar(true, Map.of(
                    DescriptorDiscovery.MODULES + "sample.properties", DescriptorDiscoveryTest.module("sample",
                            Fixtures.BASE + ".sample", Fixtures.BASE + ".sample.api"),
                    MODULES + "sample.yml", bytes("sample: {key: own}"),
                    MODULES + "sample-a.properties", bytes("sample.profile=own"))));
            DescriptorDiscoveryTest.stored(out, "BOOT-INF/lib/other.jar", DescriptorDiscoveryTest.jar(false, Map.of(
                    MODULES + "sample.yml", bytes("sample: {key: foreign, foreign: wrong}"),
                    MODULES + "sample-a.properties", bytes("sample.profile=foreign"))));
        }
        Handlers.register();
        URL[] urls = {JarUrl.create(app.toFile(), "BOOT-INF/lib/other.jar"),
                JarUrl.create(app.toFile(), "BOOT-INF/lib/sample.jar")};
        try (var loader = new URLClassLoader(urls, null)) {
            var environment = prepared(loader, Map.of(MODE, "internal"), "a");
            assertEquals(List.of(source("sample-a.properties"), source("sample.yml")), moduleSources(environment));
            assertEquals("own", environment.getProperty("sample.key"));
            assertEquals("own", environment.getProperty("sample.profile"));
            assertNull(environment.getProperty("sample.foreign"));
            var origin = assertInstanceOf(PropertySourceOrigin.class, PropertySourceOrigin.get(
                    environment.getPropertySources().get(source("sample.yml")), "sample.key"));
            String url = assertInstanceOf(TextResourceOrigin.class, origin.getOrigin()).getResource().getURL()
                    .toExternalForm();
            assertTrue(url.startsWith("jar:nested:") && url.contains("sample.jar"), url);
        }
    }

    @Test
    void ac_conf_01_d_267_a_longer_module_id_owns_its_files_in_a_shared_root() throws IOException {
        module(root, "sample");
        module(root, "sample-b");
        Fixtures.resource(root, MODULES + "sample-b.properties", "sample-b.key=other");
        Fixtures.resource(root, MODULES + "sample-b-dev.yml", "sample-b: {key: other-dev}");
        Map<String, Object> modes = Map.of(MODE, "internal", "topolith.modules.sample-b.mode", "none");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            // Neither file is a 'b' or 'b-dev' variant of sample, so the none module stays without values (INV-2).
            var environment = prepared(loader, modes, "b", "b-dev");
            assertEquals(List.of(), moduleSources(environment));
            assertNull(environment.getProperty("sample-b.key"));
            // sample ships no file of its own, so a late mode stays effective (AC-TOPO-15), not TL0095.
            lateMode(loader, modes, "none").run(context -> {
                assertNull(context.getStartupFailure());
                assertEquals(Mode.NONE, context.getBean(Topology.class).mode("sample"));
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "external"})
    void ac_conf_02_inactive_modules_contribute_no_sources_or_values(String mode) throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample.yml", "sample: {base: wrong}");
        Fixtures.resource(root, MODULES + "sample-a.properties", "sample.profile=wrong\nforeign.key=wrong");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var environment = prepared(loader, Map.of(MODE, mode), "a");
            assertEquals(List.of(), moduleSources(environment));
            assertNull(environment.getProperty("sample.base"));
            assertNull(environment.getProperty("sample.profile"));
            assertNull(environment.getProperty("foreign.key"));
        }
    }

    @Test
    void ac_conf_03_boot_config_environment_system_and_generated_sources_precede_module_defaults()
            throws IOException {
        module(root, "sample");
        Fixtures.resource(root, TopologyEnvironmentPostProcessor.RESOURCE, MODE + "=internal");
        Fixtures.resource(root, "module-config-host.yml", """
                spring.profiles.active: a
                sample.host: application
                """);
        Fixtures.resource(root, "module-config-host-a.yml", "sample.profile: application-a");
        Fixtures.resource(root, MODULES + "sample.yml", """
                sample: {host: module, profile: module, env: module, sys: module, fallback: module}
                """);
        try (var loader = new Fixtures.RecordingLoader(root)) {
            SpringApplication application = application(loader);
            var environment = new StandardEnvironment();
            environment.getPropertySources().replace("systemEnvironment",
                    new SystemEnvironmentPropertySource("systemEnvironment", Map.of("SAMPLE_ENV", "environment")));
            environment.getPropertySources().replace("systemProperties",
                    new MapPropertySource("systemProperties", Map.of("sample.sys", "system")));
            application.setEnvironment(environment);
            application.setDefaultProperties(Map.of("sample.fallback", "default"));
            try (var context = application.run("--spring.config.location=classpath:/module-config-host.yml")) {
                var prepared = context.getEnvironment();
                assertEquals("application", prepared.getProperty("sample.host"));
                assertEquals("application-a", prepared.getProperty("sample.profile"));
                assertEquals("environment", prepared.getProperty("sample.env"));
                assertEquals("system", prepared.getProperty("sample.sys"));
                assertEquals("module", prepared.getProperty("sample.fallback"));
                assertEquals("internal", prepared.getProperty(MODE));
                List<String> names = prepared.getPropertySources().stream().map(PropertySource::getName)
                        .filter(name -> !name.equals("applicationInfo")).toList();
                int module = names.indexOf(source("sample.yml"));
                int generated = names.indexOf(TopologyEnvironmentPostProcessor.SOURCE_NAME);
                assertTrue(generated >= 0 && generated < module, names.toString());
                assertTrue(names.indexOf("systemProperties") < module, names.toString());
                assertTrue(names.indexOf("systemEnvironment") < module, names.toString());
                assertTrue(names.subList(0, module).stream().anyMatch(name -> name.contains("module-config-host.yml")));
                assertTrue(names.subList(0, module).stream()
                        .anyMatch(name -> name.contains("module-config-host-a.yml")));
                assertEquals(DefaultPropertiesPropertySource.NAME, names.get(module + 1));
            }
        }
    }

    @Test
    void ac_conf_04_host_order_places_requirements_first_then_takes_the_smallest_ready_id() throws IOException {
        module(root, "alpha", "zeta");
        module(root, "beta");
        module(root, "zeta");
        for (String id : List.of("alpha", "beta", "zeta")) {
            Fixtures.resource(root, MODULES + id + ".properties", id + ".key=value");
        }
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var environment = prepared(loader, Map.of("topolith.modules.alpha.mode", "internal",
                    "topolith.modules.beta.mode", "internal", "topolith.modules.zeta.mode", "loopback"));
            assertEquals(List.of(source("beta", "beta.properties"), source("zeta", "zeta.properties"),
                    source("alpha", "alpha.properties")), moduleSources(environment));
        }
    }

    @Test
    void ac_conf_04_modules_without_files_still_determine_host_order() throws IOException {
        module(root, "alpha", "beta");
        module(root, "beta", "zeta");
        module(root, "zeta");
        Fixtures.resource(root, MODULES + "alpha.properties", "alpha.key=value");
        Fixtures.resource(root, MODULES + "zeta.properties", "zeta.key=value");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var environment = prepared(loader, Map.of("topolith.modules.alpha.mode", "internal",
                    "topolith.modules.beta.mode", "internal", "topolith.modules.zeta.mode", "internal"));
            assertEquals(List.of(source("zeta", "zeta.properties"), source("alpha", "alpha.properties")),
                    moduleSources(environment));
        }
    }

    @Test
    void ac_conf_05_later_profiles_override_earlier_profiles_and_can_load_without_a_base() throws IOException {
        module(root, "sample");
        module(root, "extra");
        Fixtures.resource(root, MODULES + "sample.yml", "sample: {shared: base, base-only: base}");
        Fixtures.resource(root, MODULES + "sample-a.yml", "sample: {shared: a, first-only: a}");
        Fixtures.resource(root, MODULES + "sample-b.properties", "sample.shared=b");
        Fixtures.resource(root, MODULES + "extra-b.yml", "extra: {key: b}");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var environment = prepared(loader, Map.of(MODE, "internal", "topolith.modules.extra.mode", "internal"),
                    "a", "b");
            assertEquals("b", environment.getProperty("sample.shared"));
            assertEquals("base", environment.getProperty("sample.base-only"));
            assertEquals("a", environment.getProperty("sample.first-only"));
            assertEquals("b", environment.getProperty("extra.key"));
        }
    }

    @Test
    void ac_conf_06_source_names_and_origins_identify_every_yaml_document_and_properties_file() throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample.properties", "# comment\nsample.property=value\n");
        Fixtures.resource(root, MODULES + "sample.yml", """
                sample:
                  shared: first
                ---
                sample:
                  shared: second
                """);
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var environment = prepared(loader, Map.of("topolith.standalone", "sample"));
            String yaml = source("sample.yml");
            String second = yaml + " (document 2)";
            String properties = source("sample.properties");
            assertEquals(List.of(properties, second, yaml), moduleSources(environment));
            assertEquals("second", environment.getProperty("sample.shared"));
            assertOrigin(environment, yaml, "sample.shared", "sample.yml", 1);
            assertOrigin(environment, second, "sample.shared", "sample.yml", 4);
            assertOrigin(environment, properties, "sample.property", "sample.properties", 1);
        }
    }

    @Test
    void ac_conf_09_rejects_a_yaml_key_outside_the_module_prefix() throws IOException {
        String path = MODULES + "sample.yml";
        module(root, "sample");
        Fixtures.resource(root, path, "sample-other: {value: wrong}");
        assertInvalidKey("sample", "internal", path, "sample-other.value");
    }

    @Test
    void ac_conf_09_rejects_a_properties_key_outside_the_module_prefix_in_loopback() throws IOException {
        String path = MODULES + "sample.properties";
        module(root, "sample");
        Fixtures.resource(root, path, "sample.value=right\nforeign.value=wrong");
        assertInvalidKey("sample", "loopback", path, "foreign.value");
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring", "server", "management", "logging", "debug", "trace", "topolith"})
    void ac_conf_09_rejects_reserved_prefix_even_when_it_matches_the_module_id(String id) throws IOException {
        String path = MODULES + id + ".yml";
        module(root, id);
        Fixtures.resource(root, path, id + ": {port: 8080}");
        assertInvalidKey(id, "internal", path, id + ".port");
    }

    @Test
    void ac_conf_09_rejects_on_profile_in_a_yaml_document_for_an_inactive_profile() throws IOException {
        String path = MODULES + "sample.yml";
        module(root, "sample");
        Fixtures.resource(root, path, """
                sample: {value: first}
                ---
                spring.config.activate.on-profile: inactive
                sample: {value: second}
                """);
        assertInvalidKey("sample", "internal", path, "spring.config.activate.on-profile");
    }

    private void assertInvalidKey(String id, String mode, String path, String key) throws IOException {
        try (var loader = new Fixtures.RecordingLoader(root)) {
            configurationStartup(loader, "topolith.modules." + id + ".mode=" + mode).run(context -> {
                var error = assertInstanceOf(TopolithException.class, context.getStartupFailure());
                assertEquals(TopolithCode.TL0093, error.code());
                assertTrue(error.getMessage().contains("'" + path + "'"), error.getMessage());
                assertTrue(error.getMessage().contains("'" + key + "'"), error.getMessage());
                assertTrue(error.getMessage().contains("runner's or host's configuration"), error.getMessage());
            });
        }
    }

    private static ApplicationContextRunner configurationStartup(ClassLoader loader, String... properties) {
        return configurationStartup(loader, application(loader), properties);
    }

    private static ApplicationContextRunner configurationStartup(ClassLoader loader, SpringApplication application,
            String... properties) {
        return new ApplicationContextRunner().withClassLoader(loader).withPropertyValues(properties)
                .withInitializer(context -> new TopologyEnvironmentPostProcessor()
                        .postProcessEnvironment(context.getEnvironment(), application));
    }

    @ParameterizedTest
    @ValueSource(strings = {"application.yml", "application-dev.properties", "config/application.yml",
            "config/application-dev.yml", "config/application-custom"})
    void ac_conf_10_rejects_boot_application_config_in_every_mode(String path) throws IOException {
        module(root, "sample");
        Fixtures.resource(root, path, "sample.value=wrong");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            for (String mode : List.of("internal", "loopback", "external", "none")) {
                assertBootConfigRejected(loader, mode, path);
            }
        }
    }

    @Test
    void ac_conf_10_rejects_boot_application_config_in_a_nested_jar_without_config_directory_entries()
            throws IOException {
        String path = "config/application-dev.yml";
        Path app = root.resolve("app.jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(app))) {
            DescriptorDiscoveryTest.stored(out, "BOOT-INF/lib/sample.jar", DescriptorDiscoveryTest.jar(true, Map.of(
                    DescriptorDiscovery.MODULES + "sample.properties", DescriptorDiscoveryTest.module("sample",
                            Fixtures.BASE + ".sample", Fixtures.BASE + ".sample.api"),
                    path, bytes("sample: {value: wrong}"))));
        }
        Handlers.register();
        URL[] urls = {JarUrl.create(app.toFile(), "BOOT-INF/lib/sample.jar")};
        try (var loader = new URLClassLoader(urls)) {
            assertBootConfigRejected(loader, "none", "sample.jar!/" + path);
        }
    }

    @Test
    void ac_conf_10_allows_boot_config_in_the_main_class_root_only() throws IOException {
        Path host = Fixtures.dir(root, "host");
        Path dependency = Fixtures.dir(root, "dependency");
        module(host, "host-module");
        module(dependency, "sample");
        String path = "application.yml";
        Fixtures.resource(host, path, "host-module: {value: host}");
        try (var loader = new Fixtures.RecordingLoader(host, dependency)) {
            var application = application(loader);
            application.setMainApplicationClass(hostMainClass(host));
            var startup = configurationStartup(loader, application, MODE + "=none",
                    "topolith.modules.host-module.mode=none");
            startup.run(context -> assertNull(context.getStartupFailure(), () -> "" + context.getStartupFailure()));

            Fixtures.resource(dependency, path, "sample: {value: dependency}");
            startup.run(context -> {
                var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
                assertEquals(TopolithCode.TL0094, failure.code());
                assertTrue(failure.getMessage().contains("/dependency/" + path), failure.getMessage());
                assertTrue(failure.getMessage().contains("'" + MODULES + "sample.yml'"), failure.getMessage());
            });
        }
    }

    @Test
    void ac_conf_10_allows_boot_application_config_outside_descriptor_roots() throws IOException {
        Path host = Fixtures.dir(root, "host");
        Path module = Fixtures.dir(root, "module");
        module(module, "sample");
        Fixtures.resource(host, "application.yml", "sample: {value: host}");
        Fixtures.resource(host, "config/application-dev.yml", "sample: {value: host-dev}");
        Fixtures.resource(module, "config/sample-service/application.yml", "sample: {value: runner}");
        Fixtures.resource(module, "bonfig/application.yml", "sample: {value: unrelated}");
        Fixtures.resource(module, "application-notes", "unrelated");
        try (var loader = new Fixtures.RecordingLoader(host, module)) {
            configurationStartup(loader, MODE + "=none").run(context -> assertNull(context.getStartupFailure()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"directory", "test", "inherited-test", "archive"})
    void ac_conf_10_boot_host_configuration_works_with_different_startup_layouts(String layout) throws Exception {
        Path classes = Fixtures.dir(root, "classes");
        module(classes, "sample");
        Fixtures.resource(classes, "application.yml", "sample: {value: host}");
        Fixtures.resource(classes, MODULES + "sample.yml", "sample: {module-value: loaded}");
        String sourceName = writeBootConfiguration(classes, layout.equals("inherited-test"));
        URL url = layout.equals("archive") ? archiveClasses(classes) : classes.toUri().toURL();
        try (var loader = new URLClassLoader(new URL[] {url}, getClass().getClassLoader())) {
            Class<?> source = loader.loadClass(sourceName);
            var application = application(loader, source);
            application.setMainApplicationClass(layout.endsWith("test") ? getClass() : source);
            application.setDefaultProperties(Map.of(EnableAutoConfiguration.ENABLED_OVERRIDE_PROPERTY, false));
            try (var context = application.run("--spring.config.location=classpath:/application.yml", "--" + MODE
                    + "=internal")) {
                assertEquals("host", context.getEnvironment().getProperty("sample.value"));
                assertEquals("loaded", context.getEnvironment().getProperty("sample.module-value"));
            }
        }
    }

    static String writeBootConfiguration(Path root, boolean inherited) throws IOException {
        String name = "fixture/configuration/BootHost";
        if (inherited) {
            String base = "fixture/base/BaseBootHost";
            writeBootClass(root, base, "java/lang/Object", SpringBootApplication.class);
            writeBootClass(root, name, base, null);
        } else {
            writeBootClass(root, name, "java/lang/Object", SpringBootConfiguration.class);
        }
        return name.replace('/', '.');
    }

    private static void writeBootClass(Path root, String name, String parent,
            Class<? extends Annotation> annotationType) throws IOException {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, parent, null);
        if (annotationType != null) {
            var annotation = writer.visitAnnotation(Type.getDescriptor(annotationType), true);
            annotation.visit("proxyBeanMethods", false);
            annotation.visitEnd();
        }
        var constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, parent, "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        writer.visitEnd();
        Path file = root.resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }

    private URL archiveClasses(Path classes) throws IOException {
        String prefix = "BOOT-INF/classes/";
        Path archive = root.resolve("host.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(archive))) {
            archiveEntries(out, prefix, classes);
        }
        Handlers.register();
        return JarUrl.create(archive.toFile(), prefix);
    }

    static URL[] executableClasspath(Path directory, String layout, Path classes, Path descriptors)
            throws IOException {
        boolean war = layout.equals("WEB-INF");
        String prefix = layout + "/classes/";
        Path archive = directory.resolve(war ? "app host.war" : "app host.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(archive))) {
            archiveEntries(out, prefix, classes);
            archiveEntries(out, "", descriptors);
        }
        Handlers.register();
        URL classesUrl = war ? URI.create("jar:" + archive.toUri() + "!/" + prefix).toURL()
                : JarUrl.create(archive.toFile(), prefix);
        return new URL[] {archive.toUri().toURL(), classesUrl};
    }

    private static void archiveEntries(JarOutputStream out, String prefix, Path root) throws IOException {
        try (var files = Files.walk(root)) {
            for (Path file : files.toList()) {
                String path = prefix + root.relativize(file).toString().replace('\\', '/');
                if (path.isEmpty()) {
                    continue;
                }
                boolean directory = Files.isDirectory(file);
                out.putNextEntry(new JarEntry(directory && !path.endsWith("/") ? path + "/" : path));
                if (!directory) {
                    Files.copy(file, out);
                }
                out.closeEntry();
            }
        }
    }

    private static void assertBootConfigRejected(ClassLoader loader, String mode, String resource) {
        configurationStartup(loader, MODE + "=" + mode).run(context -> {
            var error = assertInstanceOf(TopolithException.class, context.getStartupFailure(), mode);
            assertEquals(TopolithCode.TL0094, error.code(), mode);
            assertTrue(error.getMessage().contains(resource), error.getMessage());
            assertTrue(error.getMessage().contains("'" + MODULES + "sample.yml'"), error.getMessage());
        });
    }

    @ParameterizedTest
    @CsvSource({"internal,none", "none,internal", "<absent>,internal"})
    void ac_conf_11_late_mode_for_module_with_only_an_inactive_variant_fails_with_tl0095(String early, String late)
            throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample-inactive.properties", "sample.key=value");
        Path jar = root.resolve("sample.jar");
        // Lookup must work even when the archive has no module config directory entry.
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(DescriptorDiscovery.MODULES));
            out.closeEntry();
            for (String file : List.of(DescriptorDiscovery.MODULES + "sample.properties",
                    MODULES + "sample-inactive.properties")) {
                out.putNextEntry(new JarEntry(file));
                Files.copy(root.resolve(file), out);
                out.closeEntry();
            }
        }
        try (var loader = new Fixtures.RecordingLoader(jar)) {
            lateMode(loader, early.equals("<absent>") ? null : early, late).run(context -> {
                Throwable failure = context.getStartupFailure();
                while (failure != null && !(failure instanceof TopolithException)) {
                    failure = failure.getCause();
                }
                var error = assertInstanceOf(TopolithException.class, failure);
                assertEquals(List.of(TopolithCode.TL0095), error.diagnostics().stream().map(d -> d.code()).toList());
                assertTrue(error.getMessage().contains("'sample'"), error.getMessage());
                assertTrue(error.getMessage().contains("'" + early + "' at module configuration selection"),
                        error.getMessage());
                assertTrue(error.getMessage().contains("'" + late + "' at context refresh"), error.getMessage());
            });
        }
    }

    @ParameterizedTest
    @CsvSource({"internal,none", "none,internal", "<absent>,internal"})
    void ac_conf_11_ac_topo_15_late_mode_is_effective_when_the_descriptor_root_has_no_files(String early, String late)
            throws IOException {
        module(root, "sample");
        Path foreign = Fixtures.dir(root, "foreign");
        Fixtures.resource(foreign, MODULES + "unrelated-inactive.yml", "unrelated: {key: wrong}");
        try (var loader = new Fixtures.RecordingLoader(foreign, root)) {
            lateMode(loader, early.equals("<absent>") ? null : early, late).run(context -> {
                assertNull(context.getStartupFailure());
                assertEquals(Mode.parse(late).orElseThrow(), context.getBean(Topology.class).mode("sample"));
            });
        }
    }

    @Test
    void ac_conf_01_foreign_only_configuration_fails_before_a_late_mode_change() throws IOException {
        module(root, "sample");
        Path foreign = Fixtures.dir(root, "foreign");
        Fixtures.resource(foreign, MODULES + "sample.yml", "sample: {key: misplaced}");
        try (var loader = new Fixtures.RecordingLoader(foreign, root)) {
            lateMode(loader, "internal", "none").run(context -> assertMisplaced(context.getStartupFailure(),
                    "sample.yml"));
        }
    }

    @Test
    void ac_conf_11_inactive_yaml_variant_counts_as_shipping_configuration() throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample-inactive.yaml", "sample: {key: inactive}");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            lateMode(loader, "none", "internal").run(context -> {
                var failure = topolith(context.getStartupFailure());
                assertEquals(List.of(TopolithCode.TL0095), failure.diagnostics().stream().map(d -> d.code()).toList());
                assertTrue(failure.getMessage().contains("module 'sample' has mode 'none'"), failure.getMessage());
            });
        }
    }

    @Test
    void ac_conf_11_bare_runner_rejects_active_module_when_configuration_was_not_selected() throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample.yml", "sample: {key: value}");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader)
                    .withUserConfiguration(TopologyEnvironmentPostProcessorTest.Host.class)
                    .withPropertyValues(MODE + "=internal")
                    .run(context -> assertNotSelected(context.getStartupFailure()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "none"})
    void ac_conf_01_ac_conf_02_bare_runner_rejects_foreign_only_configuration(String mode) throws IOException {
        Path classes = Fixtures.dir(root, "classes");
        Path resources = Fixtures.dir(root, "resources");
        module(classes, "sample");
        Fixtures.resource(resources, MODULES + "sample.yml", "sample: {key: misplaced}");
        String expectedRoot = classes.toUri().toURL().toExternalForm();
        String misplacedFile = resources.toUri().toURL() + MODULES + "sample.yml";
        try (var loader = new Fixtures.RecordingLoader(classes, resources)) {
            new ApplicationContextRunner().withClassLoader(loader)
                    .withUserConfiguration(TopologyEnvironmentPostProcessorTest.Host.class)
                    .withPropertyValues(MODE + "=" + mode).run(context -> {
                        Throwable error = context.getStartupFailure();
                        assertMisplaced(error, "sample.yml");
                        String description = topolith(error).diagnostics().get(0).description();
                        assertTrue(description.contains("outside its root " + expectedRoot), description);
                        assertTrue(description.contains(misplacedFile), description);
                    });
        }
    }

    @Test
    void ac_conf_11_plain_context_rejects_active_module_when_configuration_was_not_selected() throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample.yml", "sample: {key: value}");
        try (var loader = new Fixtures.RecordingLoader(root); var context = new AnnotationConfigApplicationContext()) {
            context.setClassLoader(loader);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of(MODE, "internal")));
            context.register(TopologyEnvironmentPostProcessorTest.Host.class);
            assertNotSelected(assertThrows(BeanDefinitionStoreException.class, context::refresh));
        }
    }

    @Test
    void ac_conf_02_ac_conf_11_bare_runner_allows_none_without_selecting_its_configuration() throws IOException {
        module(root, "sample");
        Fixtures.resource(root, MODULES + "sample.yml", "sample: {key: value}");
        try (var loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader)
                    .withUserConfiguration(TopologyEnvironmentPostProcessorTest.Host.class)
                    .withPropertyValues(MODE + "=none").run(context -> {
                        assertNull(context.getStartupFailure());
                        assertNull(context.getEnvironment().getProperty("sample.key"));
                        assertFalse(context.getEnvironment().getPropertySources().contains(source("sample.yml")));
                    });
        }
    }

    private static void assertNotSelected(Throwable error) {
        var failure = topolith(error);
        assertEquals(List.of(TopolithCode.TL0095), failure.diagnostics().stream().map(d -> d.code()).toList());
        assertTrue(failure.getMessage().contains("module 'sample' has mode '<not selected>'"), failure.getMessage());
        assertTrue(failure.getMessage().contains("'internal' at context refresh"), failure.getMessage());
    }

    private static void assertMisplaced(Throwable error, String file) {
        var failure = topolith(error);
        assertEquals(List.of(TopolithCode.TL0096), failure.diagnostics().stream().map(d -> d.code()).toList());
        assertTrue(failure.getMessage().contains("'sample'"), failure.getMessage());
        assertTrue(failure.getMessage().contains(MODULES + file), failure.getMessage());
    }

    private static TopolithException topolith(Throwable failure) {
        while (failure != null && !(failure instanceof TopolithException)) {
            failure = failure.getCause();
        }
        return assertInstanceOf(TopolithException.class, failure);
    }

    private static ApplicationContextRunner lateMode(ClassLoader loader, String early, String late) {
        return lateMode(loader, early == null ? Map.of() : Map.of(MODE, early), late);
    }

    private static ApplicationContextRunner lateMode(ClassLoader loader, Map<String, Object> early, String late) {
        return new ApplicationContextRunner().withClassLoader(loader)
                .withUserConfiguration(TopologyEnvironmentPostProcessorTest.Host.class)
                .withInitializer(context -> {
                    var environment = context.getEnvironment();
                    if (!early.isEmpty()) {
                        environment.getPropertySources().addFirst(new MapPropertySource("early", early));
                    }
                    new TopologyEnvironmentPostProcessor().postProcessEnvironment(environment, application(loader));
                    environment.getPropertySources().addFirst(new MapPropertySource("late", Map.of(MODE, late)));
                });
    }

    private static void assertOrigin(ConfigurableEnvironment environment, String name, String key, String file,
            int line) throws IOException {
        var source = environment.getPropertySources().get(name);
        var origin = assertInstanceOf(PropertySourceOrigin.class, PropertySourceOrigin.get(source, key));
        var text = assertInstanceOf(TextResourceOrigin.class, origin.getOrigin());
        assertTrue(text.getResource().getURL().getPath().endsWith(MODULES + file));
        assertEquals(line, text.getLocation().getLine());
    }

    private static void module(Path root, String id, String... requires) throws IOException {
        Fixtures.module(root, id, Fixtures.BASE + "." + id.replace('-', '_'), List.of(), requires);
    }

    private static ConfigurableEnvironment prepared(ClassLoader loader, Map<String, Object> properties,
            String... profiles) {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
        environment.setActiveProfiles(profiles);
        new TopologyEnvironmentPostProcessor().postProcessEnvironment(environment, application(loader));
        return environment;
    }

    private static List<String> moduleSources(ConfigurableEnvironment environment) {
        return environment.getPropertySources().stream().map(PropertySource::getName)
                .filter(name -> name.startsWith("topolith module config ")).toList();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String source(String file) {
        return source("sample", file);
    }

    private static String source(String id, String file) {
        return "topolith module config '" + id + "' [" + MODULES + file + "]";
    }

    private static SpringApplication application(ClassLoader loader) {
        return application(loader, Host.class);
    }

    private static SpringApplication application(ClassLoader loader, Class<?> source) {
        var application = new SpringApplication(new DefaultResourceLoader(loader), source);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        application.setRegisterShutdownHook(false);
        return application;
    }

    static Class<?> hostMainClass(Path root) throws IOException {
        String name = Main.class.getName();
        String resource = name.replace('.', '/') + ".class";
        Path file = root.resolve(resource);
        Files.createDirectories(file.getParent());
        try (var bytes = Main.class.getResourceAsStream("/" + resource)) {
            Files.copy(bytes, file);
        }
        try (var loader = new Fixtures.RecordingLoader(ClassLoader.getPlatformClassLoader(), root)) {
            return loader.loadClass(name);
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    static class Main { }

    @Configuration(proxyBeanMethods = false)
    static class Host {
    }
}
