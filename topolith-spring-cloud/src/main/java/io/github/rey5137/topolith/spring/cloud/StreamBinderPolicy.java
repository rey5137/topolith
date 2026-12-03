package io.github.rey5137.topolith.spring.cloud;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.beans.BeanWrapper;
import org.springframework.beans.PropertyAccessorFactory;
import org.springframework.cloud.stream.binder.Binder;
import org.springframework.cloud.stream.binder.Binding;
import org.springframework.cloud.stream.binder.ExtendedPropertiesBinder;
import org.springframework.cloud.stream.binding.BindingService;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.util.ReflectionUtils;

/** Fail closed when a binder cannot supply the event transport's acceptance and redelivery guarantees. */
final class StreamBinderPolicy {
    private StreamBinderPolicy() { }

    static String broker(BindingService bindings, String destination) {
        var binder = bindings.createBinderWrapper(null, destination, MessageChannel.class).binder();
        if (isTestBinder(binder)) { return "in-memory"; }
        return rabbit(supported(binder)) ? "amqp" : "kafka";
    }

    static boolean producer(BindingService bindings, String binding, Duration timeout) {
        var binder = bindings.createBinderWrapper(null, binding, MessageChannel.class).binder();
        if (isTestBinder(binder)) { return false; }
        var extended = supported(binder);
        var settings = PropertyAccessorFactory.forBeanPropertyAccess(extended.getExtendedProducerProperties(binding));
        if (rabbit(extended)) {
            // The binder initializes correlated confirms only when it creates the producer error channel.
            bindings.getBindingServiceProperties().getProducerProperties(binding).setErrorChannelEnabled(true);
            settings.setPropertyValue("useConfirmHeader", false);
            settings.setPropertyValue("confirmAckChannel", null);
            settings.setPropertyValue("batchingEnabled", false);
            settings.setPropertyValue("transacted", false);
            fanout(settings);
            return true;
        }
        settings.setPropertyValue("sync", true);
        settings.setPropertyValue("sendTimeoutExpression",
                new SpelExpressionParser().parseExpression(Long.toString(timeout.toMillis())));
        var configuration = new LinkedHashMap<String, Object>();
        if (settings.getPropertyValue("configuration") instanceof Map<?, ?> existing) {
            existing.forEach((key, value) -> configuration.put(key.toString(), value));
        }
        configuration.put("acks", "all");
        configuration.put("max.block.ms", Long.toString(timeout.toMillis()));
        configuration.put("delivery.timeout.ms", Long.toString(timeout.toMillis()));
        configuration.put("request.timeout.ms", Long.toString(Math.max(1, timeout.toMillis() / 2)));
        configuration.put("linger.ms", "0");
        configuration.put("key.serializer", "org.apache.kafka.common.serialization.ByteArraySerializer");
        configuration.put("value.serializer", "org.apache.kafka.common.serialization.ByteArraySerializer");
        settings.setPropertyValue("configuration", configuration);
        return false;
    }

    static boolean consumer(BindingService bindings, String binding, Supplier<String> errorHandler) {
        var binder = bindings.createBinderWrapper(null, binding, MessageChannel.class).binder();
        if (isTestBinder(binder)) { return false; }
        var extended = supported(binder);
        var settings = PropertyAccessorFactory.forBeanPropertyAccess(extended.getExtendedConsumerProperties(binding));
        if (rabbit(extended)) {
            // Rabbit's exhausted native retry recoverer rejects without requeueing. Retry in the function instead.
            bindings.getBindingServiceProperties().getConsumerProperties(binding).setMaxAttempts(1);
            settings.setPropertyValue("autoBindDlq", false);
            settings.setPropertyValue("republishToDlq", false);
            settings.setPropertyValue("requeueRejected", true);
            settings.setPropertyValue("durableSubscription", true);
            settings.setPropertyValue("queueNameGroupOnly", false);
            settings.setPropertyValue("prefix", "");
            settings.setPropertyValue("acknowledgeMode", "AUTO");
            fanout(settings);
            return true;
        }
        settings.setPropertyValue("enableDlq", false);
        settings.setPropertyValue("commonErrorHandlerBeanName", errorHandler.get());
        return false;
    }

    /**
     * D-206: Topolith's consumer binding is bound, its broker objects are as declared and it is running. Cloud Stream
     * hides a failed binding behind its background retry and the Rabbit binder only logs failed declarations.
     */
    static void verifyConsumer(BindingService bindings, String binding, Collection<? extends Binding<?>> bound,
            boolean autoStartup, boolean rabbit, String destination, String group) {
        bound.forEach(each -> requireBound(each, "consumer"));
        if (rabbit) {
            var binder = bindings.createBinderWrapper(null, binding, MessageChannel.class).binder();
            RabbitBindingCheck.consumer(binder, destination, group);
        }
        if (!autoStartup) { return; }
        for (var each : bound) {
            if (!each.isRunning()) { throw new IllegalStateException("the consumer binding is not running"); }
        }
    }

    /**
     * D-206: Topolith's producer binding is bound rather than left to Cloud Stream's background retry. A Kafka binding
     * that failed only because the broker is unreachable stays in that retry ({@link Unreachable}); any other failure,
     * and every failed Rabbit binding (its binder defers broker declarations instead of failing), fails closed.
     * The retry keeps only the cause's message: a missing one is the Kafka provisioner's own operation timeout, a bare
     * {@code java.util.concurrent.TimeoutException}.
     */
    static void verifyProducer(Binding<?> output, boolean rabbit) {
        if (!rabbit && output instanceof BindingService.LateBinding<?> late && (late.getError() == null
                || CONNECTIVITY.stream().anyMatch(late.getError()::contains))) {
            throw new Unreachable("the binder retries the producer binding in the background: " + late.getError());
        }
        requireBound(output, "producer");
    }

    /** D-206: the Rabbit producer's exchange is the durable fanout D-200 declares, checked through its own template. */
    static void verifyRabbitProducer(Binding<?> output, String destination) {
        RabbitBindingCheck.producer(PropertyAccessorFactory.forBeanPropertyAccess(endpoint(output, destination))
                .getPropertyValue("rabbitTemplate"), destination);
    }

    /**
     * D-206: the broker cannot be reached at all (refused, unknown host, connect or channel timeout, Kafka metadata
     * timeout), as opposed to a broker that rejects Topolith's declarations or credentials.
     */
    static boolean unreachable(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof Unreachable || CONNECTIVITY.contains(cause.getClass().getName())) { return true; }
        }
        return false;
    }

    /** Matched by name, so neither broker client becomes a mandatory dependency (no class is loaded). */
    private static final java.util.List<String> CONNECTIVITY = java.util.List.of("java.net.ConnectException",
            "java.net.UnknownHostException", "java.net.NoRouteToHostException", "java.net.SocketTimeoutException",
            "java.util.concurrent.TimeoutException", "org.springframework.amqp.AmqpTimeoutException",
            "org.apache.kafka.common.errors.TimeoutException", "org.apache.kafka.common.errors.DisconnectException",
            "org.apache.kafka.common.errors.NetworkException");

    /** D-206: a publisher whose broker is unreachable starts; its sends fail until the binding is in place. */
    static final class Unreachable extends IllegalStateException {
        Unreachable(String message) { super(message); }
    }

    private static void requireBound(Binding<?> binding, String side) {
        if (binding instanceof BindingService.LateBinding<?> late) {
            throw new IllegalStateException("the binder failed the " + side
                    + " binding and would only retry it in the background: " + late.getError());
        }
    }

    /** The native AMQP adapter's exchange: a durable fanout, so both adapters declare the same one (D-200). */
    private static void fanout(BeanWrapper settings) {
        settings.setPropertyValue("exchangeType", "fanout");
        settings.setPropertyValue("exchangeDurable", true);
        settings.setPropertyValue("exchangeAutoDelete", false);
    }

    static void customizeBinding(Binding<?> binding, String destination, Duration timeout) {
        customizeProducer((MessageHandler) endpoint(binding, destination), destination, timeout);
    }

    private static Object endpoint(Binding<?> binding, String destination) {
        var method = ReflectionUtils.findMethod(binding.getClass(), "getEndpoint");
        if (method == null) {
            throw new UnsupportedOperationException("Rabbit output has no endpoint: " + destination);
        }
        ReflectionUtils.makeAccessible(method);
        return ReflectionUtils.invokeMethod(method, binding);
    }

    static void customizeProducer(MessageHandler handler, String destination, Duration timeout) {
        var endpoint = PropertyAccessorFactory.forBeanPropertyAccess(handler);
        var template = PropertyAccessorFactory.forBeanPropertyAccess(endpoint.getPropertyValue("rabbitTemplate"));
        var factory = PropertyAccessorFactory.forBeanPropertyAccess(template.getPropertyValue("connectionFactory"));
        if (!Boolean.TRUE.equals(factory.getPropertyValue("publisherConfirms"))) {
            throw new UnsupportedOperationException("Rabbit event output requires correlated publisher confirms: "
                    + destination);
        }
        endpoint.setPropertyValue("waitForConfirm", true);
        endpoint.setPropertyValue("confirmTimeout", timeout.toMillis());
        // The binder initialized its correlation generator and cached timeout before returning this binding.
        var cachedTimeout = ReflectionUtils.findField(handler.getClass(), "waitForConfirmTimeout");
        ReflectionUtils.makeAccessible(java.util.Objects.requireNonNull(cachedTimeout));
        ReflectionUtils.setField(cachedTimeout, handler, timeout);
        template.setPropertyValue("mandatory", false);
    }

    private static boolean rabbit(ExtendedPropertiesBinder<?, ?, ?> binder) {
        return "spring.cloud.stream.rabbit.default".equals(binder.getDefaultsPrefix());
    }

    private static ExtendedPropertiesBinder<?, ?, ?> supported(Binder<?, ?, ?> binder) {
        if (binder instanceof ExtendedPropertiesBinder<?, ?, ?> extended
                && ("spring.cloud.stream.kafka.default".equals(extended.getDefaultsPrefix()) || rabbit(extended))) {
            return extended;
        }
        throw new UnsupportedOperationException("Cloud Stream event transport supports Kafka, RabbitMQ "
                + "and the test binder; "
                + "this binder has no verified broker acceptance/redelivery policy");
    }

    private static boolean isTestBinder(Binder<?, ?, ?> binder) {
        for (Class<?> type = binder == null ? null : binder.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals("org.springframework.cloud.stream.binder.test.TestChannelBinder")) {
                return true;
            }
        }
        return false;
    }
}
