package io.github.rey5137.topolith.spring.cloud;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import io.github.rey5137.topolith.spring.boot.CloudStreamHost;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderConfirmed;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderPlaced;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.cloud.stream.binder.rabbit.RabbitMessageChannelBinder;
import org.springframework.cloud.stream.binding.BindingService;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.messaging.MessageChannel;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import static io.github.rey5137.topolith.spring.boot.CloudStreamHost.TYPE;
import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Timeout(120)
@Tag("cloud-stream")
class CloudStreamRabbitBinderTest {
    @Container static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:3.12.14-management")
            .withStartupTimeout(Duration.ofSeconds(60));
    CachingConnectionFactory connection;
    RabbitTemplate template;
    RabbitAdmin admin;

    @BeforeEach void connect() {
        connection = new CachingConnectionFactory(BROKER.getHost(), BROKER.getAmqpPort());
        connection.setUsername(BROKER.getAdminUsername());
        connection.setPassword(BROKER.getAdminPassword());
        connection.setConnectionTimeout(10_000);
        connection.getRabbitConnectionFactory().setChannelRpcTimeout(10_000);
        template = new RabbitTemplate(connection);
        admin = new RabbitAdmin(connection);
    }

    @AfterEach void disconnect() { if (connection != null) { connection.destroy(); } }

    @Test void ac_evt_29_broker_nack_fails_publication_and_draining_queue_allows_resubmission() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        var queue = org.springframework.amqp.core.QueueBuilder.durable(destination + ".observer")
                .maxLength(1).overflow(org.springframework.amqp.core.QueueBuilder.Overflow.rejectPublish).build();
        var exchange = ExchangeBuilder.fanoutExchange(destination).durable(true).build();
        admin.declareExchange(exchange);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with("").noargs());
        template.convertAndSend(destination, "", "full");
        CloudStreamHost.rabbitRunner("internal", "none", properties(destination)).run(context -> {
            assertThat(context).hasNotFailed();
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var repository = context.getBean(EventPublicationRepository.class);
            long started = System.nanoTime();
            transaction.executeWithoutResult(status -> context.publishEvent(new OrderPlaced("retry")));
            await(() -> !repository.findFailedPublications(EventPublicationRepository.FailedCriteria.ALL).isEmpty());
            assertThat(System.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(30));
            assertThat(repository.findIncompletePublications()).hasSize(1);
            assertThat(context.getBean(CloudStreamHost.Outbound.class).errors).anySatisfy(error ->
                    assertThat(error).hasStackTraceContaining("Negative publisher confirm received"));
            assertThat(template.receiveAndConvert(queue.getName(), 10_000)).isEqualTo("full");
            context.getBean(IncompleteEventPublications.class).resubmitIncompletePublications(ignored -> true);
            var delivered = template.receive(queue.getName(), 10_000);
            assertThat(delivered).isNotNull();
            assertThat(new String(delivered.getBody(), StandardCharsets.UTF_8)).isEqualTo("{\"id\":\"retry\"}");
            assertThat(delivered.getMessageProperties().getHeaders()).containsEntry("topolith-event-type", TYPE);
            await(() -> repository.findIncompletePublications().isEmpty());
            assertThat(template.receive(queue.getName(), 250)).isNull();
        });
    }

    @Test void ac_evt_29_unroutable_messages_are_confirmed_without_returns_or_mandatory_gating() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        CloudStreamHost.rabbitRunner("internal", "none", properties(destination)).run(context -> {
            assertThat(context).hasNotFailed();
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transaction.executeWithoutResult(status -> context.publishEvent(new OrderPlaced("unrouted")));
            await(() -> context.getBean(CloudStreamHost.Outbound.class).messages.size() == 1);
            await(() -> context.getBean(EventPublicationRepository.class).findIncompletePublications().isEmpty());
            assertThat(context.getBean(CloudStreamHost.Outbound.class).errors).isEmpty();
        });
    }

    @Test void ac_evt_28_host_customizer_and_topolith_confirmation_both_apply() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        var endpoint = new java.util.concurrent.atomic.AtomicReference<
                org.springframework.integration.amqp.outbound.AmqpOutboundEndpoint>();
        CloudStreamHost.rabbitRunner("internal", "none", properties(destination))
                .withBean(org.springframework.cloud.stream.config.ProducerMessageHandlerCustomizer.class,
                        () -> (handler, name) -> {
                            var amqp = (org.springframework.integration.amqp.outbound.AmqpOutboundEndpoint) handler;
                            amqp.setRoutingKey("host.route");
                            endpoint.set(amqp);
                        }).run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(
                            org.springframework.cloud.stream.config.ProducerMessageHandlerCustomizer.class);
                    assertThat(endpoint.get()).isNotNull();
                    assertThat(org.springframework.test.util.ReflectionTestUtils.getField(endpoint.get(),
                            "waitForConfirm")).isEqualTo(true);
                    assertThat(org.springframework.test.util.ReflectionTestUtils.getField(endpoint.get(),
                            "waitForConfirmTimeout")).isEqualTo(Duration.ofSeconds(30));
                    var queue = new Queue(destination + ".observer", true);
                    var exchange = ExchangeBuilder.fanoutExchange(destination).durable(true).build();
                    admin.declareQueue(queue);
                    admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with("").noargs());
                    new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                            .executeWithoutResult(status -> context.publishEvent(new OrderPlaced("customized")));
                    assertThat(template.receive(queue.getName(), 10_000)).isNotNull();
                    await(() -> context.getBean(EventPublicationRepository.class)
                            .findIncompletePublications().isEmpty());
                });
    }

    @Test void ac_evt_28_rabbit_without_correlated_confirms_fails_startup_with_tl0080() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        CloudStreamHost.rabbitRunner("internal", "none", properties(destination))
                .withPropertyValues("spring.rabbitmq.publisher-confirm-type=none").run(context ->
                        assertThat(context).hasFailed().getFailure().hasStackTraceContaining("TL0080")
                                .hasStackTraceContaining("publisher=payment")
                                .hasStackTraceContaining("destination=" + destination)
                                .hasStackTraceContaining("binder=rabbit")
                                .hasStackTraceContaining("spring.rabbitmq.publisher-confirm-type=correlated"));
    }

    @Test void ac_evt_36_durable_shared_group_retries_without_ack_until_transaction_commits() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        String queue = destination + ".host.user";
        CloudStreamHost.rabbitRunner("external", "internal", properties(destination)).run(context -> {
            assertThat(context).hasNotFailed();
            var gate = context.getBean(CloudStreamHost.Gate.class);
            var listener = context.getBean(CloudStreamHost.Listener.class);
            var properties = context.getBean(BindingServiceProperties.class);
            var binding = properties.getBindings().entrySet().stream()
                    .filter(entry -> "host.user".equals(entry.getValue().getGroup())).findFirst().orElseThrow();
            assertThat(properties.getBindings().values().stream()
                    .filter(value -> "host.user".equals(value.getGroup()))).hasSize(1);
            var binder = (RabbitMessageChannelBinder) context.getBean(BindingService.class)
                    .createBinderWrapper(null, binding.getKey(), MessageChannel.class).binder();
            var settings = binder.getExtendedConsumerProperties(binding.getKey());
            assertThat(settings.isDurableSubscription()).isTrue();
            assertThat(settings.isAutoBindDlq()).isFalse();
            assertThat(settings.isRepublishToDlq()).isFalse();
            assertThat(settings.isRequeueRejected()).isTrue();
            gate.failures.set(1_000_000);
            gate.entered = new CountDownLatch(1);
            gate.release = new CountDownLatch(1);
            var transport = (TopolithStreamAutoConfiguration.StreamTransport) context.getBean(EventTransport.class);
            transport.prepareOutputs(List.of(destination));
            try {
                transport.send(destination, new EventTransport.Envelope(TYPE, "payment", "{\"id\":\"retry\"}",
                        Map.of("Topolith-Mdc-trace", "rabbit-trace"))).toCompletableFuture().get(10, TimeUnit.SECONDS);
                transport.send(destination, new EventTransport.Envelope(OrderConfirmed.class.getName(), "payment",
                        "{\"id\":\"following\"}", Map.of())).toCompletableFuture().get(10, TimeUnit.SECONDS);
                await(() -> gate.attempts.get() >= 12);
                assertThat(gate.commits).hasValue(0);
                assertThat(listener.received()).isEmpty();
                assertThat(unacknowledged(queue)).isPositive();
                assertThat(context.getBean(EventPublicationRepository.class).findIncompletePublications()).isEmpty();
                gate.failures.set(0);
                assertThat(gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(gate.commits).hasValue(0);
                assertThat(unacknowledged(queue)).isPositive();
            } finally {
                gate.failures.set(0);
                gate.release.countDown();
            }
            await(() -> listener.received().size() == 2);
            await(() -> unacknowledged(queue) == 0);
            assertThat(gate.commits).hasValue(2);
            assertThat(listener.received()).containsExactlyInAnyOrder("retry", "following");
            assertThat(gate.traces).contains("rabbit-trace");
            await(() -> context.getBean(EventPublicationRepository.class).findIncompletePublications().isEmpty());
            transport.send(destination, new EventTransport.Envelope("unsubscribed.Type", "payment", "{}", Map.of()))
                    .toCompletableFuture().get(10, TimeUnit.SECONDS);
            await(() -> admin.getQueueInfo(queue).getMessageCount() == 0 && unacknowledged(queue) == 0);
            assertThat(gate.commits).hasValue(2);
        });
        assertThat(admin.getQueueInfo(queue)).isNotNull();
    }

    @Test void ac_evt_36_missing_header_retries_without_ack_and_requeues_on_shutdown() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        String queue = destination + ".host.user";
        CloudStreamHost.rabbitRunner("external", "internal", properties(destination)).run(context -> {
            assertThat(context).hasNotFailed();
            template.convertAndSend(destination, "", "{}");
            await(() -> unacknowledged(queue) == 1);
            // Several complete binder retry cycles must never recover, drop or dead-letter this delivery.
            Thread.sleep(500);
            assertThat(unacknowledged(queue)).isEqualTo(1);
            assertThat(context.getBean(CloudStreamHost.Gate.class).attempts).hasValue(0);
            CloudStreamHost.stop(context);
            await(() -> admin.getQueueInfo(queue).getMessageCount() == 1);
            assertThat(admin.getQueueInfo(queue + ".dlq")).isNull();
        });
    }

    /** D-206: the binder only logs the 406 its declaration gets; Topolith fails the listener host. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ac_evt_39_rabbit_listener_against_topic_exchange_fails_startup_with_tl0077(boolean autoStartup)
            throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        admin.declareExchange(ExchangeBuilder.topicExchange(destination).durable(true).build());
        CloudStreamHost.rabbitRunner("external", "internal", properties(destination))
                .withPropertyValues("spring.cloud.stream.default.consumer.auto-startup=" + autoStartup)
                .run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining("TL0077")
                        .hasStackTraceContaining("destination=" + destination)
                        .hasStackTraceContaining("group=host.user")
                        .hasStackTraceContaining("PRECONDITION_FAILED"));
    }

    @Test void ac_evt_39_rabbit_listener_without_broker_fails_startup_with_tl0077() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        try (var port = new BrokerPort(BROKER.getHost(), BROKER.getAmqpPort())) {
            CloudStreamHost.rabbitRunner("external", "internal", properties(destination))
                    .withPropertyValues(local(port)).run(context ->
                            assertThat(context).hasFailed().getFailure().hasStackTraceContaining("TL0077")
                                    .hasStackTraceContaining("destination=" + destination)
                                    .hasStackTraceContaining("Connection refused"));
        }
    }

    /** D-206: the binder only logs the 406 its declaration gets; Topolith fails the publisher host. */
    @Test void ac_evt_39_rabbit_publisher_against_topic_exchange_fails_startup_with_tl0080() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        admin.declareExchange(ExchangeBuilder.topicExchange(destination).durable(true).build());
        CloudStreamHost.rabbitRunner("internal", "none", properties(destination)).run(context ->
                assertThat(context).hasFailed().getFailure().hasStackTraceContaining("TL0080")
                        .hasStackTraceContaining("destination=" + destination)
                        .hasStackTraceContaining("PRECONDITION_FAILED"));
    }

    @Test void ac_evt_39_rabbit_publisher_with_refused_credentials_fails_startup_with_tl0080() throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        CloudStreamHost.rabbitRunner("internal", "none", properties(destination))
                .withPropertyValues("spring.rabbitmq.password=wrong").run(context ->
                        assertThat(context).hasFailed().getFailure().hasStackTraceContaining("TL0080")
                                .hasStackTraceContaining("destination=" + destination)
                                .hasStackTraceContaining("ACCESS_REFUSED"));
    }

    /** D-206: an unreachable broker is no startup failure for a publisher; publications wait for resubmission. */
    @Test void ac_evt_39_rabbit_publisher_starts_without_broker_and_resubmits_once_it_is_reachable()
            throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        try (var port = new BrokerPort(BROKER.getHost(), BROKER.getAmqpPort())) {
            CloudStreamHost.rabbitRunner("internal", "none", properties(destination))
                    .withPropertyValues(local(port)).run(context -> {
                        assertThat(context).hasNotFailed();
                        var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                        var repository = context.getBean(EventPublicationRepository.class);
                        transaction.executeWithoutResult(status -> context.publishEvent(new OrderPlaced("down")));
                        await(() -> !repository.findFailedPublications(
                                EventPublicationRepository.FailedCriteria.ALL).isEmpty());
                        assertThat(repository.findIncompletePublications()).hasSize(1);
                        port.open();
                        context.getBean(IncompleteEventPublications.class).resubmitIncompletePublications(
                                ignored -> true);
                        await(() -> repository.findIncompletePublications().isEmpty());
                        // The exchange declared once the broker was reachable is the durable fanout (D-200).
                        template.execute(channel -> channel.exchangeDeclare(destination, "fanout", true));
                        var observer = admin.declareQueue().getName();
                        admin.declareBinding(new org.springframework.amqp.core.Binding(observer,
                                org.springframework.amqp.core.Binding.DestinationType.QUEUE, destination, "", null));
                        transaction.executeWithoutResult(status -> context.publishEvent(new OrderPlaced("up")));
                        var delivered = template.receive(observer, 10_000);
                        assertThat(delivered).isNotNull();
                        assertThat(new String(delivered.getBody(), StandardCharsets.UTF_8))
                                .isEqualTo("{\"id\":\"up\"}");
                    });
        }
    }

    /** D-206: the exchange check an unreachable broker deferred fails the send instead of confirming a drop. */
    @Test void ac_evt_39_rabbit_publisher_deferred_exchange_check_fails_sends_against_topic_exchange()
            throws Exception {
        String destination = "orders-" + UUID.randomUUID();
        admin.declareExchange(ExchangeBuilder.topicExchange(destination).durable(true).build());
        try (var port = new BrokerPort(BROKER.getHost(), BROKER.getAmqpPort())) {
            CloudStreamHost.rabbitRunner("internal", "none", properties(destination))
                    .withPropertyValues(local(port)).run(context -> {
                        assertThat(context).hasNotFailed();
                        port.open();
                        var transport = context.getBean(EventTransport.class);
                        for (var attempt : List.of("first", "second")) {
                            assertThat(transport.send(destination, new EventTransport.Envelope(TYPE, "payment",
                                    "{\"id\":\"" + attempt + "\"}", Map.of())).toCompletableFuture())
                                    .failsWithin(Duration.ofSeconds(30)).withThrowableThat()
                                    .withStackTraceContaining("TL0080")
                                    .withStackTraceContaining("destination=" + destination)
                                    .withStackTraceContaining("PRECONDITION_FAILED");
                        }
                    });
        }
    }

    private static String[] local(BrokerPort port) {
        return new String[] {"spring.rabbitmq.host=127.0.0.1", "spring.rabbitmq.port=" + port.port,
                "spring.rabbitmq.connection-timeout=2s"};
    }

    private int unacknowledged(String queue) {
        try {
            var result = BROKER.execInContainer("rabbitmqctl", "list_queues", "name", "messages_unacknowledged",
                    "--quiet", "--timeout", "5");
            assertThat(result.getExitCode()).isZero();
            return result.getStdout().lines().filter(line -> line.startsWith(queue + "\t"))
                    .mapToInt(line -> Integer.parseInt(line.substring(queue.length()).trim()))
                    .findFirst().orElseThrow();
        } catch (java.io.IOException | InterruptedException failure) { throw new IllegalStateException(failure); }
    }

    private static String[] properties(String destination) {
        return new String[] {"spring.rabbitmq.host=" + BROKER.getHost(),
                "spring.rabbitmq.port=" + BROKER.getAmqpPort(),
                "spring.rabbitmq.username=" + BROKER.getAdminUsername(),
                "spring.rabbitmq.password=" + BROKER.getAdminPassword(),
                "spring.rabbitmq.publisher-confirm-type=correlated",
                "spring.cloud.stream.default.consumer.back-off-initial-interval=10",
                "spring.cloud.stream.default.consumer.back-off-max-interval=10",
                "topolith.events.destinations." + TYPE + "=" + destination,
                "topolith.events.destinations." + OrderConfirmed.class.getName() + "=" + destination};
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) { Thread.sleep(25); }
        assertThat(condition.getAsBoolean()).as("condition met within 45 seconds").isTrue();
    }
}
