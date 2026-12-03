package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.support.GenericApplicationContext;

import static org.junit.jupiter.api.Assertions.*;

class EventTransportTest {
    static final String EVENT = "fixture.publisher.api.Created";

    static EventTopology events(String publisher, String listener) {
        var from = ModuleDescriptor.builder("publisher").packageName("fixture.publisher")
                .apiPackages(List.of("fixture.publisher.api")).publishes(Set.of(EVENT)).apiVersion("1.0.0").build();
        var to = ModuleDescriptor.builder("listener").packageName("fixture.listener")
                .apiPackages(List.of("fixture.listener.api")).optional(List.of("publisher"))
                .listens(Set.of(EVENT)).apiVersion("1.0.0").build();
        var topology = Topology.resolve(List.of(from, to), List.of(),
                Map.of("publisher", publisher, "listener", listener), null);
        return new EventTopology(topology, Map.of(EVENT, "publisher"), Map.of("listener", Set.of(EVENT)));
    }

    static ApplicationContextRunner runner(String publisher, String listener) {
        return new ApplicationContextRunner().withPropertyValues("spring.application.name=events-test")
                .withBean(tools.jackson.databind.json.JsonMapper.class, tools.jackson.databind.json.JsonMapper::new)
                .withBean(org.springframework.transaction.PlatformTransactionManager.class, Manager::new)
                .withInitializer(context -> ((GenericApplicationContext) context)
                        .registerBean(EventTransportRuntime.class, () -> new EventTransportRuntime(
                                context.getBeanFactory(), context.getEnvironment(), events(publisher, listener))));
    }

    @Test
    void ac_evt_18_spi_carries_immutable_serialized_values_and_subscription_identity() throws Exception {
        assertTrue(EventTransport.class.isAnnotationPresent(Incubating.class));
        assertTrue(EventTransport.Envelope.class.isAnnotationPresent(Incubating.class));
        assertTrue(EventTransport.Subscription.class.isAnnotationPresent(Incubating.class));
        Map<String, String> headers = new HashMap<>(Map.of("Topolith-Mdc-trace", "a%20b"));
        var envelope = new EventTransport.Envelope(EVENT, "publisher", "{\"id\":1}", headers);
        headers.clear();
        assertEquals("a%20b", envelope.headers().get("Topolith-Mdc-trace"));
        assertThrows(UnsupportedOperationException.class, () -> envelope.headers().clear());
        assertThrows(NullPointerException.class, () -> new EventTransport.Envelope(EVENT, "publisher", null, Map.of()));
        var transport = new RecordingTransport();
        var subscription = new EventTransport.Subscription(EVENT, EVENT, "listener", "host");
        assertEquals("host.listener", subscription.consumerGroup());
        List<EventTransport.Envelope> received = new ArrayList<>();
        try (var ignored = transport.subscribe(Map.of(subscription, received::add))) {
            transport.send(EVENT, envelope).toCompletableFuture().get();
        }
        assertEquals(List.of(envelope), received);
        assertSame(envelope, received.get(0));
    }

    @Test
    void ac_evt_19_a_sole_transport_is_selected() {
        var selected = new RecordingTransport();
        runner("internal", "loopback").withBean("only", EventTransport.class, () -> selected).run(context -> {
            assertNull(context.getStartupFailure());
            assertSame(selected, context.getBean(EventTransportRuntime.class).transport());
            assertEquals(1, selected.capabilityReads);
            assertEquals(1, selected.subscribes);
        });
    }

    @Test
    void ac_evt_19_multiple_transports_require_explicit_selection_with_tl0073() {
        runner("internal", "internal").withBean("first", EventTransport.class, RecordingTransport::new)
                .withBean("second", EventTransport.class, RecordingTransport::new).run(context -> {
                    var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
                    assertTrue(failure.getMessage().contains("TL0073"));
                    assertTrue(failure.getMessage().contains("first"));
                    assertTrue(failure.getMessage().contains("second"));
                    assertTrue(failure.getMessage().contains("topolith.events.transport"));
                });
    }

    @Test
    void ac_evt_19_explicit_selection_uses_only_the_named_transport() {
        var first = new RecordingTransport();
        var second = new RecordingTransport();
        runner("loopback", "internal").withBean("first", EventTransport.class, () -> first)
                .withBean("second", EventTransport.class, () -> second)
                .withPropertyValues("topolith.events.transport=second").run(context -> {
                    assertNull(context.getStartupFailure());
                    assertSame(second, context.getBean(EventTransportRuntime.class).transport());
                    assertEquals(0, first.capabilityReads);
                    assertEquals(1, second.capabilityReads);
                });
    }

    @Test
    void ac_evt_19_unknown_selection_names_the_property_and_available_candidates() {
        runner("internal", "loopback").withBean("available", EventTransport.class, RecordingTransport::new)
                .withPropertyValues("topolith.events.transport=missing").run(context -> {
                    var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
                    assertTrue(failure.getMessage().contains("TL0073"));
                    assertTrue(failure.getMessage().contains("topolith.events.transport"));
                    assertTrue(failure.getMessage().contains("available"));
                    assertTrue(failure.getMessage().contains("missing"));
                });
    }

    @ParameterizedTest
    @CsvSource({"internal,external", "external,internal", "internal,loopback", "loopback,internal",
            "loopback,loopback", "external,loopback", "loopback,external"})
    void ac_evt_20_missing_transport_fails_either_side_with_tl0072(String publisher, String listener) {
        runner(publisher, listener).run(context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertTrue(failure.getMessage().contains("TL0072"));
            assertTrue(failure.getMessage().contains("publisher"));
            assertTrue(failure.getMessage().contains("listener"));
            assertTrue(failure.getMessage().contains("transport"));
        });
    }

    @Test
    void ac_evt_33_missing_inbound_fails_before_subscribe_with_tl0077() {
        var transport = new RecordingTransport() {
            @Override public boolean supportsInbound() { capabilityReads++; return false; }
        };
        runner("external", "internal").withBean(EventTransport.class, () -> transport).run(context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertTrue(failure.getMessage().contains("TL0077"));
            assertTrue(failure.getMessage().contains("publisher"));
            assertTrue(failure.getMessage().contains("listener"));
            assertTrue(failure.getMessage().contains("inbound"));
            assertEquals(1, transport.capabilityReads);
            assertEquals(0, transport.subscribes);
        });
    }

    @Test
    void ac_evt_33_blank_application_name_fails_with_tl0079() {
        runner("loopback", "internal").withBean(EventTransport.class, RecordingTransport::new)
                .withPropertyValues("spring.application.name= ").run(context -> {
                    var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
                    assertTrue(failure.getMessage().contains("TL0079"));
                    assertTrue(failure.getMessage().contains("listener"));
                    assertTrue(failure.getMessage().contains("spring.application.name"));
                });
    }

    @ParameterizedTest
    @CsvSource({"none,loopback", "loopback,none", "none,external", "external,none", "none,none",
            "internal,internal"})
    void ac_evt_14_ac_evt_23_none_has_no_subscription_destination_or_transport_requirement(
            String publisher, String listener) {
        runner(publisher, listener).withPropertyValues("spring.application.name=").run(context -> {
            assertNull(context.getStartupFailure());
            var runtime = context.getBean(EventTransportRuntime.class);
            assertNull(runtime.transport());
            assertTrue(runtime.events().crossings().isEmpty());
            assertTrue(runtime.subscriptions().isEmpty());
        });
    }

    static class TestTransport extends RecordingTransport
            implements io.github.rey5137.topolith.spring.boot.internal.TestEventTransport {
        boolean testContext;
        @Override public boolean inTestContext() { return testContext; }
    }

    @ParameterizedTest
    @CsvSource({"false,internal,loopback", "true,internal,external", "true,external,internal",
            "true,external,loopback", "true,loopback,external"})
    void ac_evt_21_test_transport_requires_test_context_and_no_external_crossing(
            boolean testContext, String publisher, String listener) {
        var transport = new TestTransport();
        transport.testContext = testContext;
        runner(publisher, listener).withBean(EventTransport.class, () -> transport).run(context -> {
            var failure = assertInstanceOf(TopolithException.class, context.getStartupFailure());
            assertTrue(failure.getMessage().contains("TL0076"));
            assertEquals(0, transport.subscribes);
        });
    }

    @Test
    void ac_evt_23_none_crossing_does_not_require_inbound_or_reject_an_external_peer() {
        var transport = new TestTransport();
        transport.testContext = true;
        runner("external", "none").withBean(EventTransport.class, () -> transport)
                .withPropertyValues("spring.application.name=").run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(0, transport.subscribes);
                    assertEquals(0, transport.capabilityReads);
                });
    }

    @Test
    void ac_evt_14_ac_evt_23_none_needs_no_mapper_transaction_manager_context_or_transport() {
        new ApplicationContextRunner().withInitializer(context -> ((GenericApplicationContext) context)
                .registerBean(EventTransportRuntime.class, () -> new EventTransportRuntime(context.getBeanFactory(),
                        context.getEnvironment(), events("none", "loopback")))).run(context -> {
                            assertNull(context.getStartupFailure());
                            assertTrue(context.getBean(EventTransportRuntime.class).subscriptions().isEmpty());
                            assertTrue(context.getBeansOfType(EventTransport.class).isEmpty());
                            assertTrue(context.getBeansOfType(EventInbound.class).isEmpty());
                        });
    }

    @Test
    void ac_evt_18_subscriptions_use_recorded_api_publishes_and_local_module_listens() throws Exception {
        var publisher = ModuleDescriptor.builder("publisher").packageName("fixture.publisher")
                .apiPackages(List.of("fixture.publisher.api")).apiVersion("1.0.0").publishes(Set.of(EVENT)).build();
        var listener = ModuleDescriptor.builder("listener").packageName("fixture.listener")
                .apiPackages(List.of("fixture.listener.api")).apiVersion("1.0.0").listens(Set.of(EVENT)).build();
        var apiText = new java.io.StringWriter();
        var moduleText = new java.io.StringWriter();
        io.github.rey5137.topolith.core.Descriptors.write(publisher.api(), apiText);
        io.github.rey5137.topolith.core.Descriptors.write(listener, moduleText);
        var recorded = new io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors(
                Map.of("listener.properties", moduleText.toString()),
                Map.of("publisher.properties", apiText.toString()), Map.of(), Map.of());
        var selected = new RecordingTransport();
        new ApplicationContextRunner().withPropertyValues("spring.application.name=recorded")
                .withBean(EventTransport.class, () -> selected)
                .withBean(tools.jackson.databind.json.JsonMapper.class, tools.jackson.databind.json.JsonMapper::new)
                .withBean(org.springframework.transaction.PlatformTransactionManager.class, Manager::new)
                .withInitializer(context -> {
                    context.getBeanFactory().registerSingleton(
                            io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors.BEAN_NAME, recorded);
                    ((GenericApplicationContext) context).registerBean(EventTransportRuntime.class,
                            () -> new EventTransportRuntime(context.getBeanFactory(), context.getEnvironment(),
                                    events("external", "loopback").topology()));
                }).run(context -> {
                    if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
                    assertNull(context.getStartupFailure());
                    assertEquals(List.of(new EventTransport.Subscription(EVENT, EVENT, "listener", "recorded")),
                            context.getBean(EventTransportRuntime.class).subscriptions());
                    assertEquals(1, selected.subscribes);
                });
    }

    static class Manager extends org.springframework.transaction.support.AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object tx,
                org.springframework.transaction.TransactionDefinition definition) { }
        @Override protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) { }
        @Override protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) { }
    }

    static class RecordingTransport implements EventTransport {
        int capabilityReads;
        int subscribes;
        Consumer<Envelope> inbound;
        @Override public CompletionStage<Void> send(String destination, Envelope envelope) {
            inbound.accept(envelope);
            return CompletableFuture.completedFuture(null);
        }
        @Override public String broker(String destination) { return "kafka"; }
        @Override public boolean supportsInbound() { capabilityReads++; return true; }
        @Override public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
            subscribes++;
            inbound = subscriptions.values().iterator().next();
            return () -> { inbound = null; };
        }
    }
}
