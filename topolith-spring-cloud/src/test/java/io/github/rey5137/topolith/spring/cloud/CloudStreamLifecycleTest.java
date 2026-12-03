package io.github.rey5137.topolith.spring.cloud;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EnvelopeHeaders;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.function.context.FunctionRegistration;
import org.springframework.cloud.function.context.FunctionRegistry;
import org.springframework.cloud.stream.binder.Binder;
import org.springframework.cloud.stream.binder.BinderWrapper;
import org.springframework.cloud.stream.binder.test.TestChannelBinder;
import org.springframework.cloud.stream.config.BinderProperties;
import org.springframework.cloud.stream.config.BindingProperties;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.support.MessageBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("cloud-stream")
class CloudStreamLifecycleTest {
    private static final String TYPE = "payment.api.OrderPlaced";
    private static final EventTransport.Envelope ENVELOPE =
            new EventTransport.Envelope(TYPE, "payment", "{\"id\":\"one\"}", Map.of());

    @Test void ac_evt_36_closing_a_retrying_subscription_wakes_backoff_and_fails_delivery() throws Exception {
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            var attempted = new CountDownLatch(1);
            var failing = new AtomicBoolean(true);
            var attempts = new AtomicInteger();
            var handle = fixture.subscribe(TYPE, envelope -> {
                attempts.incrementAndGet();
                attempted.countDown();
                if (failing.get()) { throw new IllegalStateException("transaction rolled back"); }
            });
            var delivery = CompletableFuture.runAsync(() -> fixture.consumer.get().accept(message()));
            try {
                assertThat(attempted.await(2, TimeUnit.SECONDS)).isTrue();
                handle.close();
                handle.close();
                assertThatThrownBy(() -> delivery.get(500, TimeUnit.MILLISECONDS))
                        .hasCauseInstanceOf(IllegalStateException.class).hasMessageContaining("subscription closed");
                int stopped = attempts.get();
                assertThatThrownBy(() -> fixture.consumer.get().accept(message()))
                        .isInstanceOf(IllegalStateException.class).hasMessage("Event subscription closed");
                assertThat(attempts).hasValue(stopped);
                verify(fixture.bindings).unbindConsumers(anyString());
            } finally { failing.set(false); handle.close(); }
        }
    }

    @Test void ac_evt_36_close_racing_dispatch_fails_instead_of_skipping() throws Exception {
        assertCloseRace(true);
    }

    @Test void ac_evt_36_close_racing_callback_completion_fails_instead_of_acknowledging() throws Exception {
        assertCloseRace(false);
    }

    private static void assertCloseRace(boolean beforeLookup) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            var callbacks = new AtomicInteger();
            var handle = fixture.subscribe(java.util.Map.of(TYPE, envelope -> {
                callbacks.incrementAndGet();
                if (!beforeLookup) { block(entered, release); }
            }, "payment.api.Other", envelope -> { }));
            Message<String> incoming = message();
            if (beforeLookup) {
                incoming = mock(Message.class);
                when(incoming.getPayload()).thenReturn(ENVELOPE.payload());
                when(incoming.getHeaders()).thenAnswer(call -> {
                    block(entered, release);
                    return message().getHeaders();
                });
            }
            var captured = incoming;
            var delivery = CompletableFuture.runAsync(() -> fixture.consumer.get().accept(captured));
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                handle.close();
                verify(fixture.bindings).unbindConsumers(anyString());
                var replacements = new AtomicInteger();
                var replacement = fixture.subscribe(TYPE, envelope -> replacements.incrementAndGet());
                assertThatThrownBy(() -> fixture.subscribe(TYPE, envelope -> { }))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("Duplicate event subscription");
                release.countDown();
                assertThatThrownBy(() -> delivery.get(1, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(IllegalStateException.class).hasMessageContaining("subscription closed");
                assertThat(callbacks).hasValue(beforeLookup ? 0 : 1);
                handle.close();
                fixture.consumer.get().accept(message());
                assertThat(replacements).hasValue(1);
                replacement.close();
                replacement.close();
            } finally { release.countDown(); handle.close(); }
        }
    }

    @Test void ac_evt_36_missing_or_blank_required_type_is_rejected_and_valid_unsubscribed_type_is_skipped()
            throws Exception {
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            var callbacks = new AtomicInteger();
            fixture.subscribe(TYPE, envelope -> callbacks.incrementAndGet());
            var consumer = fixture.consumer.get();
            assertThatThrownBy(() -> consumer.accept(MessageBuilder.withPayload(ENVELOPE.payload())
                    .setHeader("topolith-publisher-module", "payment").build()))
                    .isInstanceOf(NullPointerException.class).hasMessage("topolith-event-type");
            assertThatThrownBy(() -> consumer.accept(MessageBuilder.fromMessage(message())
                    .setHeader("topolith-event-type", " ").build()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("Blank topolith-event-type");
            consumer.accept(MessageBuilder.fromMessage(message())
                    .setHeader("topolith-event-type", "payment.api.Unsubscribed").build());
            assertThat(callbacks).hasValue(0);
            consumer.accept(message());
            assertThat(callbacks).hasValue(1);
        }
    }

    @Test void ac_evt_36_destination_binder_selection_is_shared_by_both_binding_directions() throws Exception {
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            fixture.properties.setDefaultBinder("primary");
            fixture.properties.getBinders().put("primary", new BinderProperties());
            fixture.properties.getBinders().put("secondary", new BinderProperties());
            var destination = new BindingProperties();
            destination.setBinder("secondary");
            fixture.properties.getBindings().put("orders", destination);
            var primary = mock(Binder.class);
            var secondary = mock(TestChannelBinder.class);
            var selected = new java.util.concurrent.CopyOnWriteArrayList<String>();
            when(fixture.bindings.createBinderWrapper(isNull(), anyString(), eq(MessageChannel.class)))
                    .thenAnswer(call -> {
                        String name = call.getArgument(1);
                        String binder = fixture.properties.getBinder(name);
                        selected.add(binder);
                        return new BinderWrapper("secondary".equals(binder) ? secondary : primary, name, name);
                    });
            fixture.subscribe(TYPE, envelope -> { });
            fixture.transport.prepareOutputs(java.util.List.of("orders"));
            fixture.transport.send("orders", ENVELOPE).toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertThat(selected).containsExactly("secondary", "secondary");
            assertThat(fixture.properties.getBindings().values().stream()
                    .filter(binding -> "host.user".equals(binding.getGroup())))
                    .singleElement().satisfies(binding -> assertThat(binding.getBinder()).isEqualTo("secondary"));
        }
    }

    @Test void ac_evt_28_outputs_are_bound_before_send_and_duplicate_preparation_does_not_rebind() throws Exception {
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            var publishingThread = Thread.currentThread();
            fixture.transport.prepareOutputs(java.util.List.of("orders"));
            fixture.transport.prepareOutputs(java.util.List.of("orders"));
            var binding = TopolithStreamAutoConfiguration.StreamTransport.outputBinding("orders");
            verify(fixture.bindings).bindProducer(any(), eq(binding));
            verify(fixture.bridge, never()).send(anyString(), any());
            when(fixture.bridge.send(anyString(), any())).thenAnswer(call -> {
                assertThat(Thread.currentThread()).isSameAs(publishingThread);
                return true;
            });
            assertThat(fixture.transport.send("orders", ENVELOPE).toCompletableFuture()).isCompleted();
            verify(fixture.bindings).bindProducer(any(), eq(binding));
        }
    }

    @Test void ac_evt_28_failed_output_preparation_removes_channels_and_allows_retry() {
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            var binding = TopolithStreamAutoConfiguration.StreamTransport.outputBinding("orders");
            org.mockito.Mockito.doThrow(new IllegalStateException("binding rejected"))
                    .when(fixture.bindings).bindProducer(any(), eq(binding));
            assertThatThrownBy(() -> fixture.transport.prepareOutputs(java.util.List.of("orders")))
                    .isInstanceOf(IllegalStateException.class).hasMessage("binding rejected");
            assertThat(fixture.properties.getBindings()).isEmpty();
            assertThat(fixture.beans.containsSingleton(binding)).isFalse();
            org.mockito.Mockito.doReturn(null).when(fixture.bindings).bindProducer(any(), eq(binding));
            fixture.transport.prepareOutputs(java.util.List.of("orders"));
            assertThat(fixture.beans.containsSingleton(binding)).isTrue();
            verify(fixture.bindings, org.mockito.Mockito.times(2)).bindProducer(any(), eq(binding));
        }
    }

    @Test void ac_evt_28_first_send_prepares_the_output_and_repeated_sends_reuse_it() {
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            assertThat(fixture.transport.send("orders", ENVELOPE).toCompletableFuture()).isCompleted();
            assertThat(fixture.transport.send("orders", ENVELOPE).toCompletableFuture()).isCompleted();
            verify(fixture.bindings).bindProducer(any(),
                    eq(TopolithStreamAutoConfiguration.StreamTransport.outputBinding("orders")));
        }
    }

    @Test void ac_evt_28_send_after_close_fails_immediately_without_reaching_the_binder() {
        try (var fixture = new Fixture(Duration.ofSeconds(5))) {
            fixture.transport.prepareOutputs(java.util.List.of("orders"));
            fixture.transport.destroy();
            fixture.transport.destroy();
            assertThat(fixture.beans.containsSingleton(
                    TopolithStreamAutoConfiguration.StreamTransport.outputBinding("orders"))).isFalse();
            var result = fixture.transport.send("orders", ENVELOPE).toCompletableFuture();
            assertThat(result).isCompletedExceptionally();
            assertThatThrownBy(result::join).hasCauseInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("transport closed");
            verify(fixture.bridge, never()).send(anyString(), any());
        }
    }

    private static Message<String> message() {
        return MessageBuilder.withPayload(ENVELOPE.payload()).copyHeaders(EnvelopeHeaders.encode(ENVELOPE)).build();
    }

    private static void block(CountDownLatch entered, CountDownLatch release) {
        entered.countDown();
        try {
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test operation was not released");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final org.springframework.beans.factory.support.DefaultListableBeanFactory beans =
                new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        final StreamBridge bridge = mock(StreamBridge.class);
        final org.springframework.cloud.stream.binding.BindingService bindings = StreamBinderPolicyTest.testBindings();
        final BindingServiceProperties properties = new BindingServiceProperties();
        final AtomicReference<Consumer<Message<String>>> consumer = new AtomicReference<>();
        final TopolithStreamAutoConfiguration.StreamTransport transport;

        @SuppressWarnings("unchecked")
        Fixture(Duration timeout) {
            var functions = mock(FunctionRegistry.class);
            doAnswer(call -> {
                FunctionRegistration<Consumer<Message<String>>> registration = call.getArgument(0);
                consumer.set(registration.getTarget());
                return null;
            }).when(functions).register(any());
            doAnswer(call -> consumer.get()).when(functions).lookup(eq(Consumer.class), anyString());
            when(bridge.send(anyString(), any())).thenReturn(true);
            transport = new TopolithStreamAutoConfiguration.StreamTransport(bridge, bindings, properties, functions,
                    timeout, beans);
        }

        AutoCloseable subscribe(String type, Consumer<EventTransport.Envelope> callback) {
            return subscribe(java.util.Map.of(type, callback));
        }

        AutoCloseable subscribe(java.util.Map<String, Consumer<EventTransport.Envelope>> callbacks) {
            var batch = new java.util.LinkedHashMap<EventTransport.Subscription, Consumer<EventTransport.Envelope>>();
            callbacks.forEach((type, callback) ->
                    batch.put(new EventTransport.Subscription(type, "orders", "user", "host"), callback));
            return transport.subscribe(batch);
        }

        @Override public void close() { transport.destroy(); }
    }
}
