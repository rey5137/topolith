package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopologyEnvironmentPostProcessorTest {
    private static final String MODE = "topolith.modules.sample.mode";
    private static final String CONFIG = "classpath:/topology-runtime-test.properties";

    @TempDir
    Path temp;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_topo_12_real_boot_places_generated_below_config_and_above_defaults(boolean defaults) throws Exception {
        Path root = fixture("topolith.topology.deployable=host\n");
        Fixtures.resource(root, TopologyEnvironmentPostProcessor.RESOURCE,
                MODE + "=none\ntopolith.topology.deployable=host\ntopolith.topology.sha256=abc123\n");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            SpringApplication application = application(loader);
            if (defaults) {
                application.setDefaultProperties(Map.of(MODE, "none"));
            }
            application.addInitializers(context -> assertPlacement(context.getEnvironment(), defaults));
            try (ConfigurableApplicationContext context = application.run("--spring.config.location=" + CONFIG)) {
                var sources = context.getEnvironment().getPropertySources();
                List<String> names = sources.stream().map(PropertySource::getName)
                        .filter(name -> !name.equals("applicationInfo")).toList();
                assertTrue(names.stream().anyMatch(name -> name.contains("topology-runtime-test.properties")));
                assertEquals("none", sources.get(TopologyEnvironmentPostProcessor.SOURCE_NAME).getProperty(MODE));
                assertEquals("host", context.getEnvironment().getProperty("topolith.topology.deployable"));
                assertEquals("abc123", context.getEnvironment().getProperty("topolith.topology.sha256"));
                assertEquals(Mode.NONE, context.getBean(Topology.class).mode("sample"));
                PropertySource<?> original = sources.get(TopologyEnvironmentPostProcessor.SOURCE_NAME);
                sources.addFirst(original);
                new TopologyEnvironmentPostProcessor().postProcessEnvironment(context.getEnvironment(), application);
                assertSame(original, sources.get(TopologyEnvironmentPostProcessor.SOURCE_NAME));
                assertPlacement(context.getEnvironment(), defaults);
                assertEquals(names.stream().filter(name -> !name.equals(TopologyEnvironmentPostProcessor.SOURCE_NAME))
                                .toList(), sources.stream().map(PropertySource::getName)
                                .filter(name -> !name.equals("applicationInfo")
                                        && !name.equals(TopologyEnvironmentPostProcessor.SOURCE_NAME)).toList());
                new TopologyEnvironmentPostProcessor().postProcessEnvironment(context.getEnvironment(), application);
                assertSame(original, sources.get(TopologyEnvironmentPostProcessor.SOURCE_NAME));
                assertPlacement(context.getEnvironment(), defaults);
            }
        }
    }

    @Test
    void ac_topo_16_real_boot_without_resource_retains_packaged_settings() throws Exception {
        Path root = fixture(MODE + "=none\n");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                ConfigurableApplicationContext context = application(loader)
                        .run("--spring.config.location=" + CONFIG)) {
            assertNull(context.getEnvironment().getPropertySources().get(TopologyEnvironmentPostProcessor.SOURCE_NAME));
            assertEquals(Mode.NONE, context.getBean(Topology.class).mode("sample"));
        }
    }

    @Test
    void ac_topo_12_empty_resource_leaves_existing_settings_unchanged() throws Exception {
        Path root = fixture(MODE + "=none\n");
        Fixtures.resource(root, TopologyEnvironmentPostProcessor.RESOURCE, "");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                ConfigurableApplicationContext context = application(loader)
                        .run("--spring.config.location=" + CONFIG)) {
            assertNull(context.getEnvironment().getPropertySources().get(TopologyEnvironmentPostProcessor.SOURCE_NAME));
            assertEquals(Mode.NONE, context.getBean(Topology.class).mode("sample"));
        }
    }

    @Test
    void ac_topo_12_unreadable_resource_fails_without_adding_a_partial_source() throws Exception {
        URL missing = temp.resolve("missing-topology.properties").toUri().toURL();
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(TopologyEnvironmentPostProcessor.RESOURCE)
                        ? Collections.enumeration(List.of(missing)) : super.getResources(name);
            }
        };
        StandardEnvironment environment = new StandardEnvironment();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new TopologyEnvironmentPostProcessor().postProcessEnvironment(environment, application(loader)));
        assertTrue(failure.getMessage().contains(TopologyEnvironmentPostProcessor.RESOURCE));
        assertInstanceOf(IOException.class, failure.getCause());
        assertNull(environment.getPropertySources().get(TopologyEnvironmentPostProcessor.SOURCE_NAME));
    }

    @Test
    void ac_topo_16_rejects_an_outer_archive_resource_with_a_backup_suffix() throws Exception {
        Path classes = Fixtures.dir(temp, "classes");
        Path outer = Fixtures.dir(temp, "outer");
        String main = ModuleConfigurationTest.writeBootConfiguration(classes, false);
        String resource = TopologyEnvironmentPostProcessor.RESOURCE;
        String backupName = resource + ".bak";
        Fixtures.resource(outer, backupName, "topolith.topology.deployable=host\n");
        URL[] classpath = ModuleConfigurationTest.executableClasspath(temp, "BOOT-INF", classes, outer);
        URL backup = URI.create("jar:" + classpath[0] + "!/" + backupName).toURL();
        try (var loader = new URLClassLoader(classpath, getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return resource.equals(name) ? Collections.enumeration(List.of(backup)) : super.getResources(name);
            }
        }) {
            var application = application(loader);
            application.setMainApplicationClass(loader.loadClass(main));
            new ApplicationContextRunner().withClassLoader(loader)
                    .withInitializer(context -> new TopologyEnvironmentPostProcessor()
                            .postProcessEnvironment(context.getEnvironment(), application))
                    .run(context -> {
                        var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
                        assertEquals(TopolithCode.TL0091, failure.code());
                        assertTrue(failure.getMessage().contains(backup.toExternalForm()), failure.getMessage());
                    });
        }
    }

    @Test
    void ac_topo_16_without_resource_still_rejects_missing_known_mode_with_tl0001() throws Exception {
        Path root = fixture("");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                    .withInitializer(context -> {
                        new TopologyEnvironmentPostProcessor()
                                .postProcessEnvironment(context.getEnvironment(), application(loader));
                        assertNull(context.getEnvironment().getPropertySources()
                                .get(TopologyEnvironmentPostProcessor.SOURCE_NAME));
                    })
                    .run(context -> {
                        Throwable failure = context.getStartupFailure();
                        assertNotNull(failure);
                        while (failure.getCause() != null) {
                            failure = failure.getCause();
                        }
                        assertEquals(TopolithCode.TL0001, assertInstanceOf(TopolithException.class, failure).code());
                    });
        }
    }

    private static void assertPlacement(ConfigurableEnvironment environment, boolean defaults) {
        var sources = environment.getPropertySources();
        List<String> names = sources.stream().map(PropertySource::getName)
                .filter(name -> !name.equals("applicationInfo")).toList();
        int generated = names.indexOf(TopologyEnvironmentPostProcessor.SOURCE_NAME);
        assertTrue(generated >= 0, names.toString());
        assertEquals(names.size() - (defaults ? 2 : 1), generated, names.toString());
        if (defaults) {
            assertEquals(DefaultPropertiesPropertySource.NAME, names.get(generated + 1));
        } else {
            assertFalse(sources.contains(DefaultPropertiesPropertySource.NAME));
        }
    }

    private Path fixture(String config) throws Exception {
        Path root = Fixtures.dir(temp, "host");
        Fixtures.module(root, "sample", Fixtures.BASE + ".empty", List.of());
        Fixtures.resource(root, "topology-runtime-test.properties", config);
        return root;
    }

    private static SpringApplication application(ClassLoader loader) {
        SpringApplication application = new SpringApplication(new DefaultResourceLoader(loader), Host.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        application.setRegisterShutdownHook(false);
        return application;
    }

    @Configuration(proxyBeanMethods = false)
    @Import(TopolithAutoConfiguration.class)
    static class Host {
    }
}
