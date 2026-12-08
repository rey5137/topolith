package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.net.URLClassLoader;
import java.util.List;
import java.util.stream.Stream;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;

class TopolithModuleModeConfigurationTest {
    private static final String MODE = "topolith.modules.settings.mode";
    private static final String VALUE = "settings.default-limit";
    private static final String MODULE_SOURCE = "topolith module config 'settings'";
    private static ClassLoader original;
    private static URLClassLoader fixtures;

    @BeforeAll
    static void installFixtures() {
        original = Thread.currentThread().getContextClassLoader();
        fixtures = FixtureLoader.create("module-mode-descriptors/");
        Thread.currentThread().setContextClassLoader(fixtures);
    }

    @AfterAll
    static void removeFixtures() throws IOException {
        Thread.currentThread().setContextClassLoader(original);
        fixtures.close();
    }

    @SpringBootTest(classes = TopolithTestModesTest.Host.class, webEnvironment = WebEnvironment.RANDOM_PORT,
            properties = "spring.config.name=topolith-module-mode-host")
    static class Host { }

    @TopolithModuleMode(id = "settings", mode = Mode.LOOPBACK)
    static class Loopback extends Host { }

    @TopolithModuleMode(id = "settings", mode = Mode.EXTERNAL)
    static class External extends Host { }

    @TopolithModuleMode(id = "settings", mode = Mode.NONE)
    static class None extends Host { }

    static class LateDynamicMode extends Host {
        @DynamicPropertySource
        static void mode(DynamicPropertyRegistry registry) {
            registry.add(MODE, () -> "none");
        }
    }

    @SpringJUnitConfig(TopolithTestModesTest.Host.class)
    @TopolithModuleMode(id = "settings", mode = Mode.INTERNAL)
    static class PlainSpringTest { }

    static Stream<Arguments> modes() {
        return Stream.of(Arguments.of(Host.class, Mode.INTERNAL, "42"),
                Arguments.of(Loopback.class, Mode.LOOPBACK, "42"),
                Arguments.of(External.class, Mode.EXTERNAL, null), Arguments.of(None.class, Mode.NONE, null));
    }

    @ParameterizedTest
    @MethodSource("modes")
    void ac_test_01_ac_test_02_ac_test_16_annotation_applies_before_module_file_selection(
            Class<?> testClass, Mode mode, String expectedValue) {
        var testContext = new TestContextManager(testClass).getTestContext();
        try {
            var context = (ConfigurableApplicationContext) testContext.getApplicationContext();
            var environment = context.getEnvironment();
            assertEquals(mode.id(), environment.getProperty(MODE));
            assertEquals(expectedValue, environment.getProperty(VALUE));
            assertEquals(expectedValue != null, environment.getPropertySources().stream()
                    .anyMatch(source -> source.getName().startsWith(MODULE_SOURCE)));
        } finally {
            testContext.markApplicationContextDirty(null);
        }
    }

    @Test
    void ac_conf_11_dynamic_mode_without_annotation_is_still_late() {
        var testContext = new TestContextManager(LateDynamicMode.class).getTestContext();
        var failure = assertThrows(IllegalStateException.class, testContext::getApplicationContext);
        var error = assertInstanceOf(TopolithException.class, NestedExceptionUtils.getMostSpecificCause(failure));
        assertEquals(List.of(TopolithCode.TL0095), error.diagnostics().stream().map(d -> d.code()).toList());
    }

    @Test
    void ac_conf_11_spring_test_customizer_selects_active_mode_without_loading_module_configuration() {
        var testContext = new TestContextManager(PlainSpringTest.class).getTestContext();
        var failure = assertThrows(IllegalStateException.class, testContext::getApplicationContext);
        var error = assertInstanceOf(TopolithException.class, NestedExceptionUtils.getMostSpecificCause(failure));
        assertEquals(List.of(TopolithCode.TL0095), error.diagnostics().stream().map(d -> d.code()).toList());
        assertTrue(error.getMessage().contains("module 'settings' has mode '<not selected>' at module configuration"
                + " selection and 'internal' at context refresh"), error.getMessage());
    }
}
