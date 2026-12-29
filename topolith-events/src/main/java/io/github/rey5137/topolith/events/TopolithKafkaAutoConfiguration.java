package io.github.rey5137.topolith.events;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.core.Incubating;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.util.backoff.FixedBackOff;

@AutoConfiguration(afterName = "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration")
@ConditionalOnClass({KafkaTemplate.class, ConcurrentMessageListenerContainer.class})
@Incubating
public class TopolithKafkaAutoConfiguration {
    @Bean
    @ConditionalOnBean({KafkaTemplate.class, ConsumerFactory.class})
    EventTransport topolithKafkaEventTransport(KafkaTemplate<String, String> template,
            ConsumerFactory<String, String> consumers) {
        return new KafkaTransport(template, consumers);
    }

    static final class KafkaTransport implements EventTransport {
        private static final Logger LOG = LoggerFactory.getLogger(KafkaTransport.class);
        private final KafkaTemplate<String, String> template;
        private final ConsumerFactory<String, String> consumers;
        private final Map<GroupKey, Group> groups = new HashMap<>();

        private record GroupKey(String destination, String consumerGroup) { }

        KafkaTransport(KafkaTemplate<String, String> template, ConsumerFactory<String, String> consumers) {
            this.template = template;
            this.consumers = consumers;
        }

        @Override public CompletionStage<Void> send(String destination, Envelope envelope) {
            var record = new ProducerRecord<String, String>(destination, envelope.payload());
            EnvelopeHeaders.encode(envelope).forEach((key, value) ->
                    record.headers().add(key, value.getBytes(StandardCharsets.UTF_8)));
            try {
                return template.send(record).orTimeout(30, TimeUnit.SECONDS).thenApply(ignored -> null);
            } catch (RuntimeException failure) {
                return java.util.concurrent.CompletableFuture.failedFuture(failure);
            }
        }

        @Override public String broker(String destination) { return "kafka"; }
        @Override public boolean supportsInbound() { return true; }

        /** D-202: every callback is registered before the first container starts, so no group skips a backlog. */
        @Override public synchronized AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
            var handle = new Handle();
            for (var entry : subscriptions.entrySet()) {
                var subscription = entry.getKey();
                var key = new GroupKey(subscription.destination(), subscription.consumerGroup());
                if (groups.containsKey(key)) {
                    throw new IllegalStateException("Duplicate event subscription: " + subscription);
                }
                var group = handle.groups.computeIfAbsent(key, ignored -> new Group(key, handle));
                if (group.callbacks.putIfAbsent(subscription.eventType(), entry.getValue()) != null) {
                    throw new IllegalStateException("Duplicate event subscription: " + subscription);
                }
            }
            groups.putAll(handle.groups);
            try { handle.groups.values().forEach(group -> group.container.start()); }
            catch (RuntimeException failure) {
                try { handle.close(); }
                catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
            return handle;
        }

        private final class Handle implements AutoCloseable {
            final Map<GroupKey, Group> groups = new LinkedHashMap<>();
            final AtomicBoolean closing = new AtomicBoolean();

            /** Stops every container before releasing callbacks; a record seen while closing is never committed. */
            @Override public void close() {
                if (!closing.compareAndSet(false, true)) { return; }
                RuntimeException failure = null;
                for (var group : groups.values()) {
                    try { group.container.stop(); }
                    catch (RuntimeException problem) {
                        if (failure == null) { failure = problem; } else { failure.addSuppressed(problem); }
                    }
                }
                synchronized (KafkaTransport.this) { KafkaTransport.this.groups.values().removeAll(groups.values()); }
                groups.values().forEach(group -> group.callbacks.clear());
                if (failure != null) { throw failure; }
            }
        }

        private final class Group {
            final Map<String, Consumer<Envelope>> callbacks = new ConcurrentHashMap<>();
            final ConcurrentMessageListenerContainer<String, String> container;

            Group(GroupKey key, Handle handle) {
                var properties = new ContainerProperties(key.destination());
                properties.setGroupId(key.consumerGroup());
                properties.setAckMode(ContainerProperties.AckMode.RECORD);
                // Record the initial position even if the listener stops before receiving its first record.
                properties.setAssignmentCommitOption(ContainerProperties.AssignmentCommitOption.ALWAYS);
                var consumerProperties = new java.util.Properties();
                consumerProperties.setProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
                if (!consumers.getConfigurationProperties().containsKey(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG)) {
                    consumerProperties.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
                }
                properties.setKafkaConsumerProperties(consumerProperties);
                properties.setPollTimeout(1000);
                properties.setMessageListener((MessageListener<String, String>) record -> {
                    if (handle.closing.get()) { throw new IllegalStateException("Event subscriptions are closed"); }
                    Map<String, String> headers = new LinkedHashMap<>();
                    record.headers().forEach(header -> headers.put(header.key(),
                            new String(header.value(), StandardCharsets.UTF_8)));
                    var envelope = EnvelopeHeaders.decode(record.value(), headers);
                    var inbound = callbacks.get(envelope.eventType());
                    if (inbound == null) {
                        LOG.debug("Skipping event type {} without a subscription in consumer group {}",
                                envelope.eventType(), key.consumerGroup());
                        return;
                    }
                    inbound.accept(envelope);
                });
                container = new ConcurrentMessageListenerContainer<>(consumers, properties);
                // D-196: exhausting DefaultErrorHandler's finite default would acknowledge a failed inbound record.
                var errors = new DefaultErrorHandler(new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS));
                errors.setClassifications(Map.of(), true);
                container.setCommonErrorHandler(errors);
            }
        }
    }
}
