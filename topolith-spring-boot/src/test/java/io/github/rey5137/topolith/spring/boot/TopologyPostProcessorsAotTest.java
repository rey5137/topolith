package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopologyPostProcessorsAotTest {
    @TempDir
    Path temp;

    @Test
    void ac_aot_15_loopback_startup_restores_topology_before_checking_the_server() throws IOException {
        recorded("loopback", runner -> runner.withBean(LoopbackConfiguration.Startup.class).run(context -> {
            TopolithException failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertEquals(List.of(TopolithCode.TL0026), failure.diagnostics().stream().map(d -> d.code()).toList());
        }));
    }

    @Test
    void ac_aot_15_loopback_provider_check_restores_topology_without_an_earlier_post_processor() throws IOException {
        recorded("loopback", runner -> runner.withBean("providerCheck", BeanFactoryPostProcessor.class,
                LoopbackConfiguration::topolithLoopbackProviderCheck).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertNotNull(context.getBean(TopologyResolver.RESOLUTION_BEAN));
                }));
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "none"})
    void ac_aot_15_listed_check_restores_recorded_modes_without_aggregate_binding(String mode) throws IOException {
        PropertySource<String> runtime = new PropertySource<>("runtime", mode) {
            @Override
            public Object getProperty(String name) {
                return name.equals("topolith.modules.sample.mode") ? source : null;
            }
        };
        recorded(mode, runtime, runner -> runner.withBean(ListedContractsCheck.class).run(context -> {
            assertNull(context.getStartupFailure());
            var factory = context.getBeanFactory();
            var resolution = factory.getBean(TopologyResolver.RESOLUTION_BEAN, TopologyResolver.Resolution.class);
            assertEquals(Mode.parse(mode).orElseThrow(), resolution.topology().mode("sample"));
            assertSame(resolution, TopologyResolver.resolve(factory, context.getEnvironment(),
                    factory.getBeanClassLoader()));
            if (mode.equals("none")) {
                assertTrue(resolution.topology().internal().isEmpty());
                assertTrue(resolution.listed().isEmpty());
            }
        }));
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "external", "internal", "loopback"})
    void ac_mode_21_aot_rejects_unknown_runtime_modes_as_on_the_jvm(String mode) throws IOException {
        PropertySource<?> runtime = new MapPropertySource("runtime", Map.of(
                "topolith.modules.sample.mode", "none", "topolith.modules.ghost.mode", mode));
        recorded("none", runtime, runner -> {
            TopolithException[] expected = new TopolithException[1];
            runner.withInitializer(context -> expected[0] = assertThrows(TopolithException.class,
                    () -> TopologyResolver.requested(context.getEnvironment(), context.getClassLoader())))
                    .withBean(ListedContractsCheck.class).run(context -> {
                        TopolithException failure = assertInstanceOf(TopolithException.class,
                                context.getStartupFailure());
                        TopolithCode code = mode.equals("internal") || mode.equals("loopback")
                                ? TopolithCode.TL0002 : TopolithCode.TL0016;
                        assertEquals(List.of(code), failure.diagnostics().stream().map(d -> d.code()).toList());
                        assertEquals(expected[0].getMessage(), failure.getMessage());
                    });
        });
    }

    @Test
    void ac_mode_21_aot_allows_absent_module_settings_without_a_mode() throws IOException {
        PropertySource<?> runtime = new MapPropertySource("runtime", Map.of(
                "topolith.modules.sample.mode", "none", "topolith.modules.ghost.remote.url", "http://localhost"));
        recorded("none", runtime, runner -> runner.withBean(ListedContractsCheck.class)
                .run(context -> assertNull(context.getStartupFailure())));
    }

    private void recorded(String mode, Consumer<ApplicationContextRunner> check) throws IOException {
        recorded(mode, new MapPropertySource("runtime", Map.of("topolith.modules.sample.mode", mode)), check);
    }

    private void recorded(String mode, PropertySource<?> runtime, Consumer<ApplicationContextRunner> check)
            throws IOException {
        StringWriter descriptor = new StringWriter();
        Descriptors.write(ModuleDescriptor.builder("sample").packageName(Fixtures.BASE + ".empty")
                .apiPackages(List.of(Fixtures.BASE + ".empty.api")).apiVersion("1.0.0").build(), descriptor);
        Path root = Fixtures.dir(temp, "module");
        Path resource = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(resource.getParent());
        Files.writeString(resource, descriptor.toString());
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            check.accept(new ApplicationContextRunner().withClassLoader(loader)
                .withSystemProperties("spring.aot.enabled=true")
                .withInitializer(context -> {
                    context.getEnvironment().getPropertySources().addFirst(runtime);
                    var beans = context.getBeanFactory();
                    beans.registerSingleton(RecordedTopology.BEAN_NAME, new RecordedTopology(Map.of("sample", mode),
                            mode.equals("loopback") ? Set.of("sample") : Set.of(),
                            mode.equals("none") ? Map.of() : Map.of("sample", Set.of()), Map.of(), Map.of(), Map.of(),
                            Map.of()));
                    beans.registerSingleton(RecordedDescriptors.BEAN_NAME, new RecordedDescriptors(
                            Map.of(resource.toUri().toString(), descriptor.toString()),
                            Map.of(), Map.of(), mode.equals("none") ? Map.of() : Map.of("sample", Set.of())));
                }));
        }
    }
}
