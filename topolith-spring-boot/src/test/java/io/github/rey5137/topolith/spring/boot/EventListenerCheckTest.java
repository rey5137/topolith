package io.github.rey5137.topolith.spring.boot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.eventfixture.host.EventHost;
import io.github.rey5137.topolith.spring.boot.eventfixture.listener.ListenerConfiguration;
import io.github.rey5137.topolith.spring.boot.eventfixture.listener.ListenerConfiguration.Collector;
import io.github.rey5137.topolith.spring.boot.eventfixture.publisher.api.Created;
import io.github.rey5137.topolith.spring.boot.eventfixture.publisher.api.Shapes;
import io.github.rey5137.topolith.spring.boot.eventfixture.publisher.PublisherConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

class EventListenerCheckTest {
    @TempDir Path root;

    private void run(String publisher, String listener, String shape, Consumer<AssertableApplicationContext> test)
            throws Exception {
        run(publisher, listener, shape, Created.class.getName(), test);
    }

    private void run(String publisher, String listener, String shape, String published,
            Consumer<AssertableApplicationContext> test) throws Exception {
        var publication = ModuleDescriptor.builder("publisher")
                .packageName(PublisherConfiguration.class.getPackageName())
                .apiPackages(List.of(Created.class.getPackageName())).publishes(Set.of(published))
                .apiVersion("1.0.0").build();
        if (publisher.equals("none")) {
            Path file = root.resolve("META-INF/topolith/apis/publisher.properties");
            Files.createDirectories(file.getParent());
            try (var out = Files.newBufferedWriter(file)) { Descriptors.write(publication.api(), out); }
        } else { write(publication); }
        write(ModuleDescriptor.builder("listener").packageName(ListenerConfiguration.class.getPackageName())
                .apiPackages(List.of(ListenerConfiguration.class.getPackageName() + ".api"))
                .optional(List.of("publisher")).listens(Set.of(Created.class.getName())).apiVersion("1.0.0").build());
        Fixtures.imports(root, publisher.equals("none")
                ? new String[]{ListenerConfiguration.class.getName()}
                : new String[]{PublisherConfiguration.class.getName(), ListenerConfiguration.class.getName()});
        try (var loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner(listener.equals("loopback")
                    ? AnnotationConfigServletWebServerApplicationContext::new : AnnotationConfigApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(EventHost.class)
                    .withPropertyValues(publisher.equals("external")
                            ? new String[]{"topolith.modules.publisher.remote.url=http://localhost:8090"}
                            : new String[0])
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.publisher.mode=" + publisher,
                            "topolith.modules.listener.mode=" + listener, "event.shape=" + shape)
                    .run(test::accept);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "missingAsync", "beforeCommit"})
    void ac_evt_08_loopback_listener_rejects_invalid_cross_module_forms(String shape) throws Exception {
        run("internal", "loopback", shape, context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertEquals(List.of("TL0071"), failure.diagnostics().stream().map(d -> d.code().name()).toList());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "missingAsync", "beforeCommit"})
    void ac_evt_08_external_publisher_still_requires_the_async_after_commit_form(String shape) throws Exception {
        run("external", "internal", shape, context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertEquals(List.of("TL0071"), failure.diagnostics().stream().map(d -> d.code().name()).toList());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "missingAsync", "beforeCommit", "payload"})
    void ac_evt_08_none_publisher_still_requires_active_foreign_listener_validation(String shape) throws Exception {
        run("none", "internal", shape, context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertEquals(List.of("TL0071"), failure.diagnostics().stream().map(d -> d.code().name()).toList());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"payload", "inheritedPayload"})
    void ac_evt_08_payload_wrapper_listener_cannot_bypass_validation(String shape) throws Exception {
        run("internal", "internal", shape, context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertEquals(List.of("TL0071"), failure.diagnostics().stream().map(d -> d.code().name()).toList());
        });
    }

    @Test
    void ac_evt_08_unrelated_payload_type_does_not_match_the_declared_event() throws Exception {
        run("internal", "internal", "unrelatedPayload", context -> {
            assertNull(context.getStartupFailure());
            assertDoesNotThrow(() -> context.publishEvent(new Created("order")));
        });
    }

    @ParameterizedTest
    @CsvSource({"Contract,an interface", "Marker,an annotation", "Kind,an enum", "Base,an abstract class",
            "Open,a non-final class", "Inner,an inner class"})
    void ac_evt_03_hand_written_descriptor_listing_a_disallowed_kind_fails_with_tl0068(String type, String reason)
            throws Exception {
        String name = Shapes.class.getName() + "$" + type;
        run("internal", "internal", "plain", name, context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertEquals(List.of("TL0068"), failure.diagnostics().stream().map(d -> d.code().name()).toList());
            assertTrue(failure.getMessage().contains(name), failure.getMessage());
            assertTrue(failure.getMessage().contains("module 'publisher'"), failure.getMessage());
            assertTrue(failure.getMessage().contains("is " + reason), failure.getMessage());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"Valid", "Closed"})
    void ac_evt_03_hand_written_descriptor_listing_a_record_or_final_class_starts(String type) throws Exception {
        run("internal", "internal", "plain", Shapes.class.getName() + "$" + type,
                context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_evt_03_none_publisher_listing_a_disallowed_kind_is_not_loaded() throws Exception {
        run("none", "internal", "plain", Shapes.class.getName() + "$Contract",
                context -> assertNull(context.getStartupFailure()));
    }

    private void write(ModuleDescriptor module) throws Exception {
        Path file = root.resolve("META-INF/topolith/modules/" + module.id() + ".properties");
        Files.createDirectories(file.getParent());
        try (var out = Files.newBufferedWriter(file)) { Descriptors.write(module, out); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "missingAsync", "beforeCommit"})
    void ac_evt_08_invalid_cross_module_forms_fail_all_internal_startup_with_tl0071(String shape) throws Exception {
        run("internal", "internal", shape, context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertTrue(failure.getMessage().contains("TL0071"), failure.getMessage());
            assertTrue(failure.getMessage().contains("publisher"));
            assertTrue(failure.getMessage().contains("listener"));
            assertTrue(failure.getMessage().contains("receive"));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"valid", "modulith", "validPayload"})
    void ac_evt_07_supported_listeners_run_async_after_commit_and_never_after_rollback(String shape) throws Exception {
        run("internal", "internal", shape, context -> {
            assertNull(context.getStartupFailure());
            var receiver = context.getBean(Collector.class);
            var transaction = new TransactionTemplate(context.getBean(EventHost.Manager.class));
            Created value = new Created("order");
            String caller = Thread.currentThread().getName();
            transaction.executeWithoutResult(status -> {
                context.publishEvent(value);
                try { assertNull(receiver.take(0)); } catch (InterruptedException e) { throw new AssertionError(e); }
            });
            try {
                var receipt = receiver.take(5000);
                assertNotNull(receipt);
                assertEquals(value, receipt.event());
                assertNotEquals(caller, receipt.thread());
                if (shape.equals("modulith")) { assertTrue(receipt.transaction()); }
                transaction.executeWithoutResult(status -> {
                    context.publishEvent(new Created("rollback"));
                    status.setRollbackOnly();
                });
                assertNull(receiver.take(100));
            } catch (InterruptedException e) { throw new AssertionError(e); }
        });
    }

    @Test
    void ac_evt_09_same_module_plain_listener_keeps_synchronous_spring_semantics() throws Exception {
        run("internal", "none", "plain", context -> {
            assertNull(context.getStartupFailure());
            Created value = new Created("order");
            new TransactionTemplate(context.getBean(EventHost.Manager.class)).executeWithoutResult(status -> {
                context.publishEvent(value);
                assertSame(value, context.getBean(PublisherConfiguration.SameModule.class).received());
            });
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "payload", "inheritedPayload"})
    void ac_evt_10_none_listening_module_has_no_listener_or_validation_or_delivery(String shape) throws Exception {
        run("internal", "none", shape, context -> {
            assertNull(context.getStartupFailure());
            assertTrue(context.getBeansOfType(Collector.class).isEmpty());
            assertTrue(context.getBeansOfType(ListenerConfiguration.class).isEmpty());
            assertDoesNotThrow(() -> context.publishEvent(new Created("order")));
        });
    }

}
