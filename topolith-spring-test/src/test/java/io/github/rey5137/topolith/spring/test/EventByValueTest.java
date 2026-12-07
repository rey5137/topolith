package io.github.rey5137.topolith.spring.test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.ApplicationEvent;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class EventByValueTest {
    public record Created(String name) { }

    public static class GetterOnly {
        private String stored;
        public GetterOnly() { }
        GetterOnly(String value) { stored = value; }
        public String getName() { return stored; }
    }

    @io.github.rey5137.topolith.annotation.TopolithEvent
    @JsonIgnoreProperties({"source", "timestamp"})
    public static class BrokenApplicationEvent extends ApplicationEvent {
        private String stored;
        public BrokenApplicationEvent() { super("publisher"); }
        BrokenApplicationEvent(String value) { this(); stored = value; }
        public String getName() { return stored; }
    }

    public static class WriteFailure {
        public String getName() { throw new IllegalStateException("secret"); }
    }

    public static class ReadFailure {
        public String getName() { return "secret"; }
        public void setName(String value) { throw new IllegalStateException(value); }
    }

    private ApplicationContextRunner runner(String mode, boolean mapper) {
        return runner(mode, mapper, true);
    }

    private ApplicationContextRunner runner(String mode, boolean mapper, boolean optIn) {
        var module = ModuleDescriptor.builder("publisher").packageName("fixture.publisher")
                .apiPackages(List.of(getClass().getPackageName())).apiVersion("1.0.0")
                .publishes(Set.of(Created.class.getName(), GetterOnly.class.getName(), WriteFailure.class.getName(),
                        ReadFailure.class.getName(), BrokenApplicationEvent.class.getName(), Mutable.class.getName()))
                .build();
        Topology topology = Topology.resolve(List.of(module), List.of(), Map.of("publisher", mode), null);
        var runner = new ApplicationContextRunner().withInitializer(context ->
                context.getBeanFactory().registerSingleton("topolithTopology", topology));
        if (mapper) {
            runner = runner.withBean(JsonMapper.class, () -> JsonMapper.builder()
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build());
        }
        if (!optIn) {
            return runner.withInitializer(context -> new TopolithContextCustomizerFactory()
                    .createContextCustomizer(getClass(), List.of()).customizeContext(context, null));
        }
        var selected = TopolithTestModes.module("publisher");
        if (mode.equals("none")) { selected.none(); } else { selected.internal(); }
        return selected.byValue().applyTo(runner);
    }

    @Test
    void ac_evt_05_direct_application_event_fails_with_path_and_records_the_violation() {
        runner("internal", true).run(context -> {
            assertNull(context.getStartupFailure());
            var delivered = new AtomicReference<>();
            context.getSourceApplicationContext().addApplicationListener(event -> {
                if (event instanceof BrokenApplicationEvent) { delivered.set(event); }
            });
            var failure = assertThrows(AssertionError.class,
                    () -> context.publishEvent(new BrokenApplicationEvent("secret")));
            assertTrue(failure.getMessage().startsWith("TL0070"));
            assertTrue(failure.getMessage().contains("publisher"));
            assertTrue(failure.getMessage().contains(BrokenApplicationEvent.class.getName()));
            assertTrue(failure.getMessage().contains("$.name"), failure.getMessage());
            assertFalse(failure.getMessage().contains("secret"));
            assertNull(delivered.get());
            assertEquals(List.of(failure), context.getBean(ByValueRecorder.class).finish());
        });
    }

    @Test
    void ac_evt_05_spring_testcontext_customizer_installs_the_publication_check_without_opt_in() {
        runner("internal", true, false).run(context -> {
            assertNull(context.getStartupFailure());
            var failure = assertThrows(AssertionError.class, () -> context.publishEvent(new GetterOnly("secret")));
            assertTrue(failure.getMessage().startsWith("TL0070"));
            assertEquals(List.of(failure), context.getBean(ByValueRecorder.class).finish());
        });
    }

    @Test
    void ac_evt_05_all_internal_publication_fails_with_path_and_records_a_caught_violation() {
        runner("internal", true).run(context -> {
            assertNull(context.getStartupFailure());
            var delivered = new AtomicReference<>();
            context.getSourceApplicationContext().addApplicationListener(event -> {
                if (event instanceof PayloadApplicationEvent<?> payload) { delivered.set(payload.getPayload()); }
            });
            var failure = assertThrows(AssertionError.class, () -> context.publishEvent(new GetterOnly("secret")));
            assertTrue(failure.getMessage().startsWith("TL0070"));
            assertTrue(failure.getMessage().contains("publisher"));
            assertTrue(failure.getMessage().contains(GetterOnly.class.getName()));
            assertTrue(failure.getMessage().contains("$.name"), failure.getMessage());
            assertFalse(failure.getMessage().contains("secret"));
            assertNull(delivered.get());
            assertEquals(List.of(failure), context.getBean(ByValueRecorder.class).finish());
        });
    }

    @Test
    void ac_evt_05_record_retains_its_value_and_delivery_is_unchanged() {
        runner("internal", true).run(context -> {
            assertNull(context.getStartupFailure());
            var delivered = new AtomicReference<>();
            context.getSourceApplicationContext().addApplicationListener(event -> {
                if (event instanceof PayloadApplicationEvent<?> payload) { delivered.set(payload.getPayload()); }
            });
            Created value = new Created("order");
            context.publishEvent(value);
            assertEquals(value, delivered.get());
            assertSame(value, delivered.get());
            assertTrue(context.getBean(ByValueRecorder.class).finish().isEmpty());
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_evt_05_warn_logs_once_per_type_and_path_and_delivers_original_without_value(boolean direct) {
        Logger logger = (Logger) LoggerFactory.getLogger(ByValueRecorder.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        var previousLevel = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.WARN); // another test's logging.level.root must not hide the warning
        try {
            runner("internal", true).withPropertyValues("topolith.test.parity=warn").run(context -> {
                assertNull(context.getStartupFailure());
                var delivered = new AtomicReference<>();
                context.getSourceApplicationContext().addApplicationListener(event -> {
                    if (event instanceof PayloadApplicationEvent<?> payload) { delivered.set(payload.getPayload()); }
                    else if (event instanceof BrokenApplicationEvent) { delivered.set(event); }
                });
                Object value = direct ? new BrokenApplicationEvent("secret") : new GetterOnly("secret");
                context.publishEvent(value);
                context.publishEvent(value);
                assertSame(value, delivered.get());
                var other = new WriteFailure();
                context.publishEvent(other);
                context.publishEvent(other);
                assertSame(other, delivered.get());
                assertTrue(context.getBean(ByValueRecorder.class).finish().isEmpty());
            });
            var messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertEquals(2, messages.size());
            assertTrue(messages.getFirst().contains("TL0045"));
            assertTrue(messages.getFirst().contains("$.name"));
            Class<?> type = direct ? BrokenApplicationEvent.class : GetterOnly.class;
            assertTrue(messages.getFirst().contains(type.getName()));
            assertTrue(messages.get(1).contains(WriteFailure.class.getName()));
            assertTrue(messages.stream().allMatch(message -> message.contains("TL0045")
                    && message.contains("$.name") && !message.contains("secret")));
        } finally {
            logger.detachAppender(appender); logger.setLevel(previousLevel);
            appender.stop();
        }
    }

    @Test
    void ac_evt_06_none_publisher_needs_no_mapper_and_leaves_no_publication_check() {
        runner("none", false).run(context -> {
            assertNull(context.getStartupFailure());
            context.publishEvent(new GetterOnly("secret"));
            context.publishEvent(new BrokenApplicationEvent("secret"));
            assertTrue(context.getBean(ByValueRecorder.class).finish().isEmpty());
        });
    }

    @Test
    void ac_evt_05_internal_publisher_without_host_mapper_fails_context_load() {
        runner("internal", false).run(context -> {
            assertInstanceOf(IllegalStateException.class, context.getStartupFailure());
            assertTrue(context.getStartupFailure().getMessage().contains("JsonMapper"));
        });
    }
    @Test
    void ac_evt_05_write_and_read_failures_report_only_the_json_path() {
        runner("internal", true).run(context -> {
            assertNull(context.getStartupFailure());
            for (Object value : List.of(new WriteFailure(), new ReadFailure())) {
                var failure = assertThrows(AssertionError.class, () -> context.publishEvent(value));
                assertTrue(failure.getMessage().startsWith("TL0070"));
                assertTrue(failure.getMessage().contains("$.name"), failure.getMessage());
                assertFalse(failure.getMessage().contains("secret"));
                assertNull(failure.getCause());
            }
            assertEquals(2, context.getBean(ByValueRecorder.class).finish().size());
        });
    }

    @Test
    void ac_evt_05_payloads_absent_from_publishes_are_not_checked() {
        runner("internal", true).run(context -> {
            assertNull(context.getStartupFailure());
            assertDoesNotThrow(() -> context.publishEvent(new Object()));
            assertDoesNotThrow(() -> context.publishEvent(new ApplicationEvent("unlisted") { }));
            assertTrue(context.getBean(ByValueRecorder.class).finish().isEmpty());
        });
    }

    public static class Mutable {
        public String name;
        public Mutable() { }
        Mutable(String name) { this.name = name; }
    }

    @Test
    void ac_evt_32_inbound_copy_skips_the_publication_check() {
        runner("internal", true).run(context -> {
            var inbound = new io.github.rey5137.topolith.spring.boot.internal.InboundEvent<>(this,
                    new GetterOnly("inbound"), "listener");
            assertDoesNotThrow(() -> context.publishEvent(inbound));
            assertTrue(context.getBean(ByValueRecorder.class).finish().isEmpty());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_evt_15_values_are_copied_per_listener_and_original_mutation_is_plain_assertion(String mode) {
        runner(mode, true).run(context -> {
            var original = new Mutable("published");
            var event = new PayloadApplicationEvent<>(this, original);
            context.publishEvent(event);
            var policy = context.getBean(io.github.rey5137.topolith.spring.boot.internal.EventValuePolicy.class);
            var first = (Mutable) policy.copy(event, original);
            var second = (Mutable) policy.copy(event, original);
            assertNotSame(original, first);
            assertNotSame(first, second);
            first.name = "listener changed";
            assertEquals("published", second.name);
            original.name = "publisher changed";
            var violations = context.getBean(ByValueRecorder.class).finish();
            assertEquals(1, violations.size());
            assertTrue(violations.getFirst().getMessage().contains("$.name"));
            assertFalse(violations.getFirst().getMessage().contains("TL0070"));
            assertFalse(violations.getFirst().getMessage().contains("publisher changed"));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_evt_15_post_publish_mutation_warns_tl0045_without_a_tl0070_failure(String mode) {
        Logger logger = (Logger) LoggerFactory.getLogger(ByValueRecorder.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        var previousLevel = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.WARN); // another test's logging.level.root must not hide the warning
        try {
            runner(mode, true).withPropertyValues("topolith.test.parity=warn").run(context -> {
                var original = new Mutable("published");
                context.publishEvent(original);
                original.name = "private change";
                assertTrue(context.getBean(ByValueRecorder.class).finish().isEmpty());
                assertEquals(1, appender.list.size());
                String message = appender.list.getFirst().getFormattedMessage();
                assertTrue(message.startsWith("TL0045"));
                assertTrue(message.contains("$.name"));
                assertFalse(message.contains("private change"));
                assertFalse(message.contains("TL0070"));
            });
        } finally { logger.detachAppender(appender); logger.setLevel(previousLevel); appender.stop(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_evt_15_post_publish_mutation_records_a_plain_assertion_in_both_placements(String mode) {
        runner(mode, true).run(context -> {
            var original = new Mutable("published");
            context.publishEvent(original);
            original.name = "private change";
            var violations = context.getBean(ByValueRecorder.class).finish();
            assertEquals(1, violations.size());
            assertEquals(AssertionError.class, violations.getFirst().getClass());
            assertTrue(violations.getFirst().getMessage().contains("$.name"));
            assertFalse(violations.getFirst().getMessage().contains("TL0070"));
            assertFalse(violations.getFirst().getMessage().contains("private change"));
        });
    }

}
