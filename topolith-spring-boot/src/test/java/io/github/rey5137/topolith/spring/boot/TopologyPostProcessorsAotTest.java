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
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    private void recorded(String mode, Consumer<ApplicationContextRunner> check) throws IOException {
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
                    context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("runtime",
                            Map.of("topolith.modules.sample.mode", mode)));
                    var beans = context.getBeanFactory();
                    beans.registerSingleton(RecordedTopology.BEAN_NAME, new RecordedTopology(Map.of("sample", mode),
                            Set.of("sample"), Map.of("sample", Set.of()), Map.of()));
                    beans.registerSingleton(RecordedDescriptors.BEAN_NAME, new RecordedDescriptors(
                            Map.of(resource.toUri().toString(), descriptor.toString()),
                            Map.of(), Map.of(), Map.of("sample", Set.of())));
                }));
        }
    }
}
