package io.github.rey5137.topolith.spring.boot;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.fixture.host.Hosts.Host;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The gateway keys without topolith-spring-cloud-gateway and SCG Server MVC on the class path (R-AUD-03); the checks
 * that need both present are in that module's tests.
 */
class GatewaySettingsTest {
    @TempDir
    Path root;

    @BeforeEach
    void descriptor() throws Exception {
        Path file = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName("example.sample")
                    .apiVersion("1.0.0").audiences(Set.of("mobile")).build(), out);
        }
    }

    @Test
    void ac_aud_13_an_enabled_gateway_without_the_gateway_module_fails_naming_it() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.gateway.enabled=true").run(context -> {
                TopolithException failure = LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0056,
                        "topolith-spring-cloud-gateway is not on the classpath");
                // neither is SCG Server MVC, and the host is not a web application; the gateway module's tests hide
                // each one alone
                assertEquals(3, failure.diagnostics().size(), failure.getMessage());
                assertTrue(failure.getMessage().contains("spring-cloud-starter-gateway-server-webmvc"));
                assertTrue(failure.getMessage().contains("a Topolith gateway needs Spring MVC"));
            });
        }
    }

    @Test
    void ac_aud_12_a_disabled_gateway_reads_none_of_its_keys() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.gateway.enabled=false",
                    "topolith.audiences.mobile.gateway.path=relative",
                    "topolith.audiences.mobile.gateway.modules.absent.path=/x").run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(List.of(),
                                context.getBean(TopologyResolver.Resolution.class).gatewayRoutes());
                    });
        }
    }

    @Test
    void ac_aud_12_an_invalid_enabled_value_fails() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.gateway.enabled=maybe").run(context ->
                    LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0052, "gateway.enabled"));
        }
    }

    private ApplicationContextRunner runner(ClassLoader loader) {
        return new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=none",
                        "topolith.audiences.mobile.path=/mobile");
    }
}
