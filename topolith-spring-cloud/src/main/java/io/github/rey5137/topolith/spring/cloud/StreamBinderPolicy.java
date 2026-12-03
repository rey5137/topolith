package io.github.rey5137.topolith.spring.cloud;

import java.time.Duration;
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

    /** The native AMQP adapter's exchange: a durable fanout, so both adapters declare the same one (D-200). */
    private static void fanout(BeanWrapper settings) {
        settings.setPropertyValue("exchangeType", "fanout");
        settings.setPropertyValue("exchangeDurable", true);
        settings.setPropertyValue("exchangeAutoDelete", false);
    }

    static void customizeBinding(Binding<?> binding, String destination, Duration timeout) {
        var method = ReflectionUtils.findMethod(binding.getClass(), "getEndpoint");
        if (method == null) {
            throw new UnsupportedOperationException("Rabbit output has no endpoint: " + destination);
        }
        ReflectionUtils.makeAccessible(method);
        var endpoint = ReflectionUtils.invokeMethod(method, binding);
        customizeProducer((MessageHandler) endpoint, destination, timeout);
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
