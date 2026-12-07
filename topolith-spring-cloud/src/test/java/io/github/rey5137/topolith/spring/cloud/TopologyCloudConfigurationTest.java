package io.github.rey5137.topolith.spring.cloud;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.cloud.autoconfigure.RefreshAutoConfiguration;
import org.springframework.cloud.context.refresh.ConfigDataContextRefresher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.DefaultResourceLoader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TopologyCloudConfigurationTest {
    private static final String URL_KEY = "topolith.modules.payment.remote.url";
    private static final String TARGET = "http://payment:8080";
    private static final String GENERATED = "META-INF/topolith/topology.properties";
    private static final String LOCATION = "--spring.config.location=optional:classpath:/";

    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ac_topo_13_bootstrap_leaves_placeholder_comparison_to_main_config_data(boolean equal) throws IOException {
        String target = equal ? TARGET : "http://different:8080";
        write(GENERATED, URL_KEY + "=${GENERATED_PAYMENT_URL}\n");
        write("bootstrap.properties", "bootstrap.reached=true\n");
        write("application.properties",
                "GENERATED_PAYMENT_URL=" + TARGET + "\nDEFAULT_PAYMENT_URL=" + target + "\n");
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (var loader = loader()) {
            thread.setContextClassLoader(loader);
            var application = application(loader);
            application.setDefaultProperties(Map.of(URL_KEY, "${DEFAULT_PAYMENT_URL}"));
            if (equal) {
                var context = application.run(LOCATION, "--spring.cloud.bootstrap.enabled=true");
                var parent = (ConfigurableApplicationContext) context.getParent();
                try (parent; context) {
                    assertThat(parent).isNotNull();
                    assertThat(parent.getEnvironment().getProperty("bootstrap.reached")).isEqualTo("true");
                    var sources = parent.getEnvironment().getPropertySources();
                    assertThat(sources.get("topolithGeneratedTopology").getProperty(URL_KEY))
                            .isEqualTo("${GENERATED_PAYMENT_URL}");
                    assertThat(sources.get("defaultProperties").getProperty(URL_KEY))
                            .isEqualTo("${DEFAULT_PAYMENT_URL}");
                    assertThat(parent.getEnvironment().containsProperty("GENERATED_PAYMENT_URL")).isFalse();
                    assertThat(context.getEnvironment().getProperty(URL_KEY)).isEqualTo(TARGET);
                }
            } else {
                TopolithException failure = assertThrows(TopolithException.class, () -> {
                    try (var context = application.run(LOCATION, "--spring.cloud.bootstrap.enabled=true")) {
                        assertThat(context.isActive()).isTrue();
                    }
                });
                assertThat(failure.code()).isEqualTo(TopolithCode.TL0090);
                assertThat(failure).hasMessageContaining(URL_KEY).hasMessageContaining(target)
                        .hasMessageContaining(TARGET).hasMessageContaining("defaultProperties");
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test
    void ac_topo_14_cloud_config_data_refresh_reloads_equal_generated_and_packaged_values() throws IOException {
        write(GENERATED, URL_KEY + "=${PAYMENT_URL}\n");
        String packaged = URL_KEY + "=" + TARGET + "\nPAYMENT_URL=" + TARGET + "\n";
        write("application.properties", packaged + "reload.marker=before\n");
        try (var loader = loader(); var context = application(loader).run(LOCATION)) {
            assertThat(context.getEnvironment().getProperty("reload.marker")).isEqualTo("before");
            write("application.properties", packaged + "reload.marker=after\n");
            assertThat(context.getBean(ConfigDataContextRefresher.class).refresh()).contains("reload.marker");
            assertThat(context.getEnvironment().getProperty("reload.marker")).isEqualTo("after");
            assertThat(context.getEnvironment().getProperty(URL_KEY)).isEqualTo(TARGET);
        }
    }

    private URLClassLoader loader() throws IOException {
        return new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader());
    }

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static SpringApplication application(ClassLoader loader) {
        var application = new SpringApplication(new DefaultResourceLoader(loader), Host.class);
        application.setMainApplicationClass(Host.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        return application;
    }

    @Configuration(proxyBeanMethods = false)
    @Import(RefreshAutoConfiguration.class)
    static class Host { }
}
