package io.github.rey5137.topolith.events;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.core.Incubating;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(afterName = "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration")
@ConditionalOnClass({RabbitTemplate.class, SimpleMessageListenerContainer.class})
@Incubating
public class TopolithAmqpAutoConfiguration {
    @Bean
    @ConditionalOnBean(RabbitTemplate.class)
    EventTransport topolithAmqpEventTransport(RabbitTemplate template) { return new AmqpTransport(template); }

    static final class AmqpTransport implements EventTransport {
        private static final Logger LOG = LoggerFactory.getLogger(AmqpTransport.class);
        private final RabbitTemplate template;
        private final RabbitAdmin admin;
        private final Map<String, Group> groups = new java.util.HashMap<>();

        AmqpTransport(RabbitTemplate template) {
            this.template = template;
            this.admin = new RabbitAdmin(template.getConnectionFactory());
        }

        @Override public CompletionStage<Void> send(String destination, Envelope envelope) {
            try {
                admin.declareExchange(new FanoutExchange(destination));
                var properties = new MessageProperties();
                properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                EnvelopeHeaders.encode(envelope).forEach(properties::setHeader);
                var message = new Message(envelope.payload().getBytes(StandardCharsets.UTF_8), properties);
                template.invoke(operations -> {
                    operations.execute(channel -> { channel.confirmSelect(); return null; });
                    operations.send(destination, "", message);
                    operations.waitForConfirmsOrDie(30_000);
                    return null;
                });
                return CompletableFuture.completedFuture(null);
            } catch (RuntimeException failure) {
                return CompletableFuture.failedFuture(failure);
            }
        }

        @Override public String broker(String destination) { return "amqp"; }
        @Override public boolean supportsInbound() { return true; }

        /** D-202: declares every queue and registers every callback before the first container starts. */
        @Override public synchronized AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
            var handle = new Handle();
            for (var entry : subscriptions.entrySet()) {
                var subscription = entry.getKey();
                String name = subscription.consumerGroup();
                if (groups.containsKey(name)) {
                    throw new IllegalStateException("Duplicate AMQP subscription for " + subscription);
                }
                Group group = handle.groups.computeIfAbsent(name, ignored -> new Group(name, handle));
                if (group.callbacks.putIfAbsent(subscription.eventType(), entry.getValue()) != null) {
                    throw new IllegalStateException("Duplicate AMQP subscription for " + subscription);
                }
            }
            groups.putAll(handle.groups);
            try {
                for (var subscription : subscriptions.keySet()) {
                    var exchange = new FanoutExchange(subscription.destination());
                    var queue = new Queue(subscription.consumerGroup(), true);
                    admin.declareExchange(exchange);
                    admin.declareQueue(queue);
                    admin.declareBinding(BindingBuilder.bind(queue).to(exchange));
                }
                handle.groups.values().forEach(group -> group.container.start());
            } catch (RuntimeException failure) {
                try { handle.close(); }
                catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
            return handle;
        }

        private final class Handle implements AutoCloseable {
            final Map<String, Group> groups = new LinkedHashMap<>();
            final AtomicBoolean closing = new AtomicBoolean();

            /** Stops every container before releasing callbacks; a message seen while closing is requeued. */
            @Override public void close() {
                if (!closing.compareAndSet(false, true)) { return; }
                RuntimeException failure = null;
                for (var group : groups.values()) {
                    try { group.container.stop(); }
                    catch (RuntimeException problem) {
                        if (failure == null) { failure = problem; } else { failure.addSuppressed(problem); }
                    }
                }
                synchronized (AmqpTransport.this) { AmqpTransport.this.groups.values().removeAll(groups.values()); }
                groups.values().forEach(group -> group.callbacks.clear());
                if (failure != null) { throw failure; }
            }
        }

        private final class Group {
            private final Map<String, Consumer<Envelope>> callbacks = new java.util.concurrent.ConcurrentHashMap<>();
            private final SimpleMessageListenerContainer container;

            Group(String queue, Handle handle) {
                container = new SimpleMessageListenerContainer(template.getConnectionFactory());
                container.setQueueNames(queue);
                container.setAcknowledgeMode(AcknowledgeMode.AUTO);
                container.setDefaultRequeueRejected(true);
                container.setErrorHandler(failure -> {
                    throw new ImmediateRequeueAmqpException("Inbound transaction failed", failure);
                });
                container.setMessageListener((org.springframework.amqp.core.MessageListener) message -> {
                    if (handle.closing.get()) { throw new IllegalStateException("Event subscriptions are closed"); }
                    Map<String, String> headers = new LinkedHashMap<>();
                    message.getMessageProperties().getHeaders()
                            .forEach((key, value) -> headers.put(key, value.toString()));
                    var envelope = EnvelopeHeaders.decode(
                            new String(message.getBody(), StandardCharsets.UTF_8), headers);
                    var callback = callbacks.get(envelope.eventType());
                    if (callback == null) {
                        LOG.debug("Skipping event type {} without a subscription in queue {}",
                                envelope.eventType(), queue);
                        return;
                    }
                    callback.accept(envelope);
                });
            }
        }
    }
}
