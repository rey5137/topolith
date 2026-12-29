package io.github.rey5137.topolith.spring.cloud;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EnvelopeHeaders;
import io.github.rey5137.topolith.spring.boot.internal.EventSubscriptionLifecycle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.cloud.function.context.FunctionRegistration;
import org.springframework.cloud.function.context.FunctionRegistry;
import org.springframework.cloud.stream.binder.Binding;
import org.springframework.cloud.stream.binding.BindingService;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.context.IntegrationContextUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

@AutoConfiguration(afterName = {"org.springframework.cloud.stream.function.FunctionConfiguration",
        "org.springframework.cloud.stream.config.BindingServiceConfiguration"})
@ConditionalOnClass(StreamBridge.class)
@ImportRuntimeHints(StreamRuntimeHints.class)
@Incubating
public class TopolithStreamAutoConfiguration {
    @Bean
    @ConditionalOnBean({StreamBridge.class, BindingService.class, FunctionRegistry.class})
    StreamTransport topolithStreamEventTransport(StreamBridge bridge, BindingService bindings,
            BindingServiceProperties properties, FunctionRegistry functions, ConfigurableListableBeanFactory beans) {
        // A dependency of another lifecycle can be started before its own phase.
        var controller = IntegrationContextUtils.APPLICATION_RUNNING_CONTROLLER_BEAN_NAME;
        if (beans.containsBean(controller)) {
            beans.registerDependentBean(controller, "topolithStreamEventTransport");
        }
        return new StreamTransport(bridge, bindings, properties, functions, Duration.ofSeconds(30), beans, true);
    }

    static final class StreamTransport implements EventTransport, EventSubscriptionLifecycle,
            SmartLifecycle, DisposableBean {
        private static final Logger LOG = LoggerFactory.getLogger(StreamTransport.class);
        private final StreamBridge bridge;
        private final BindingService bindings;
        private final BindingServiceProperties properties;
        private final FunctionRegistry functions;
        private final StreamErrorPolicy errorPolicy;
        private final Map<GroupKey, Group> groups = new ConcurrentHashMap<>();
        private final Map<String, String> outputs = new ConcurrentHashMap<>();
        private final Map<String, Binding<?>> producers = new ConcurrentHashMap<>();
        /** Rabbit destinations whose exchange check an unreachable broker deferred to the next send (D-206). */
        private final java.util.Set<String> unverified = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean destroyed = new AtomicBoolean();
        private final Duration sendTimeout;
        private volatile CompletableFuture<Void> startup;
        private final ConfigurableListableBeanFactory beans;

        private record GroupKey(String destination, String consumerGroup) { }

        StreamTransport(StreamBridge bridge, BindingService bindings, BindingServiceProperties properties,
                FunctionRegistry functions) {
            this(bridge, bindings, properties, functions, Duration.ofSeconds(30));
        }

        StreamTransport(StreamBridge bridge, BindingService bindings, BindingServiceProperties properties,
                FunctionRegistry functions, Duration sendTimeout) {
            this(bridge, bindings, properties, functions, sendTimeout, new DefaultListableBeanFactory());
        }

        StreamTransport(StreamBridge bridge, BindingService bindings, BindingServiceProperties properties,
                FunctionRegistry functions, Duration sendTimeout, ConfigurableListableBeanFactory beans) {
            this(bridge, bindings, properties, functions, sendTimeout, beans, false);
        }

        StreamTransport(StreamBridge bridge, BindingService bindings, BindingServiceProperties properties,
                FunctionRegistry functions, Duration sendTimeout, ConfigurableListableBeanFactory beans,
                boolean managed) {
            this.startup = managed ? new CompletableFuture<>() : CompletableFuture.completedFuture(null);
            this.beans = beans;
            this.errorPolicy = new StreamErrorPolicy(beans);
            this.bridge = bridge;
            this.bindings = bindings;
            this.properties = properties;
            this.functions = functions;
            this.sendTimeout = sendTimeout;
            if (managed) {
                registerStartupCancellation(beans, startup);
            }
        }

        private static void registerStartupCancellation(ConfigurableListableBeanFactory beans,
                CompletableFuture<Void> cycle) {
            // Register before any send, including one queued until executor shutdown. Earlier executors are
            // destroyed later. For later executors, make cancellation a dependent so Spring destroys it first.
            String cancellation = StreamTransport.class.getName();
            ((DefaultSingletonBeanRegistry) beans).registerDisposableBean(cancellation,
                    () -> cycle.completeExceptionally(new IllegalStateException("Stream transport closed")));
            beans.addBeanPostProcessor(new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof Executor) {
                        beans.registerDependentBean(name, cancellation);
                    }
                    return bean;
                }
            });
        }

        // Spring Integration's applicationRunningController starts at MIN_VALUE and stops last.
        @Override public int getPhase() { return Integer.MIN_VALUE + 1; }
        @Override public boolean isRunning() { return startup.state() == Future.State.SUCCESS; }

        @Override public synchronized void start() {
            if (destroyed.get()) { return; }
            if (startup.isCompletedExceptionally()) { startup = CompletableFuture.completedFuture(null); }
            else { startup.complete(null); }
        }

        @Override public synchronized void stop() {
            var previous = startup;
            var stopped = new IllegalStateException(destroyed.get() ? "Stream transport closed" : "Context stopped");
            startup = CompletableFuture.failedFuture(stopped);
            previous.completeExceptionally(stopped);
        }

        private void awaitRunning(String destination) {
            var cycle = startup;
            if (!cycle.isDone()) {
                // A bean can be instantiated on a different thread. Check the actual refresh call.
                if (StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                        frame.getClassName().equals(AbstractApplicationContext.class.getName())
                                && frame.getMethodName().equals("refresh")))) {
                    throw new IllegalStateException("Cannot send to " + destination + " on the context refresh thread");
                }
                try {
                    cycle.get(sendTimeout.toNanos(), TimeUnit.NANOSECONDS);
                } catch (TimeoutException timeout) {
                    throw new IllegalStateException("Cannot send to " + destination + ": context startup timed out",
                            timeout);
                } catch (ExecutionException failed) {
                    throw new IllegalStateException("Cannot send to " + destination + ": "
                            + failed.getCause().getMessage(), failed.getCause());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted waiting for context to send to " + destination,
                            interrupted);
                }
                // A stop and immediate restart can both finish before the original waiter resumes.
                synchronized (this) {
                    checkCycle(cycle, destination);
                }
            } else {
                checkCycle(cycle, destination);
            }
        }

        private void checkCycle(CompletableFuture<Void> cycle, String destination) {
            if (destroyed.get()) { throw new IllegalStateException("Stream transport closed"); }
            if (cycle != startup || cycle.isCompletedExceptionally()) {
                throw new IllegalStateException("Cannot send to " + destination + ": context stopped");
            }
        }

        @Override public String broker(String destination) {
            return StreamBinderPolicy.broker(bindings, destination);
        }

        @Override public CompletionStage<Void> send(String destination, Envelope envelope) {
            try {
                awaitRunning(destination);
                try { bindOutput(destination); }
                catch (RuntimeException failure) {
                    throw outputFailure(destination, envelope.publisherModule(), failure);
                }
                var binding = outputs.get(destination);
                var message = MessageBuilder.withPayload(envelope.payload())
                        .copyHeaders(EnvelopeHeaders.encode(envelope)).build();
                if (!bridge.send(binding, message)) {
                    throw new IllegalStateException("StreamBridge rejected " + destination);
                }
                return CompletableFuture.completedFuture(null);
            } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
        }

        static String outputBinding(String destination) { return "topolithEventsOut_" + encode(destination); }

        @Override public void prepareOutput(String destination, String publisher) {
            try { prepareOutputs(java.util.List.of(destination)); }
            catch (RuntimeException failure) { throw outputFailure(destination, publisher, failure); }
        }

        private TopolithException outputFailure(String destination, String publisher, RuntimeException failure) {
            var original = properties.getBindings().get(destination);
            var binder = original == null || original.getBinder() == null
                    ? properties.getDefaultBinder() : original.getBinder();
            return new TopolithException(new Diagnostic(TopolithCode.TL0080,
                    "Event transport cannot prepare its outbound destination: publisher=" + publisher
                            + ", destination=" + destination + ", binder=" + binder + ": " + brokerCause(failure),
                    "Select the Kafka, RabbitMQ or test binder; for RabbitMQ set "
                            + "spring.rabbitmq.publisher-confirm-type=correlated; check broker connectivity, "
                            + "credentials and that the destination's exchange is a durable fanout."));
        }

        /**
         * D-206: a broker that cannot be reached is not a startup failure for a publisher. Its publications stay
         * incomplete and are resubmitted; the first send binds or verifies the destination again.
         */
        @Override public synchronized void prepareOutputs(java.util.Collection<String> destinations) {
            if (destroyed.get()) { throw new IllegalStateException("Stream transport closed"); }
            for (var destination : destinations) {
                try { bindOutput(destination); }
                catch (RuntimeException failure) {
                    if (!StreamBinderPolicy.unreachable(failure)) {
                        throw failure;
                    }
                    LOG.warn("Event transport cannot reach the broker for destination {}; sends fail and their "
                            + "publications are resubmitted until it can: {}", destination, brokerCause(failure));
                }
            }
        }

        /** Binds the destination once; a Rabbit exchange check deferred by an unreachable broker runs before a send. */
        private synchronized void bindOutput(String destination) {
            if (destroyed.get()) { throw new IllegalStateException("Stream transport closed"); }
            if (outputs.containsKey(destination)) {
                if (unverified.contains(destination)) {
                    StreamBinderPolicy.verifyRabbitProducer(producers.get(destination), destination);
                    unverified.remove(destination);
                }
                return;
            }
            var binding = outputBinding(destination);
            if (beans.containsBean(binding)) { throw new IllegalStateException("Reserved bean: " + binding); }
            Binding<?> output;
            boolean rabbit;
            try {
                var configuration = properties.getBindingProperties(binding);
                configuration.setDestination(destination);
                var original = properties.getBindings().get(destination);
                if (original != null) { configuration.setBinder(original.getBinder()); }
                outputs.put(destination, binding);
                // Only these bindings use synchronous broker acceptance and bounded native timeouts.
                properties.getProducerProperties(binding).setErrorChannelEnabled(false);
                properties.getProducerProperties(binding).setUseNativeEncoding(false);
                rabbit = StreamBinderPolicy.producer(bindings, binding, sendTimeout);
                var channel = (DirectChannel) beans.initializeBean(new DirectChannel(), binding);
                beans.registerSingleton(binding, channel);
                output = bindings.bindProducer(channel, binding);
                if (output != null) { producers.put(destination, output); }
                StreamBinderPolicy.verifyProducer(output, rabbit);
                if (rabbit) { StreamBinderPolicy.customizeBinding(output, destination, sendTimeout); }
            } catch (StreamBinderPolicy.Unreachable deferred) {
                throw deferred; // Cloud Stream keeps retrying this binding in the background; keep it.
            } catch (RuntimeException failure) {
                try { discardOutput(destination); }
                catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
            if (rabbit) {
                unverified.add(destination);
                StreamBinderPolicy.verifyRabbitProducer(output, destination);
                unverified.remove(destination);
            }
        }

        /** Removes one destination's output, so a failure leaves the other bindings and the listeners running. */
        private void discardOutput(String destination) {
            var binding = outputs.remove(destination);
            unverified.remove(destination);
            producers.remove(destination);
            if (binding == null) { return; }
            try { bindings.unbindProducers(null, binding); }
            finally {
                properties.getBindings().remove(binding);
                if (beans.containsSingleton(binding)) {
                    ((DefaultSingletonBeanRegistry) beans).destroySingleton(binding);
                }
            }
        }

        @Override public synchronized void destroy() {
            if (!destroyed.compareAndSet(false, true)) { return; }
            stop();
            clearBindings();
        }

        private void clearBindings() {
            RuntimeException failure = null;
            groups.values().forEach(Group::close);
            try {
                for (var group : groups.values()) {
                    try { bindings.unbindConsumers(group.binding); }
                    catch (RuntimeException problem) {
                        if (failure == null) { failure = problem; }
                        else if (failure != problem) { failure.addSuppressed(problem); }
                    } finally {
                        group.callbacks.clear();
                        properties.getBindings().remove(group.binding);
                    }
                }
                for (var binding : outputs.values()) {
                    try { bindings.unbindProducers(null, binding); }
                    catch (RuntimeException problem) {
                        if (failure == null) { failure = problem; }
                        else if (failure != problem) { failure.addSuppressed(problem); }
                    } finally {
                        properties.getBindings().remove(binding);
                        ((DefaultSingletonBeanRegistry) beans).destroySingleton(binding);
                    }
                }
            } finally {
                groups.clear();
                outputs.clear();
                producers.clear();
                unverified.clear();
            }
            if (failure != null) { throw failure; }
        }

        @Override public boolean supportsInbound() { return true; }

        /** D-202: every callback is registered before the first consumer binding starts. */
        @Override public synchronized AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
            if (destroyed.get()) { throw new IllegalStateException("Stream transport closed"); }
            Map<GroupKey, Group> added = new LinkedHashMap<>();
            for (var entry : subscriptions.entrySet()) {
                var subscription = entry.getKey();
                var key = new GroupKey(subscription.destination(), subscription.consumerGroup());
                if (groups.containsKey(key)) {
                    throw new IllegalStateException("Duplicate event subscription: " + subscription);
                }
                var group = added.computeIfAbsent(key, Group::new);
                if (group.callbacks.putIfAbsent(subscription.eventType(),
                        new Callback(subscription, entry.getValue())) != null) {
                    throw new IllegalStateException("Duplicate event subscription: " + subscription);
                }
            }
            groups.putAll(added);
            try {
                for (var group : added.values()) {
                    try { group.start(); }
                    catch (UnsupportedOperationException failure) {
                        throw new ActivationFailure(group.callbacks.values().iterator().next().subscription, failure);
                    } catch (RuntimeException failure) {
                        // A broker or binder failure while declaring or binding: one code for every adapter (TL0077).
                        throw new ActivationFailure(group.callbacks.values().iterator().next().subscription,
                                new UnsupportedOperationException("cannot bind the event consumer: "
                                        + brokerCause(failure), failure));
                    }
                }
            }
            catch (RuntimeException failure) {
                try { clearBindings(); }
                catch (RuntimeException cleanup) {
                    if (failure != cleanup) { failure.addSuppressed(cleanup); }
                }
                throw failure;
            }
            var closed = new AtomicBoolean();
            return () -> {
                if (closed.compareAndSet(false, true)) { unsubscribe(added); }
            };
        }

        /** Rejects new deliveries on every group first, then unbinds; nothing is acknowledged once closing. */
        private synchronized void unsubscribe(Map<GroupKey, Group> handled) {
            handled.values().forEach(Group::close);
            RuntimeException failure = null;
            for (var entry : handled.entrySet()) {
                var group = entry.getValue();
                if (groups.get(entry.getKey()) != group) { continue; }
                try { bindings.unbindConsumers(group.binding); }
                catch (RuntimeException problem) {
                    if (failure == null) { failure = problem; } else { failure.addSuppressed(problem); }
                } finally {
                    group.callbacks.clear();
                    groups.remove(entry.getKey());
                    properties.getBindings().remove(group.binding);
                }
            }
            if (failure != null) { throw failure; }
        }

        private static final class Callback {
            private final Subscription subscription;
            private final Consumer<Envelope> inbound;
            private volatile boolean closed;

            Callback(Subscription subscription, Consumer<Envelope> inbound) {
                this.subscription = subscription;
                this.inbound = inbound;
            }
            synchronized void close() { closed = true; notifyAll(); }
            void requireOpen() {
                if (closed) { throw new IllegalStateException("Event subscription closed"); }
            }

            void deliver(Envelope envelope, long backoff) {
                while (true) {
                    requireOpen();
                    try {
                        inbound.accept(envelope);
                        requireOpen();
                        return;
                    } catch (RuntimeException failure) {
                        synchronized (this) {
                            requireOpen();
                            try { if (backoff > 0) { wait(backoff); } }
                            catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("Event delivery interrupted", interrupted);
                            }
                        }
                    }
                }
            }
        }

        private final class Group {
            final Map<String, Callback> callbacks = new ConcurrentHashMap<>();
            final GroupKey key;
            final String name;
            final String binding;
            boolean started;
            boolean retryMalformedMessages;
            long backoff;
            volatile boolean closed;

            Group(GroupKey key) {
                this.key = key;
                name = "topolithEvents_" + encode(key.destination()) + "." + encode(key.consumerGroup());
                binding = name + "-in-0";
            }

            void start() {
                if (started) { return; }
                var configuration = properties.getBindingProperties(binding);
                configuration.setDestination(key.destination());
                configuration.setGroup(key.consumerGroup());
                var original = properties.getBindings().get(key.destination());
                if (original != null) { configuration.setBinder(original.getBinder()); }
                backoff = properties.getConsumerProperties(binding).getBackOffInitialInterval();
                properties.getConsumerProperties(binding).setMaxAttempts(1);
                retryMalformedMessages = StreamBinderPolicy.consumer(bindings, binding,
                        () -> errorPolicy.register(binding, backoff));
                Consumer<Message<String>> consumer = message -> {
                    var active = groups.get(key);
                    if (active == null) { throw new IllegalStateException("Event subscription closed"); }
                    active.accept(message);
                };
                functions.register(new FunctionRegistration<>(consumer, name)
                        .type(new ParameterizedTypeReference<Consumer<Message<String>>>() { }.getType()));
                Consumer<Message<?>> function = functions.lookup(Consumer.class, name);
                var channel = new DirectChannel();
                channel.subscribe(function::accept);
                var bound = bindings.bindConsumer(channel, binding);
                started = true;
                // StreamBinderPolicy.consumer answers true only for the Rabbit binder.
                StreamBinderPolicy.verifyConsumer(bindings, binding, bound,
                        properties.getConsumerProperties(binding).isAutoStartup(), retryMalformedMessages,
                        key.destination(), key.consumerGroup());
            }

            void accept(Message<String> message) {
                requireOpen();
                var activeCallbacks = Map.copyOf(callbacks);
                var envelope = decode(message);
                var type = envelope.eventType();
                var callback = activeCallbacks.get(type);
                requireOpen();
                if (callback == null) {
                    LOG.debug("Skipping unsubscribed event type {} on {}", type, binding);
                    return;
                }
                callback.deliver(envelope, backoff);
            }

            Envelope decode(Message<String> message) {
                while (true) {
                    requireOpen();
                    try { return decodeHeaders(message); }
                    catch (RuntimeException failure) {
                        if (!retryMalformedMessages) { throw failure; }
                        synchronized (this) {
                            requireOpen();
                            try { if (backoff > 0) { wait(backoff); } }
                            catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("Event delivery interrupted", interrupted);
                            }
                        }
                    }
                }
            }

            Envelope decodeHeaders(Message<String> message) {
                Map<String, String> headers = new LinkedHashMap<>();
                message.getHeaders().forEach((key, value) -> {
                    if (key.startsWith("topolith-")) {
                        headers.put(key, value instanceof byte[] bytes
                                ? new String(bytes, StandardCharsets.UTF_8) : value.toString());
                    }
                });
                var envelope = EnvelopeHeaders.decode(message.getPayload(), headers);
                if (envelope.eventType().isBlank()) { throw new IllegalArgumentException("Blank topolith-event-type"); }
                return envelope;
            }

            void requireOpen() {
                if (closed) { throw new IllegalStateException("Event subscription closed"); }
            }

            synchronized void close() {
                closed = true;
                notifyAll();
                callbacks.values().forEach(Callback::close);
            }
        }

        private static String brokerCause(Throwable failure) {
            var cause = failure;
            while (cause.getCause() != null && cause.getCause() != cause) { cause = cause.getCause(); }
            return cause.getMessage() == null ? cause.getClass().getName() : cause.getMessage();
        }

        private static String encode(String value) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }
    }
}
