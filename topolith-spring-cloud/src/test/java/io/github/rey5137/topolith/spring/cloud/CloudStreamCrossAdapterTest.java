package io.github.rey5137.topolith.spring.cloud;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import io.github.rey5137.topolith.spring.boot.CloudStreamHost;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderConfirmed;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.testcontainers.junit.jupiter.Testcontainers;

import static io.github.rey5137.topolith.spring.boot.CloudStreamHost.TYPE;
import static org.assertj.core.api.Assertions.assertThat;

/** D-200, D-205: the native adapters and the Cloud Stream adapters deliver to each other on both broker families. */
@Testcontainers
@Timeout(240)
@Tag("cloud-stream")
class CloudStreamCrossAdapterTest extends CloudStreamTransportHosts {
    // ---- RabbitMQ ----

    @Test void ac_evt_39_amqp_native_publisher_reaches_cloud_stream_listener_whichever_declared_the_exchange_first()
            throws Exception {
        for (boolean nativeFirst : new boolean[] {false, true}) {
            String destination = "orders-" + UUID.randomUUID();
            var received = new LinkedBlockingQueue<Envelope>();
            nativeAmqp(nativeTransport -> cloudStreamAmqp(streamTransport -> {
                if (nativeFirst) {
                    // Nothing is bound yet, so the broker drops this one; it only declares the exchange.
                    nativeTransport.send(destination, envelope("declare")).toCompletableFuture()
                            .get(10, TimeUnit.SECONDS);
                }
                try (var handle = streamTransport.subscribe(Map.of(subscription(destination), received::add))) {
                    nativeTransport.send(destination, envelope("native")).toCompletableFuture()
                            .get(10, TimeUnit.SECONDS);
                    assertThat(received.poll(15, TimeUnit.SECONDS)).isEqualTo(envelope("native"));
                }
            }));
        }
    }

    @Test void ac_evt_39_amqp_cloud_stream_publisher_reaches_native_listener_whichever_declared_the_exchange_first()
            throws Exception {
        for (boolean streamFirst : new boolean[] {false, true}) {
            String destination = "orders-" + UUID.randomUUID();
            var received = new LinkedBlockingQueue<Envelope>();
            nativeAmqp(nativeTransport -> cloudStreamAmqp(streamTransport -> {
                var output = (TopolithStreamAutoConfiguration.StreamTransport) streamTransport;
                if (streamFirst) { output.prepareOutputs(List.of(destination)); }
                try (var handle = nativeTransport.subscribe(Map.of(subscription(destination), received::add))) {
                    output.prepareOutputs(List.of(destination));
                    output.send(destination, envelope("stream")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                    assertThat(received.poll(15, TimeUnit.SECONDS)).isEqualTo(envelope("stream"));
                }
            }));
        }
    }

    @Test void ac_evt_39_amqp_native_and_cloud_stream_listeners_of_one_subscription_share_one_queue()
            throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        var nativeReceived = new LinkedBlockingQueue<Envelope>();
        var streamReceived = new LinkedBlockingQueue<Envelope>();
        nativeAmqp(nativeTransport -> cloudStreamAmqp(streamTransport -> {
            try (var nativeHandle = nativeTransport.subscribe(Map.of(subscription(destination), nativeReceived::add));
                    var streamHandle = streamTransport.subscribe(
                            Map.of(subscription(destination), streamReceived::add))) {
                var queue = destination + "." + HOST + ".user";
                var broker = new RabbitAdmin(connection);
                await(() -> broker.getQueueInfo(queue).getConsumerCount() == 2);
                for (int id = 0; id < 20; id++) {
                    nativeTransport.send(destination, envelope(Integer.toString(id))).toCompletableFuture()
                            .get(10, TimeUnit.SECONDS);
                }
                await(() -> nativeReceived.size() + streamReceived.size() >= 20);
                Thread.sleep(500);
                // Competing consumers of one queue: every event exactly once, none duplicated across adapters.
                var all = new java.util.ArrayList<>(nativeReceived);
                all.addAll(streamReceived);
                assertThat(all).containsExactlyInAnyOrderElementsOf(envelopes(20));
                assertThat(java.util.stream.Stream.of(RABBIT.execInContainer("rabbitmqctl", "list_queues", "name",
                        "--quiet").getStdout().split("\n")).filter(line -> line.contains(destination)).toList())
                        .containsExactly(queue);
            }
        }));
    }

    // ---- Kafka ----

    @Test void ac_evt_39_kafka_native_publisher_reaches_cloud_stream_listener() throws Exception {
        String topic = topic();
        var received = new LinkedBlockingQueue<Envelope>();
        nativeKafka(nativeTransport -> cloudStreamKafka(streamTransport -> {
            try (var handle = streamTransport.subscribe(Map.of(subscription(topic), received::add))) {
                nativeTransport.send(topic, envelope("native")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertThat(received.poll(30, TimeUnit.SECONDS)).isEqualTo(envelope("native"));
            }
        }));
    }

    @Test void ac_evt_39_kafka_cloud_stream_publisher_reaches_native_listener() throws Exception {
        String topic = topic();
        var received = new LinkedBlockingQueue<Envelope>();
        nativeKafka(nativeTransport -> cloudStreamKafka(streamTransport -> {
            try (var handle = nativeTransport.subscribe(Map.of(subscription(topic), received::add))) {
                var output = (TopolithStreamAutoConfiguration.StreamTransport) streamTransport;
                output.prepareOutputs(List.of(topic));
                output.send(topic, envelope("stream")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertThat(received.poll(30, TimeUnit.SECONDS)).isEqualTo(envelope("stream"));
            }
        }));
    }

    @Test void ac_evt_39_kafka_native_and_cloud_stream_listeners_of_one_subscription_share_one_consumer_group()
            throws Exception {
        String topic = topic();
        var nativeReceived = new LinkedBlockingQueue<Envelope>();
        var streamReceived = new LinkedBlockingQueue<Envelope>();
        nativeKafka(nativeTransport -> cloudStreamKafka(streamTransport -> {
            try (var nativeHandle = nativeTransport.subscribe(Map.of(subscription(topic), nativeReceived::add));
                    var streamHandle = streamTransport.subscribe(
                            Map.of(subscription(topic), streamReceived::add))) {
                var group = HOST + ".user";
                await(() -> {
                    try {
                        var description = admin.describeConsumerGroups(List.of(group)).describedGroups()
                                .get(group).get(10, TimeUnit.SECONDS);
                        return description.members().size() == 2;
                    } catch (Exception failure) { return false; }
                });
                for (int id = 0; id < 10; id++) {
                    nativeTransport.send(topic, envelope(Integer.toString(id))).toCompletableFuture()
                            .get(10, TimeUnit.SECONDS);
                }
                await(() -> nativeReceived.size() + streamReceived.size() >= 10);
                Thread.sleep(500);
                var all = new java.util.ArrayList<>(nativeReceived);
                all.addAll(streamReceived);
                assertThat(all).containsExactlyInAnyOrderElementsOf(envelopes(10));
                assertThat(admin.listConsumerGroups().all().get(10, TimeUnit.SECONDS).stream()
                        .filter(listing -> listing.groupId().equals(group))).hasSize(1);
            }
        }));
    }

    /**
     * D-206: Cloud Stream would retry the failed binding in the background (default {@code binding-retry-interval});
     * Topolith fails the listener host instead, within the binder's own provisioning timeouts.
     */
    @Test void ac_evt_39_kafka_cloud_stream_listener_broker_failure_fails_startup_with_tl0077() throws Exception {
        String topic = "orders-" + UUID.randomUUID();
        long started = System.nanoTime();
        CloudStreamHost.kafkaRunner("external", "internal", unreachableKafka(topic)).run(context ->
                assertThat(context).hasFailed().getFailure().hasStackTraceContaining("TL0077")
                        .hasStackTraceContaining("destination=" + topic)
                        .hasStackTraceContaining("cannot bind the event consumer"));
        assertThat(System.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(KAFKA_BOUND_SECONDS));
    }

    /** D-206: an unreachable broker is no startup failure for a publisher; its sends fail and are resubmitted. */
    @Test void ac_evt_39_kafka_cloud_stream_publisher_starts_without_broker_and_its_sends_fail() throws Exception {
        String topic = "orders-" + UUID.randomUUID();
        long started = System.nanoTime();
        CloudStreamHost.kafkaRunner("internal", "none", unreachableKafka(topic)).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(EventTransport.class).send(topic, envelope("down")).toCompletableFuture())
                    .failsWithin(Duration.ofSeconds(KAFKA_BOUND_SECONDS));
        });
        assertThat(System.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(KAFKA_BOUND_SECONDS));
    }

    private static final long KAFKA_BOUND_SECONDS = 60;

    private static String[] unreachableKafka(String topic) {
        return new String[] {"spring.cloud.stream.kafka.binder.brokers=127.0.0.1:1",
                "spring.cloud.stream.kafka.binder.configuration.default.api.timeout.ms=2000",
                "spring.cloud.stream.kafka.binder.configuration.request.timeout.ms=2000",
                "topolith.events.destinations." + TYPE + "=" + topic,
                "topolith.events.destinations." + OrderConfirmed.class.getName() + "=" + topic};
    }

    // ---- hosts ----

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) { Thread.sleep(25); }
        assertThat(condition.getAsBoolean()).as("condition met within 45 seconds").isTrue();
    }
}
