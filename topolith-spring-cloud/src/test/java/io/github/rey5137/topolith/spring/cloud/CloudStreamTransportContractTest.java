package io.github.rey5137.topolith.spring.cloud;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.boot.EventTransport.Subscription;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.cloud.stream.binder.test.OutputDestination;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Timeout(180)
@Tag("cloud-stream")
class CloudStreamTransportContractTest extends CloudStreamTransportHosts {
    @ParameterizedTest
    @EnumSource(Adapter.class)
    void ac_evt_43_send_from_another_thread_during_refresh_is_delivered(Adapter adapter) throws Exception {
        String destination = destination(adapter);
        var event = envelope("early");
        if (adapter == Adapter.STREAM_TEST) {
            publishDuringRefresh(adapter, destination, event);
            return;
        }
        run(adapter, listener -> {
            var received = new LinkedBlockingQueue<Envelope>();
            try (var handle = listener.subscribe(Map.of(subscription(destination), received::add))) {
                publishDuringRefresh(adapter, destination, event);
                assertThat(received.poll(30, TimeUnit.SECONDS)).isEqualTo(event);
            }
        });
    }

    private void publishDuringRefresh(Adapter adapter, String destination, Envelope event) throws Exception {
        var publisher = runner(adapter);
        var send = new StartupSend();
        publisher.withInitializer(context -> {
            var generic = (org.springframework.context.support.GenericApplicationContext) context;
            generic.registerBean(SmartInitializingSingleton.class, () -> () -> {
                assertThat(context.isRunning()).isFalse();
                var transport = context.getBean(EventTransport.class);
                Thread.ofPlatform().start(() -> {
                    send.entering();
                    try { send.observe(transport.send(destination, event)); }
                    catch (Throwable failure) { send.result.completeExceptionally(failure); }
                });
                send.holdRefresh();
            });
        }).run(context -> {
            assertThat(context).hasNotFailed();
            send.result.get(45, TimeUnit.SECONDS);
            if (adapter == Adapter.STREAM_TEST) {
                var message = context.getBean(OutputDestination.class).receive(5000, destination);
                assertThat(message).isNotNull();
                assertThat(new String((byte[]) message.getPayload(), StandardCharsets.UTF_8))
                        .isEqualTo(event.payload());
            }
        });
    }

    @ParameterizedTest
    @EnumSource(value = Adapter.class, mode = EnumSource.Mode.EXCLUDE, names = "STREAM_TEST")
    void ac_evt_43_empty_listener_restarts_with_every_event_published_while_down(Adapter adapter) throws Exception {
        String destination = destination(adapter);
        var subscription = subscription(destination);
        var received = new LinkedBlockingQueue<Envelope>();
        run(adapter, listener -> {
            try (var handle = listener.subscribe(Map.of(subscription, received::add))) {
                if (adapter == Adapter.KAFKA || adapter == Adapter.STREAM_KAFKA) {
                    awaitAssignment(subscription, adapter == Adapter.KAFKA);
                }
                assertThat(received).isEmpty();
            }
        });
        var events = envelopes(4);
        run(adapter, publisher -> {
            for (var event : events) {
                publisher.send(destination, event).toCompletableFuture().get(30, TimeUnit.SECONDS);
            }
        });
        assertThat(received).isEmpty();
        assertBacklog(adapter, subscription, events);
        if (adapter == Adapter.STREAM_KAFKA) {
            // A committed position from the first assignment would hide the binder's new-group reset policy.
            assertBacklog(adapter, new Subscription(subscription.eventType(), destination, "user", "fresh"), events);
        }
    }

    private void awaitAssignment(Subscription subscription, boolean requireCommit) throws Exception {
        var group = subscription.consumerGroup();
        var partition = new TopicPartition(subscription.destination(), 0);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        boolean assigned = false;
        while (!assigned && System.nanoTime() < deadline) {
            try {
                var description = admin.describeConsumerGroups(List.of(group)).describedGroups()
                        .get(group).get(10, TimeUnit.SECONDS);
                assigned = description.members().stream()
                        .anyMatch(member -> member.assignment().topicPartitions().contains(partition));
            } catch (ExecutionException failure) {
                if (!(failure.getCause() instanceof GroupIdNotFoundException)) { throw failure; }
            }
            if (!assigned) { Thread.sleep(100); }
        }
        assertThat(assigned).as("assignment of %s to %s", partition, group).isTrue();
        if (!requireCommit) { return; }
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            var offset = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS).get(partition);
            if (offset != null) {
                assertThat(offset.offset()).as("starting offset for %s", partition).isZero();
                return;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No starting offset committed for " + partition + " by " + group);
    }

    private void assertBacklog(Adapter adapter, Subscription subscription, java.util.List<Envelope> events)
            throws Exception {
        run(adapter, listener -> {
            var received = new LinkedBlockingQueue<Envelope>();
            try (var handle = listener.subscribe(Map.of(subscription, received::add))) {
                var actual = new ArrayList<Envelope>();
                for (int i = 0; i < events.size(); i++) {
                    var event = received.poll(30, TimeUnit.SECONDS);
                    assertThat(event).as("event %s for %s", i, subscription).isNotNull();
                    actual.add(event);
                }
                assertThat(actual).containsExactlyInAnyOrderElementsOf(events);
            }
        });
    }

    private String destination(Adapter adapter) throws Exception {
        return switch (adapter) {
            case KAFKA, STREAM_KAFKA -> topic();
            default -> "orders-" + UUID.randomUUID();
        };
    }
}
