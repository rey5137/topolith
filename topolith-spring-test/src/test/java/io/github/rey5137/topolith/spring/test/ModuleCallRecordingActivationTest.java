package io.github.rey5137.topolith.spring.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

class ModuleCallRecordingActivationTest {
    @TempDir Path directory;

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withInitializer(context ->
                new TopolithContextCustomizerFactory().createContextCustomizer(getClass(), List.of())
                        .customizeContext(context, null));
    }

    @Test
    void ac_rep_34_servlet_and_test_rest_template_capabilities_are_available() {
        runner().withPropertyValues("topolith.test.record-calls=true")
                .withBean(ObservationRegistry.class, ObservationRegistry::create).run(context -> {
                    assertNull(context.getStartupFailure());
                    var capabilities = context.getBean(ModuleCallRecorder.class).capabilities();
                    assertTrue(capabilities.get("http-servlet"));
                    assertTrue(capabilities.get("test-rest-template"));
                });
    }

    @Test
    void ac_rep_34_missing_reactive_stack_is_unavailable() throws Exception {
        try (var loader = new FilteredClassLoader("org.springframework.web.reactive")) {
            runner().withClassLoader(loader).withPropertyValues("topolith.test.record-calls=true")
                    .withBean(ObservationRegistry.class, ObservationRegistry::create).run(context -> {
                        assertNull(context.getStartupFailure());
                        assertFalse(context.getBean(ModuleCallRecorder.class).capabilities().get("http-reactive"));
                    });
        }
    }

    @Test
    void ac_rep_34_published_audits_retain_servlet_capabilities() throws Exception {
        Path[] runDirectory = new Path[1];
        try (var loader = new FilteredClassLoader("org.springframework.web.reactive");
                var session = RecordingSession.open()) {
            runner().withClassLoader(loader).withPropertyValues("topolith.test.record-calls=true",
                            "topolith.test.record-calls.directory=" + directory)
                    .withBean(ObservationRegistry.class, ObservationRegistry::create).run(context -> {
                        assertNull(context.getStartupFailure());
                        var recorder = context.getBean(ModuleCallRecorder.class);
                        var recording = recorder.recording(context.getEnvironment());
                        runDirectory[0] = recording.directory;
                        var test = recording.testClass("example.Servlet");
                        recorder.begin(test, "request");
                        recorder.end();
                        recording.verify(test);
                    });
        }
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var lines = Files.readAllLines(runDirectory[0].resolve("example.Servlet.jsonl"));
        var audit = json.readTree(lines.getLast()).path("capabilities");
        var manifest = json.readTree(Files.readString(runDirectory[0].resolve("manifest.json")));
        var capabilities = manifest.path("contexts").get(0).path("capabilities");
        for (var value : List.of(audit, capabilities)) {
            assertTrue(value.path("http-servlet").asBoolean());
            assertTrue(value.path("test-rest-template").asBoolean());
            assertFalse(value.path("http-reactive").asBoolean());
        }
    }

    @Test
    void ac_test_40_aot_generation_defers_recording_until_runtime() {
        try (var context = new org.springframework.context.support.GenericApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "recording", java.util.Map.of("topolith.test.record-calls", true)));
            new TopolithContextCustomizerFactory().createContextCustomizer(getClass(), List.of())
                    .customizeContext(context, null);
            context.refreshForAotProcessing(new org.springframework.aot.hint.RuntimeHints());
            assertTrue(context.containsBeanDefinition(
                    TopolithContextCustomizerFactory.RecordingBootstrap.class.getName()));
            assertFalse(context.containsBean(ModuleCallRecorder.class.getName()));
            assertFalse(context.containsBean(RecordingHttpSupport.class.getName()));
        }
    }

    @Test
    void ac_test_40_invalid_redirect_guard_fails_setup_only_when_recording() {
        runner().withPropertyValues("topolith.test.record-calls=true",
                        "topolith.test.record-calls.redirect-guard=invalid")
                .withBean(ObservationRegistry.class, ObservationRegistry::create).run(this::assertUnavailable);
        runner().withPropertyValues("topolith.test.record-calls=false",
                        "topolith.test.record-calls.redirect-guard=invalid")
                .run(context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_test_40_boolean_redirect_guard_values_are_accepted() {
        for (String value : List.of("true", "false")) {
            runner().withPropertyValues("topolith.test.record-calls=true",
                            "topolith.test.record-calls.redirect-guard=" + value)
                    .withBean(ObservationRegistry.class, ObservationRegistry::create)
                    .run(context -> assertNull(context.getStartupFailure()));
        }
    }

    @Test
    void ac_test_49_invalid_deadline_fails_setup_with_exact_code() {
        for (String value : List.of("0", "-1", "invalid", "1.5", "9223372036854775807")) {
            runner().withPropertyValues("topolith.test.record-calls=true",
                            "topolith.test.record-calls.verification-timeout-ms=" + value)
                    .withBean(ObservationRegistry.class, ObservationRegistry::create).run(this::assertUnavailable);
        }
    }

    @Test
    void ac_test_47_missing_registry_fails_setup_with_exact_code() {
        runner().withPropertyValues("topolith.test.record-calls=true").run(this::assertUnavailable);
    }

    @Test
    void ac_test_47_noop_registry_fails_setup_with_exact_code() {
        runner().withPropertyValues("topolith.test.record-calls=true")
                .withBean(ObservationRegistry.class, () -> ObservationRegistry.NOOP).run(this::assertUnavailable);
    }

    @Test
    void ac_test_47_ambiguous_registries_fail_instead_of_picking_one() {
        runner().withPropertyValues("topolith.test.record-calls=true")
                .withBean("first", ObservationRegistry.class, ObservationRegistry::create)
                .withBean("second", ObservationRegistry.class, ObservationRegistry::create)
                .run(this::assertUnavailable);
    }

    @Test
    void ac_test_47_explicitly_disabled_module_observations_fail_setup_with_exact_code() {
        runner().withPropertyValues("topolith.test.record-calls=true",
                        "management.observations.enable.topolith.module.call=false")
                .withBean(ObservationRegistry.class, ObservationRegistry::create).run(this::assertUnavailable);
    }

    @Test
    void ac_test_47_missing_required_infrastructure_fails_only_when_requested() throws Exception {
        for (String missing : List.of("io.micrometer.observation", "io.micrometer.context",
                "org.junit.platform.launcher")) {
            try (var loader = new FilteredClassLoader(missing)) {
                runner().withClassLoader(loader).withPropertyValues("topolith.test.record-calls=true")
                        .run(this::assertUnavailable);
                runner().withClassLoader(loader).withPropertyValues("topolith.test.record-calls=false")
                        .run(context -> {
                            assertNull(context.getStartupFailure());
                            assertFalse(context.containsBean(ModuleCallRecorder.class.getName()));
                        });
            }
        }
    }

    @Test
    void ac_test_47_off_creates_no_state_or_directory_and_does_not_touch_dormant_beans() {
        Path output = directory.resolve("absent");
        AtomicInteger created = new AtomicInteger();
        runner().withPropertyValues("topolith.test.record-calls=false",
                        "topolith.test.record-calls.directory=" + output)
                .withInitializer(context -> {
                    var definition = new RootBeanDefinition(Object.class, () -> {
                        created.incrementAndGet();
                        return new Object();
                    });
                    definition.setLazyInit(true);
                    ((BeanDefinitionRegistry) context.getBeanFactory())
                            .registerBeanDefinition("dormantNoneModule", definition);
                }).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertFalse(context.containsBean(ModuleCallRecorder.class.getName()));
                    assertFalse(context.containsBean(RecordingServletFilter.class.getName()));
                    assertFalse(context.containsBean(RecordingHttpSupport.class.getName()));
                    assertFalse(context.containsBean(RecordingMockMvc.class.getName()));
                    assertEquals(0, created.get());
                    assertFalse(Files.exists(output));
                });
    }

    @Test
    void ac_test_47_http_filter_is_installed_only_with_servlet_support() throws Exception {
        runner().withPropertyValues("topolith.test.record-calls=true")
                .withBean(ObservationRegistry.class, ObservationRegistry::create).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(context.containsBean(RecordingServletFilter.class.getName()));
                });
        try (var loader = new FilteredClassLoader("org.springframework.boot.web.servlet")) {
            runner().withClassLoader(loader).withPropertyValues("topolith.test.record-calls=true")
                    .withBean(ObservationRegistry.class, ObservationRegistry::create).run(context -> {
                        assertNull(context.getStartupFailure());
                        assertFalse(context.containsBean(RecordingServletFilter.class.getName()));
                    });
        }
    }

    @Test
    void ac_test_47_unused_optional_integrations_do_not_prevent_recording_or_activate_none_module() throws Exception {
        try (var loader = new FilteredClassLoader(
                "jakarta.servlet", "reactor", "org.springframework.transaction", "tools.jackson")) {
            AtomicInteger dormant = new AtomicInteger();
            runner().withClassLoader(loader).withPropertyValues("topolith.test.record-calls=true")
                    .withBean(ObservationRegistry.class, ObservationRegistry::create)
                    .withInitializer(context -> {
                        var definition = new RootBeanDefinition(Object.class, () -> {
                            dormant.incrementAndGet();
                            return new Object();
                        });
                        definition.setLazyInit(true);
                        ((BeanDefinitionRegistry) context.getBeanFactory())
                            .registerBeanDefinition("dormantNoneModule", definition);
                    }).run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(1, context.getBeansOfType(ModuleCallRecorder.class).size());
                        assertEquals(0, dormant.get());
                    });
        }
    }

    private void assertUnavailable(AssertableApplicationContext context) {
        Throwable failure = context.getStartupFailure();
        while (failure != null && failure.getCause() != null) { failure = failure.getCause(); }
        assertEquals(TopolithCode.TL0084, assertInstanceOf(TopolithException.class, failure).code());
    }
}
