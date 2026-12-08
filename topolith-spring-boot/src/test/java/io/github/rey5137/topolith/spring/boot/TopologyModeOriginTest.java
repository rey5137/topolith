package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.context.support.TestPropertySourceUtils;

import static org.assertj.core.api.Assertions.assertThat;

class TopologyModeOriginTest {
    private static final String MODE = "topolith.modules.sample.mode";
    private static final String GENERATED = TopologyEnvironmentPostProcessor.RESOURCE;

    @TempDir
    Path temp;

    @ParameterizedTest
    @CsvSource({"true,generated", "true,properties", "false,properties", "true,yaml", "false,yaml",
            "true,default", "false,default", "true,command", "false,command", "true,system", "false,system",
            "true,environment", "false,environment", "true,test-inline", "false,test-inline",
            "true,test-file", "false,test-file", "true,properties-argument", "false,properties-argument",
            "true,filesystem", "false,filesystem", "true,import", "false,import"})
    void ac_val_19_effective_mode_origin_names_source_and_available_location(boolean generated, String source)
            throws IOException {
        Path root = fixture(generated);
        String location = "classpath:/application.properties";
        boolean outside = !Set.of("generated", "properties", "yaml", "default").contains(source);
        String value = outside ? "internal" : "none";
        String config = "";
        if (source.equals("properties")) {
            config = MODE + "=none\n";
        } else if (source.equals("yaml")) {
            location = "classpath:/application.yml";
            Fixtures.resource(root, "application.yml", MODE + ": none\n");
        } else if (source.equals("filesystem") || source.equals("import")) {
            Path file = temp.resolve("outside.properties");
            java.nio.file.Files.writeString(file, MODE + "=internal\n");
            if (source.equals("filesystem")) {
                location = file.toUri().toString();
            } else {
                config = "spring.config.import=" + file.toUri() + "\n";
            }
        }
        Fixtures.resource(root, "application.properties", config);
        Fixtures.resource(root, "test-mode.properties", MODE + "=internal\n");
        try (Fixtures.RecordingLoader loader = fixtureLoader(root)) {
            ApplicationContextRunner runner = runner(loader, location).withInitializer(context -> {
                var sources = context.getEnvironment().getPropertySources();
                switch (source) {
                    case "default" -> sources.addLast(new DefaultPropertiesPropertySource(Map.of(MODE, "none")));
                    case "command" -> sources.addFirst(new SimpleCommandLinePropertySource("--" + MODE + "=internal"));
                    case "environment" -> sources.replace("systemEnvironment", new SystemEnvironmentPropertySource(
                            "systemEnvironment", Map.of("TOPOLITH_MODULES_SAMPLE_MODE", "internal")));
                    case "test-inline" -> TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
                            context, MODE + "=internal");
                    case "test-file" -> TestPropertySourceUtils.addPropertiesFilesToEnvironment(
                            context, "classpath:/test-mode.properties");
                    default -> { }
                }
            });
            // ConfigData and the EPP run after the outside property sources have been installed.
            runner = runner.withInitializer(context -> {
                new ConfigDataApplicationContextInitializer().initialize(context);
                new TopologyEnvironmentPostProcessor().postProcessEnvironment(context.getEnvironment(),
                        new SpringApplication(new DefaultResourceLoader(loader), Host.class));
            });
            if (source.equals("system")) {
                runner = runner.withSystemProperties(MODE + "=internal");
            } else if (source.equals("properties-argument")) {
                runner = runner.withPropertyValues(MODE + "=internal");
            }
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                Map<?, ?> module = module(context.getBean(TopolithEndpoint.class));
                assertThat(module.get("mode")).isEqualTo(value);
                String origin = (String) module.get("origin");
                assertThat(origin).isNotBlank().doesNotContain("'configurationProperties'");
                switch (source) {
                    case "generated", "default" -> assertThat(origin)
                            .contains(generated ? GENERATED : "defaultProperties");
                    case "properties" -> assertThat(origin).contains("application.properties", "1:");
                    case "yaml" -> assertThat(origin).contains("application.yml", "1:");
                    case "command" -> assertThat(origin).contains("commandLineArgs", MODE);
                    case "system" -> assertThat(origin).contains("systemProperties", MODE);
                    case "environment" -> assertThat(origin).contains("systemEnvironment");
                    case "test-inline" -> assertThat(origin).contains("Inlined Test Properties", MODE);
                    case "test-file" -> assertThat(origin).contains("test-mode.properties");
                    case "properties-argument" -> assertThat(origin).isEqualTo(testOrigin("sample"));
                    case "filesystem", "import" -> assertThat(origin).contains("outside.properties", "1:");
                    default -> throw new AssertionError(source);
                }
                if (generated && Set.of("generated", "default").contains(source)) {
                    assertThat(origin).contains("1:");
                }
            });
        }
    }

    @Test
    void ac_val_19_origin_stays_with_running_mode_after_refresh_requests_a_mode_change() throws IOException {
        Path root = fixture(true);
        try (Fixtures.RecordingLoader loader = fixtureLoader(root)) {
            runner(loader, "optional:classpath:/application.properties").withInitializer(context ->
                    new TopologyEnvironmentPostProcessor().postProcessEnvironment(context.getEnvironment(),
                            new SpringApplication(new DefaultResourceLoader(loader), Host.class)))
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        TopolithEndpoint endpoint = context.getBean(TopolithEndpoint.class);
                        Object origin = module(endpoint).get("origin");
                        context.getEnvironment().getPropertySources().addFirst(
                                new MapPropertySource("later", Map.of(MODE, "internal")));
                        context.getBean(TopolithRefresh.class).apply(Set.of(MODE));
                        assertThat(module(endpoint).get("mode")).isEqualTo("none");
                        assertThat(module(endpoint).get("requestedMode")).isEqualTo("internal");
                        assertThat(module(endpoint).get("origin")).isEqualTo(origin);
                    });
        }
    }

    @Test
    void ac_val_19_first_endpoint_lookup_after_refresh_reports_the_running_origin() throws IOException {
        Path root = fixture(false);
        Fixtures.module(temp.resolve("module"), "sample", Fixtures.BASE + ".empty",
                List.of(Fixtures.BASE + ".empty.api"));
        Fixtures.resource(root, GENERATED, MODE + "=external\ntopolith.modules.sample.remote.url=http://sample:8080\n");
        try (Fixtures.RecordingLoader loader = fixtureLoader(root)) {
            runner(loader, "optional:classpath:/application.properties").withInitializer(context -> {
                new TopologyEnvironmentPostProcessor().postProcessEnvironment(context.getEnvironment(),
                        new SpringApplication(new DefaultResourceLoader(loader), Host.class));
                context.addBeanFactoryPostProcessor(factory ->
                        factory.getBeanDefinition("topolithEndpoint").setLazyInit(true));
            }).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBeanFactory().containsSingleton("topolithEndpoint")).isFalse();
                context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("later", Map.of(MODE, "none")));
                context.getBean(TopolithRefresh.class).apply(Set.of(MODE));
                Map<?, ?> module = module(context.getBean(TopolithEndpoint.class));
                assertThat(module.get("mode")).isEqualTo("external");
                assertThat(module.get("requestedMode")).isEqualTo("none");
                assertThat(module.get("origin")).asString()
                        .contains("topolithGeneratedTopology", "topology.properties");
            });
        }
    }

    @Test
    void ac_val_19_implicit_standalone_mode_reports_its_selector_origin_without_generated_resource()
            throws IOException {
        Path root = fixture(false);
        try (Fixtures.RecordingLoader loader = fixtureLoader(root)) {
            runner(loader, "optional:classpath:/application.properties")
                    .withPropertyValues("topolith.standalone=sample")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        Map<?, ?> module = module(context.getBean(TopolithEndpoint.class));
                        assertThat(module.get("mode")).isEqualTo("internal");
                        assertThat((String) module.get("origin")).contains("'test'", "topolith.standalone");
                    });
        }
    }

    @ParameterizedTest
    @CsvSource({"properties", "default", "test"})
    void ac_val_19_relaxed_mode_origin_without_generated_resource(String source) throws IOException {
        Path root = fixture(false);
        String alias = "topolith.modules.sample.MODE";
        Fixtures.resource(root, "application.properties", source.equals("properties")
                ? alias + "=internal\n" : source.equals("test") ? MODE + "=none\n" : "");
        try (var loader = fixtureLoader(root)) {
            var runner = runner(loader, "classpath:/application.properties")
                    .withPropertyValues("topolith.standalone=sample")
                    .withInitializer(context -> {
                        if (source.equals("default")) {
                            context.getEnvironment().getPropertySources().addLast(
                                    new DefaultPropertiesPropertySource(Map.of(alias, "internal")));
                        }
                        new ConfigDataApplicationContextInitializer().initialize(context);
                    });
            if (source.equals("test")) {
                runner = runner.withPropertyValues(alias + "=internal");
            }
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                Map<?, ?> module = module(context.getBean(TopolithEndpoint.class));
                assertThat(module.get("mode")).isEqualTo("internal");
                String origin = (String) module.get("origin");
                assertThat(origin).isNotBlank().doesNotContain("topolith.standalone", "'configurationProperties'");
                switch (source) {
                    case "properties" -> assertThat(origin).contains("application.properties", "1:");
                    case "default" -> assertThat(origin).contains("defaultProperties", alias);
                    case "test" -> assertThat(origin).contains("'test'", alias);
                    default -> throw new AssertionError(source);
                }
            });
        }
    }

    private Path fixture(boolean generated) throws IOException {
        Path root = Fixtures.dir(temp, "host");
        Fixtures.module(Fixtures.dir(temp, "module"), "sample", Fixtures.BASE + ".empty", List.of());
        if (generated) {
            Fixtures.resource(root, GENERATED, MODE + "=none\n");
        }
        return root;
    }

    private Fixtures.RecordingLoader fixtureLoader(Path host) {
        return new Fixtures.RecordingLoader(host, temp.resolve("module"));
    }

    private static ApplicationContextRunner runner(ClassLoader loader, String location) {
        return new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                .withPropertyValues("spring.config.location=" + location,
                        "management.endpoints.web.exposure.include=topolith");
    }

    private static Map<?, ?> module(TopolithEndpoint endpoint) {
        return (Map<?, ?>) ((Map<?, ?>) endpoint.modules().get("modules")).get("sample");
    }

    static String testOrigin(String id) {
        return "property source 'test' (\"topolith.modules." + id + ".mode\" from property source \"test\")";
    }

    @Configuration(proxyBeanMethods = false)
    @Import(TopolithAutoConfiguration.class)
    static class Host { }
}
