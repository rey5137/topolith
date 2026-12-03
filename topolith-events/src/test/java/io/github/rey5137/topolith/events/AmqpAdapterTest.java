package io.github.rey5137.topolith.events;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.spring.boot.BrokerInboundHost;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EventSubscriptionLifecycle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.modulith.events.support.EventExternalizerModuleListener;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import static io.github.rey5137.topolith.events.BrokerTestSupport.await;
import static io.github.rey5137.topolith.events.BrokerTestSupport.subscribe;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@Timeout(120)
class AmqpAdapterTest {
    @Container static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:3.12.14-management")
            .withStartupTimeout(Duration.ofSeconds(60));
    CachingConnectionFactory connection;
    RabbitTemplate template;
    EventTransport transport;

    @BeforeEach void connect() {
        connection = new CachingConnectionFactory(BROKER.getHost(), BROKER.getAmqpPort());
        connection.setUsername(BROKER.getAdminUsername());
        connection.setPassword(BROKER.getAdminPassword());
        connection.setConnectionTimeout(10_000);
        connection.getRabbitConnectionFactory().setChannelRpcTimeout(10_000);
        template = new RabbitTemplate(connection);
        transport = new TopolithAmqpAutoConfiguration.AmqpTransport(template);
        assertThat(transport.supportsInbound()).isTrue();
        assertThat(transport.broker("orders")).isEqualTo("amqp");
    }
    @AfterEach void disconnect() { if (connection != null) { connection.destroy(); } }

    @Test void ac_evt_34_queue_per_host_and_module_delivers_independently_and_closes_idempotently() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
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
            for (var received : java.util.List.of(first, second, third)) {
                assertThat(received.poll(10, TimeUnit.SECONDS)).isEqualTo(envelope);
            }
            var admin = new RabbitAdmin(connection);
            for (String queue : java.util.List.of("host-one.user", "host-two.user", "host-one.payment")) {
                assertThat(admin.getQueueProperties(destination + "." + queue)).isNotNull();
            }
        } finally { one.close(); one.close(); two.close(); three.close(); }
    }

    @Test void ac_evt_34_35_disjoint_subscriptions_skip_unrelated_without_acknowledging_failed_inbound()
            throws Exception {
        String destination = "orders-" + UUID.randomUUID();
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
                assertThat(received.poll(10, TimeUnit.SECONDS)).isEqualTo(cancelled);
                transport.send(destination, new EventTransport.Envelope(BrokerInboundHost.TYPE, "payment",
                        "{\"id\":\"retry\"}", Map.of())).toCompletableFuture().get(10, TimeUnit.SECONDS);
                await(() -> gate.attempts() >= 12);
                assertThat(gate.commits()).isZero();
                assertThat(probe.returned).hasValue(0);
                transport.send(destination, cancelled).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertThat(received.poll(10, TimeUnit.SECONDS)).isEqualTo(cancelled);
                assertThat(gate.commits()).isZero();
                assertThat(probe.returned).hasValue(0);
                gate.allow(true);
                await(() -> probe.returned.get() == 1);
                assertThat(gate.commits()).isEqualTo(1);
                assertThat(received).isEmpty();
            });
        }
    }

    @Test void ac_evt_16_internal_publisher_externalizes_then_listener_host_receives_inbound() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        var probe = new BrokerTestSupport.Probe(transport);
        var outbound = new BrokerTestSupport.Probe(transport);
        outbound.failSend = true;
        BrokerInboundHost.runner(probe, "receiver", destination, "external", "internal").run(receiver -> {
            assertThat(receiver).hasNotFailed();
            BrokerInboundHost.runner(outbound, "publisher", destination, "internal", "external").run(publisher -> {
                assertThat(publisher).hasNotFailed();
                BrokerInboundHost.publish(publisher, "7");
                var repository = publisher.getBean(EventPublicationRepository.class);
                await(() -> outbound.sent.size() == 1 && repository.findIncompletePublications().size() == 1);
                assertThat(probe.returned).hasValue(0);
                outbound.failSend = false;
                publisher.getBean(FailedEventPublications.class).resubmit(
                        ResubmissionOptions.defaults().withMinAge(Duration.ZERO));
                await(() -> receiver.getBean(BrokerInboundHost.Healthy.class).received() == 1
                        && probe.returned.get() == 1);
                assertThat(receiver.getBean(BrokerInboundHost.Gate.class).commits()).isEqualTo(1);
                await(() -> publisher.getBean(EventPublicationRepository.class).findIncompletePublications().isEmpty());
                assertThat(outbound.sent).hasSize(2).allMatch(outbound.sent.getFirst()::equals);
                assertThat(receiver).doesNotHaveBean(EventExternalizerModuleListener.class);
            });
        });
    }

    @Test void ac_evt_34_one_module_queue_dispatches_multiple_event_types() throws Exception {
        multipleTypes(false);
    }

    @Test void ac_evt_34_one_module_queue_dispatches_two_types_on_the_same_exchange() throws Exception {
        multipleTypes(true);
    }

    private void multipleTypes(boolean sharedExchange) throws Exception {
        String host = "multiple-" + UUID.randomUUID();
        String firstDestination = "orders-" + UUID.randomUUID();
        String secondDestination = sharedExchange ? firstDestination : "orders-" + UUID.randomUUID();
        var first = new LinkedBlockingQueue<EventTransport.Envelope>();
        var second = new LinkedBlockingQueue<EventTransport.Envelope>();
        try (var both = transport.subscribe(Map.of(
                new EventTransport.Subscription("first", firstDestination, "user", host), first::add,
                new EventTransport.Subscription("second", secondDestination, "user", host), second::add))) {
            assertThatThrownBy(() -> subscribe(transport, new EventTransport.Subscription(
                    "third", firstDestination, "user", host), first::add))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("Duplicate AMQP subscription");
            var original = new EventTransport.Envelope("first", "payment", "{}", Map.of());
            var other = new EventTransport.Envelope("second", "payment", "{}", Map.of());
            transport.send(firstDestination, original).toCompletableFuture().get(10, TimeUnit.SECONDS);
            transport.send(secondDestination, other).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertThat(first.poll(10, TimeUnit.SECONDS)).isEqualTo(original);
            assertThat(second.poll(10, TimeUnit.SECONDS)).isEqualTo(other);
            var admin = new RabbitAdmin(connection);
            assertThat(admin.getQueueProperties(firstDestination + "." + host + ".user")).isNotNull();
            // D-205: one queue per destination and group, so only a shared destination shares a queue.
            assertThat(admin.getQueueProperties(secondDestination + "." + host + ".user")).isNotNull();
            assertThat(admin.getQueueProperties(host + ".user")).isNull();
        }
    }

    @Test void ac_evt_34_restart_with_a_waiting_backlog_on_a_shared_queue_loses_none() throws Exception {
        BrokerTestSupport.restartWithBacklogLosesNothing(transport, "orders-" + UUID.randomUUID(),
                "orders-" + UUID.randomUUID(), "backlog-" + UUID.randomUUID());
    }

    @Test void ac_evt_34_closing_while_publishing_on_a_shared_queue_loses_nothing() throws Exception {
        BrokerTestSupport.closeWhilePublishingLosesNothing(transport, "orders-" + UUID.randomUUID(),
                "closing-" + UUID.randomUUID());
    }

    @Test void ac_evt_34_a_failed_declaration_starts_nothing_and_releases_the_groups() throws Exception {
        String host = "partial-" + UUID.randomUUID();
        String destination = "orders-" + UUID.randomUUID();
        String conflicting = "orders-" + UUID.randomUUID();
        new RabbitAdmin(connection).declareExchange(new org.springframework.amqp.core.TopicExchange(conflicting));
        var user = new EventTransport.Subscription("first", destination, "user", host);
        var batch = new java.util.LinkedHashMap<EventTransport.Subscription,
                java.util.function.Consumer<EventTransport.Envelope>>();
        var received = new LinkedBlockingQueue<EventTransport.Envelope>();
        batch.put(user, received::add);
        batch.put(new EventTransport.Subscription("second", conflicting, "audit", host), received::add);
        assertThatThrownBy(() -> transport.subscribe(batch))
                .isInstanceOf(EventSubscriptionLifecycle.ActivationFailure.class)
                .hasMessageContaining("destination=" + conflicting).hasMessageContaining("group=" + host + ".audit")
                .hasMessageContaining("PRECONDITION_FAILED");
        var admin = new RabbitAdmin(connection);
        assertThat(admin.getQueueInfo(destination + "." + host + ".user").getConsumerCount()).isZero();
        try (var restarted = subscribe(transport, user, received::add)) {
            var envelope = new EventTransport.Envelope("first", "payment", "{}", Map.of());
            transport.send(destination, envelope).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertThat(received.poll(10, TimeUnit.SECONDS)).isEqualTo(envelope);
        }
    }

    @Test void ac_evt_39_a_foreign_exchange_type_fails_send_naming_the_destination() {
        String destination = "orders-" + UUID.randomUUID();
        new RabbitAdmin(connection).declareExchange(new org.springframework.amqp.core.TopicExchange(destination));
        var sent = transport.send(destination, new EventTransport.Envelope("first", "payment", "{}", Map.of()));
        assertThatThrownBy(() -> sent.toCompletableFuture().get(10, TimeUnit.SECONDS))
                .cause().isInstanceOf(IllegalStateException.class).hasMessageContaining("destination " + destination)
                .hasMessageContaining("PRECONDITION_FAILED");
    }

    @Test void ac_evt_35_failure_requeues_until_inbound_commits_and_listener_retry_is_independent() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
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
            assertThat(gate.commits()).isZero();
            assertThat(probe.returned).hasValue(0);
            BrokerInboundHost.pause(context);
            template.execute(channel -> {
                var delivery = channel.basicGet(destination + "." + host + ".user", false);
                assertThat(delivery).isNotNull();
                assertThat(delivery.getEnvelope().isRedeliver()).isTrue();
                channel.basicNack(delivery.getEnvelope().getDeliveryTag(), false, true);
                return null;
            });
            gate.allow(true);
            BrokerInboundHost.resume(context);
            await(() -> probe.returned.get() == 1);
            BrokerTestSupport.retryListener(context);
        });
    }

    @Test void ac_evt_37_none_and_internal_delivery_create_no_broker_subscription_or_destination() throws Exception {
        for (var modes : java.util.List.of(new String[] {"none", "internal"}, new String[] {"internal", "none"},
                new String[] {"internal", "internal"})) {
            String destination = "unused-" + UUID.randomUUID();
            var probe = new BrokerTestSupport.Probe(transport);
            BrokerInboundHost.runner(probe, "unused", destination, modes[0], modes[1]).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(probe.subscriptions).isEmpty();
                assertThat(new RabbitAdmin(connection).getQueueProperties(destination + ".unused.user")).isNull();
                var result = BROKER.execInContainer("rabbitmqctl", "list_exchanges", "name", "--quiet");
                assertThat(result.getExitCode()).isZero();
                assertThat(result.getStdout()).doesNotContain(destination);
            });
        }
    }
}
