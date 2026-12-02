package io.github.rey5137.topolith.spring.cloud;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import io.github.rey5137.topolith.spring.boot.CloudStreamHost;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderConfirmed;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderPlaced;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.cloud.stream.binding.BindingService;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.cloud.stream.config.ListenerContainerCustomizer;
import org.springframework.cloud.stream.binder.kafka.KafkaMessageChannelBinder;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.messaging.MessageChannel;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import static io.github.rey5137.topolith.spring.boot.CloudStreamHost.TYPE;
import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Timeout(120)
@Tag("cloud-stream")
class CloudStreamKafkaBinderTest {
    @Container static final KafkaContainer BROKER = new KafkaContainer("apache/kafka:3.9.1")
            .withStartupTimeout(Duration.ofSeconds(60));
    Admin admin;

    @BeforeEach void connect() {
        admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER.getBootstrapServers(),
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 10_000,
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000));
    }

    @AfterEach void disconnect() { if (admin != null) { admin.close(Duration.ofSeconds(5)); } }

    @Test void ac_evt_29_broker_rejection_fails_publication_and_resubmission_sends_after_topic_limit_is_raised()
            throws Exception {
        String topic = topic(1024);
        String id = "retry-" + "x".repeat(2048);
        var partition = new TopicPartition(topic, 0);
        try (var observer = observer()) {
            observer.assign(List.of(partition));
            observer.seekToBeginning(List.of(partition));
            CloudStreamHost.kafkaRunner("internal", "none", properties(topic)).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(EventTransport.class);
                var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                long started = System.nanoTime();
                transaction.executeWithoutResult(status -> context.publishEvent(new OrderPlaced(id)));
                var repository = context.getBean(EventPublicationRepository.class);
                await(() -> !repository.findFailedPublications(
                        EventPublicationRepository.FailedCriteria.ALL).isEmpty());
                assertThat(System.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(30));
                assertThat(repository.findIncompletePublications()).hasSize(1);
                assertThat(context.getBean(CloudStreamHost.Outbound.class).errors)
                        .anySatisfy(error -> assertThat(error).hasRootCauseInstanceOf(RecordTooLargeException.class));
                assertThat(observer.poll(Duration.ofMillis(250))).isEmpty();
                var persisted = (EventTransport.Envelope) repository.findIncompletePublications().getFirst()
                        .getEvent();
                assertThat(persisted.payload()).isEqualTo("{\"id\":\"" + id + "\"}");
                admin.incrementalAlterConfigs(Map.of(new ConfigResource(ConfigResource.Type.TOPIC, topic),
                        List.of(new AlterConfigOp(new ConfigEntry("max.message.bytes", "1048576"),
                                AlterConfigOp.OpType.SET)))).all().get(10, TimeUnit.SECONDS);
                context.getBean(IncompleteEventPublications.class).resubmitIncompletePublications(ignored -> true);
                var records = observer.poll(Duration.ofSeconds(10));
                assertThat(records.count()).isEqualTo(1);
                var delivered = records.iterator().next();
                assertThat(delivered.value()).isEqualTo(persisted.payload());
                assertThat(new String(delivered.headers().lastHeader("topolith-event-type").value(),
                        java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(TYPE);
                await(() -> repository.findIncompletePublications().isEmpty());
                assertThat(observer.poll(Duration.ofMillis(250))).isEmpty();
            });
        }
    }

    @Test void ac_evt_36_failures_outlast_default_retry_budget_without_offset_commit_and_shared_types_both_arrive()
            throws Exception {
        String topic = topic(1048576);
        var partition = new TopicPartition(topic, 0);
        var nativeAttempts = new AtomicInteger();
        var nativeAllowed = new AtomicBoolean();
        ListenerContainerCustomizer<AbstractMessageListenerContainer<String, String>> customizer =
                (container, destination, group) -> container.setRecordInterceptor((record, consumer) -> {
                    nativeAttempts.incrementAndGet();
                    if (!nativeAllowed.get()) { throw new ClassCastException("native delivery rejected"); }
                    return record;
                });
        CloudStreamHost.kafkaRunner("external", "internal", properties(topic))
                .withBean(ListenerContainerCustomizer.class, () -> customizer).run(context -> {
            assertThat(context).hasNotFailed();
            var gate = context.getBean(CloudStreamHost.Gate.class);
            var listener = context.getBean(CloudStreamHost.Listener.class);
            var properties = context.getBean(BindingServiceProperties.class);
            var binding = properties.getBindings().entrySet().stream()
                    .filter(entry -> "host.user".equals(entry.getValue().getGroup())).findFirst().orElseThrow();
            assertThat(properties.getBindings().values().stream()
                    .filter(value -> "host.user".equals(value.getGroup()))).hasSize(1);
            var binder = (KafkaMessageChannelBinder) context.getBean(BindingService.class)
                    .createBinderWrapper(null, binding.getKey(), MessageChannel.class).binder();
            var settings = binder.getExtendedConsumerProperties(binding.getKey());
            assertThat(settings.isEnableDlq()).isFalse();
            var handler = context.getBean(settings.getCommonErrorHandlerBeanName(), DefaultErrorHandler.class);
            assertThat(handler.isAckAfterHandle()).isFalse();
            gate.failures.set(1_000_000);
            gate.entered = new CountDownLatch(1);
            gate.release = new CountDownLatch(1);
            var transport = (TopolithStreamAutoConfiguration.StreamTransport) context.getBean(EventTransport.class);
            transport.prepareOutputs(List.of(topic));
            try {
                transport.send(topic, new EventTransport.Envelope(TYPE, "payment", "{\"id\":\"retry\"}", Map.of()))
                        .toCompletableFuture().get(10, TimeUnit.SECONDS);
                transport.send(topic, new EventTransport.Envelope(OrderConfirmed.class.getName(), "payment",
                        "{\"id\":\"following\"}", Map.of())).toCompletableFuture().get(10, TimeUnit.SECONDS);
                await(() -> nativeAttempts.get() >= 12);
                assertThat(gate.attempts).hasValue(0);
                assertThat(committed(partition)).isZero();
                nativeAllowed.set(true);
                await(() -> gate.attempts.get() >= 12);
                assertThat(gate.commits).hasValue(0);
                assertThat(listener.received()).isEmpty();
                assertThat(committed(partition)).isZero();
                assertThat(context.getBean(EventPublicationRepository.class).findIncompletePublications()).isEmpty();
                gate.failures.set(0);
                assertThat(gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(gate.commits).hasValue(0);
                assertThat(committed(partition)).isZero();
            } finally {
                nativeAllowed.set(true);
                gate.failures.set(0);
                gate.release.countDown();
            }
            await(() -> listener.received().size() == 2);
            await(() -> committed(partition) == 2);
            assertThat(gate.commits).hasValue(2);
            assertThat(listener.received()).containsExactlyInAnyOrder("retry", "following");
            await(() -> context.getBean(EventPublicationRepository.class).findIncompletePublications().isEmpty());
        });
    }

    @Test void ac_evt_36_shutdown_during_functional_retries_stops_listener_without_acknowledgment() throws Exception {
        String topic = topic(1048576);
        var partition = new TopicPartition(topic, 0);
        var listenerThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        ListenerContainerCustomizer<AbstractMessageListenerContainer<String, String>> customizer =
                (container, destination, group) -> container.setRecordInterceptor((record, consumer) -> {
                    listenerThread.set(Thread.currentThread());
                    return record;
                });
        CloudStreamHost.kafkaRunner("external", "internal", properties(topic))
                .withBean(ListenerContainerCustomizer.class, () -> customizer).run(context -> {
            assertThat(context).hasNotFailed();
            var gate = context.getBean(CloudStreamHost.Gate.class);
            gate.failures.set(1_000_000);
            var transport = (TopolithStreamAutoConfiguration.StreamTransport) context.getBean(EventTransport.class);
            transport.prepareOutputs(List.of(topic));
            try {
                transport.send(topic, new EventTransport.Envelope(TYPE, "payment", "{\"id\":\"retry\"}", Map.of()))
                        .toCompletableFuture().get(10, TimeUnit.SECONDS);
                await(() -> gate.attempts.get() >= 2);
                java.util.concurrent.CompletableFuture.runAsync(transport::destroy).get(10, TimeUnit.SECONDS);
                await(() -> listenerThread.get() != null && !listenerThread.get().isAlive());
                assertThat(gate.commits).hasValue(0);
                assertThat(committed(partition)).isZero();
                assertThat(context.getBean(CloudStreamHost.Listener.class).received()).isEmpty();
            } finally { gate.failures.set(0); }
        });
    }

    private long committed(TopicPartition partition) {
        try {
            var offset = admin.listConsumerGroupOffsets("host.user").partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS).get(partition);
            return offset == null ? 0 : offset.offset();
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    private String topic(int maxBytes) throws Exception {
        String topic = "orders-" + UUID.randomUUID();
        admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1)
                .configs(Map.of("max.message.bytes", Integer.toString(maxBytes)))))
                .all().get(10, TimeUnit.SECONDS);
        return topic;
    }

    private KafkaConsumer<String, String> observer() {
        return new KafkaConsumer<>(Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BROKER.getBootstrapServers(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false));
    }

    private static String[] properties(String topic) {
        return new String[] {"spring.cloud.stream.kafka.binder.brokers=" + BROKER.getBootstrapServers(),
                "spring.cloud.stream.kafka.binder.auto-create-topics=false",
                "spring.cloud.stream.kafka.binder.configuration.compression.type=none",
                "spring.cloud.stream.kafka.binder.configuration.max.poll.records=1",
                "spring.cloud.stream.default.consumer.back-off-initial-interval=10",
                "topolith.events.destinations." + TYPE + "=" + topic,
                "topolith.events.destinations." + OrderConfirmed.class.getName() + "=" + topic};
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) { Thread.sleep(25); }
        assertThat(condition.getAsBoolean()).as("condition met within 45 seconds").isTrue();
    }
}
