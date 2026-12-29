package io.github.rey5137.topolith.events;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.spring.boot.BrokerInboundHost;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.support.EventExternalizerModuleListener;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import static io.github.rey5137.topolith.events.BrokerTestSupport.await;
import static io.github.rey5137.topolith.events.BrokerTestSupport.subscribe;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@Timeout(120)
class KafkaAdapterTest {
    @Container static final KafkaContainer BROKER = new KafkaContainer("apache/kafka:3.9.1")
            .withStartupTimeout(Duration.ofSeconds(60));
    DefaultKafkaProducerFactory<String, String> producers;
    DefaultKafkaConsumerFactory<String, String> consumers;
    Admin admin;
    EventTransport transport;

    @BeforeEach void connect() {
        producers = new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 10_000));
        consumers = new DefaultKafkaConsumerFactory<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER.getBootstrapServers(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false));
        transport = new TopolithKafkaAutoConfiguration.KafkaTransport(new KafkaTemplate<>(producers), consumers);
        admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER.getBootstrapServers(),
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 10_000,
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000));
        assertThat(transport.supportsInbound()).isTrue();
    }
    @AfterEach void disconnect() {
        if (admin != null) { admin.close(Duration.ofSeconds(5)); }
        if (producers != null) { producers.destroy(); }
    }

    String topic() throws Exception {
        String topic = "orders-" + UUID.randomUUID();
        admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(10, TimeUnit.SECONDS);
        return topic;
    }

    @Test void ac_evt_42_a_new_group_reads_retained_events_without_a_host_reset_policy() throws Exception {
        String destination = topic();
        var subscription = new EventTransport.Subscription("type", destination, "user", "new-" + UUID.randomUUID());
        var retained = new EventTransport.Envelope("type", "payment", "{\"id\":1}", Map.of());
        transport.send(destination, retained).toCompletableFuture().get(10, TimeUnit.SECONDS);
        assertThat(consumers.getConfigurationProperties()).doesNotContainKey(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG);
        var received = new LinkedBlockingQueue<EventTransport.Envelope>();
        try (var ignored = subscribe(transport, subscription, received::add)) {
            assertThat(received.poll(20, TimeUnit.SECONDS)).isEqualTo(retained);
        }
    }

    @Test void ac_evt_42_explicit_latest_skips_old_records_but_commits_before_the_first_delivery() throws Exception {
        consumers.updateConfigs(Map.of(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest"));
        String destination = topic();
        String host = "latest-" + UUID.randomUUID();
        var subscription = new EventTransport.Subscription("type", destination, "user", host);
        var old = new EventTransport.Envelope("type", "payment", "{\"id\":1}", Map.of());
        var offline = new EventTransport.Envelope("type", "payment", "{\"id\":2}", Map.of());
        transport.send(destination, old).toCompletableFuture().get(10, TimeUnit.SECONDS);
        var received = new LinkedBlockingQueue<EventTransport.Envelope>();
        try (var ignored = subscribe(transport, subscription, received::add)) {
            await(() -> committedOffset(host + ".user", destination) == 1);
            assertThat(received).isEmpty();
        }
        transport.send(destination, offline).toCompletableFuture().get(10, TimeUnit.SECONDS);
        try (var ignored = subscribe(transport, subscription, received::add)) {
            assertThat(received.poll(20, TimeUnit.SECONDS)).isEqualTo(offline);
        }
    }

    @Test void ac_evt_34_consumer_groups_per_host_and_module_deliver_independently_and_close_idempotently()
            throws Exception {
        String destination = topic();
        var first = new LinkedBlockingQueue<EventTransport.Envelope>();
        var second = new LinkedBlockingQueue<EventTransport.Envelope>();
        var third = new LinkedBlockingQueue<EventTransport.Envelope>();
        var one = subscribe(transport, new EventTransport.Subscription("type", destination, "user", "host-one"),
                first::add);
        var two = subscribe(transport, new EventTransport.Subscription("type", destination, "user", "host-two"),
                second::add);
        var three = subscribe(transport, new EventTransport.Subscription("type", destination, "payment", "host-one"),
                third::add);
        try {
            var envelope = new EventTransport.Envelope("type", "payment", " {\"id\":7} ", Map.of("trace", "captured"));
            transport.send(destination, envelope).toCompletableFuture().get(10, TimeUnit.SECONDS);
            for (var received : List.of(first, second, third)) {
                assertThat(received.poll(20, TimeUnit.SECONDS)).isEqualTo(envelope);
            }
            var groups = admin.listConsumerGroups().all().get(10, TimeUnit.SECONDS).stream()
                    .map(group -> group.groupId()).toList();
            assertThat(groups).contains("host-one.user", "host-two.user", "host-one.payment");
        } finally { one.close(); one.close(); two.close(); three.close(); }
    }

    @Test void ac_evt_34_two_types_share_one_group_and_an_overlapping_batch_is_rejected() throws Exception {
        String destination = topic();
        String host = "shared-" + UUID.randomUUID();
        var first = new LinkedBlockingQueue<EventTransport.Envelope>();
        var second = new LinkedBlockingQueue<EventTransport.Envelope>();
        var subscription = new EventTransport.Subscription("first", destination, "user", host);
        var batch = Map.<EventTransport.Subscription, java.util.function.Consumer<EventTransport.Envelope>>of(
                subscription, first::add,
                new EventTransport.Subscription("second", destination, "user", host), second::add);
        var one = transport.subscribe(batch);
        try {
            assertThatThrownBy(() -> subscribe(transport, new EventTransport.Subscription(
                    "third", destination, "user", host), first::add))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("Duplicate event subscription");
            var original = new EventTransport.Envelope("first", "payment", "{}", Map.of());
            var other = new EventTransport.Envelope("second", "payment", "{}", Map.of());
            transport.send(destination, original).toCompletableFuture().get(10, TimeUnit.SECONDS);
            transport.send(destination, other).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertThat(first.poll(20, TimeUnit.SECONDS)).isEqualTo(original);
            assertThat(second.poll(20, TimeUnit.SECONDS)).isEqualTo(other);
            assertThat(admin.describeConsumerGroups(List.of(host + ".user")).all().get(10, TimeUnit.SECONDS)
                    .get(host + ".user").members()).hasSize(1);
        } finally { one.close(); one.close(); }
        subscribe(transport, subscription, first::add).close();
    }

    @Test void ac_evt_34_restart_with_a_backlog_of_two_types_on_one_topic_loses_none() throws Exception {
        String destination = topic();
        BrokerTestSupport.restartWithBacklogLosesNothing(transport, destination, destination,
                "backlog-" + UUID.randomUUID());
    }

    @Test void ac_evt_34_closing_while_publishing_on_a_shared_topic_loses_nothing() throws Exception {
        BrokerTestSupport.closeWhilePublishingLosesNothing(transport, topic(), "closing-" + UUID.randomUUID());
    }

    @Test void ac_evt_34_a_failed_container_start_stops_the_groups_already_started() throws Exception {
        String destination = topic();
        String host = "partial-" + UUID.randomUUID();
        var failing = new DefaultKafkaConsumerFactory<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER.getBootstrapServers(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)) {
            @Override public org.apache.kafka.clients.consumer.Consumer<String, String> createConsumer(
                    String groupId, String clientIdPrefix, String clientIdSuffix, java.util.Properties properties) {
                if (groupId.endsWith(".audit")) { throw new IllegalStateException("audit consumer refused"); }
                return super.createConsumer(groupId, clientIdPrefix, clientIdSuffix, properties);
            }
        };
        var partial = new TopolithKafkaAutoConfiguration.KafkaTransport(new KafkaTemplate<>(producers), failing);
        var zombie = new LinkedBlockingQueue<EventTransport.Envelope>();
        var user = new EventTransport.Subscription("first", destination, "user", host);
        var batch = new java.util.LinkedHashMap<EventTransport.Subscription,
                java.util.function.Consumer<EventTransport.Envelope>>();
        batch.put(user, zombie::add);
        batch.put(new EventTransport.Subscription("first", destination, "audit", host), zombie::add);
        assertThatThrownBy(() -> partial.subscribe(batch)).hasMessageContaining("audit consumer refused");
        var envelope = new EventTransport.Envelope("first", "payment", "{}", Map.of());
        transport.send(destination, envelope).toCompletableFuture().get(10, TimeUnit.SECONDS);
        var received = new LinkedBlockingQueue<EventTransport.Envelope>();
        try (var restarted = subscribe(transport, user, received::add)) {
            assertThat(received.poll(20, TimeUnit.SECONDS)).isEqualTo(envelope);
            assertThat(admin.describeConsumerGroups(List.of(host + ".user")).all().get(10, TimeUnit.SECONDS)
                    .get(host + ".user").members()).hasSize(1);
            assertThat(zombie).isEmpty();
        }
        subscribe(partial, user, zombie::add).close();
    }

    @Test void ac_evt_34_35_disjoint_subscriptions_skip_unrelated_without_acknowledging_failed_inbound()
            throws Exception {
        String destination = topic();
        String host = "disjoint-" + UUID.randomUUID();
        var cancelled = new EventTransport.Envelope("payment.api.OrderCancelled", "payment", "{}", Map.of());
        var received = new LinkedBlockingQueue<EventTransport.Envelope>();
        var probe = new BrokerTestSupport.Probe(transport);
        try (var audit = subscribe(transport, new EventTransport.Subscription(cancelled.eventType(), destination,
                "audit", host), received::add)) {
            BrokerInboundHost.runner(probe, host, destination, "external", "internal").run(context -> {
                assertThat(context).hasNotFailed();
                var gate = context.getBean(BrokerInboundHost.Gate.class);
                gate.allow(false);
                transport.send(destination, cancelled).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertThat(received.poll(20, TimeUnit.SECONDS)).isEqualTo(cancelled);
                transport.send(destination, new EventTransport.Envelope(BrokerInboundHost.TYPE, "payment",
                        "{\"id\":\"retry\"}", Map.of())).toCompletableFuture().get(10, TimeUnit.SECONDS);
                await(() -> gate.attempts() >= 12);
                assertThat(gate.commits()).isZero();
                assertThat(probe.returned).hasValue(0);
                assertThat(committedOffset(host + ".user", destination)).isEqualTo(1);
                transport.send(destination, cancelled).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertThat(received.poll(20, TimeUnit.SECONDS)).isEqualTo(cancelled);
                await(() -> committedOffset(host + ".audit", destination) == 3);
                assertThat(committedOffset(host + ".user", destination)).isEqualTo(1);
                gate.allow(true);
                await(() -> committedOffset(host + ".user", destination) == 3);
                assertThat(probe.returned).hasValue(1);
                assertThat(gate.commits()).isEqualTo(1);
                assertThat(received).isEmpty();
            });
        }
    }

    private long committedOffset(String group, String destination) {
        try {
            var offset = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS).get(new TopicPartition(destination, 0));
            return offset == null ? 0 : offset.offset();
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    @Test void ac_evt_16_internal_publisher_externalizes_then_listener_host_receives_inbound() throws Exception {
        String destination = topic();
        var probe = new BrokerTestSupport.Probe(transport);
        BrokerInboundHost.runner(probe, "receiver", destination, "external", "internal").run(receiver -> {
            assertThat(receiver).hasNotFailed();
            BrokerInboundHost.runner(transport, "publisher", destination, "internal", "external").run(publisher -> {
                assertThat(publisher).hasNotFailed();
                BrokerInboundHost.publish(publisher, "7");
                await(() -> receiver.getBean(BrokerInboundHost.Healthy.class).received() == 1
                        && probe.returned.get() == 1);
                assertThat(receiver.getBean(BrokerInboundHost.Gate.class).commits()).isEqualTo(1);
                await(() -> publisher.getBean(EventPublicationRepository.class).findIncompletePublications().isEmpty());
                assertThat(receiver).doesNotHaveBean(EventExternalizerModuleListener.class);
            });
        });
    }

    @Test void ac_evt_35_failure_outlasts_default_retries_without_commit_and_listener_retry_is_independent()
            throws Exception {
        String destination = topic();
        String host = "retry-" + UUID.randomUUID();
        var probe = new BrokerTestSupport.Probe(transport);
        BrokerInboundHost.runner(probe, host, destination, "external", "internal").run(context -> {
            assertThat(context).hasNotFailed();
            var gate = context.getBean(BrokerInboundHost.Gate.class);
            gate.allow(false);
            context.getBean(BrokerInboundHost.Failing.class).fail(true);
            probe.afterInbound = () -> assertThat(gate.commits()).isEqualTo(1);
            transport.send(destination, new EventTransport.Envelope(BrokerInboundHost.TYPE, "payment",
                    "{\"id\":\"retry\"}", Map.of())).toCompletableFuture().get(10, TimeUnit.SECONDS);
            await(() -> gate.attempts() >= 12);
            assertThat(probe.returned).hasValue(0);
            var offsets = admin.listConsumerGroupOffsets(host + ".user").partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS);
            var beforeCommit = offsets.get(new TopicPartition(destination, 0));
            assertThat(beforeCommit == null || beforeCommit.offset() == 0).isTrue();
            gate.allow(true);
            await(() -> probe.returned.get() == 1);
            BrokerTestSupport.retryListener(context);
            await(() -> {
                try {
                    var offset = admin.listConsumerGroupOffsets(host + ".user").partitionsToOffsetAndMetadata()
                            .get(10, TimeUnit.SECONDS).get(new TopicPartition(destination, 0));
                    return offset != null && offset.offset() == 1;
                } catch (Exception failure) { throw new IllegalStateException(failure); }
            });
        });
    }

    @Test void ac_evt_37_none_and_internal_delivery_create_no_container_group_or_destination() throws Exception {
        for (var modes : List.of(new String[] {"none", "internal"}, new String[] {"internal", "none"},
                new String[] {"internal", "internal"})) {
            String destination = "unused-" + UUID.randomUUID();
            var probe = new BrokerTestSupport.Probe(transport);
            BrokerInboundHost.runner(probe, "unused", destination, modes[0], modes[1]).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(probe.subscriptions).isEmpty();
                assertThat(admin.listTopics().names().get(10, TimeUnit.SECONDS)).doesNotContain(destination);
                assertThat(admin.listConsumerGroups().all().get(10, TimeUnit.SECONDS).stream()
                        .map(group -> group.groupId()).toList()).doesNotContain("unused.user");
            });
        }
    }
}
