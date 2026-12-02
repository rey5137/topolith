package io.github.rey5137.topolith.spring.cloud;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.FixedBackOff;

/** Per-binding native Kafka backstop, including interruption of the functional retry loop during shutdown. */
final class StreamErrorPolicy {
    private final ConfigurableListableBeanFactory beans;
    private final Supplier<Class<?>> handlerType;
    private final Map<String, String> handlers = new HashMap<>();

    StreamErrorPolicy(ConfigurableListableBeanFactory beans) {
        this(beans, () -> ClassUtils.resolveClassName("org.springframework.kafka.listener.DefaultErrorHandler",
                beans.getBeanClassLoader()));
    }

    StreamErrorPolicy(ConfigurableListableBeanFactory beans, Supplier<Class<?>> handlerType) {
        this.beans = beans;
        this.handlerType = handlerType;
    }

    String register(String binding, long backoff) {
        return handlers.computeIfAbsent(binding, key -> {
            String name = key + "_topolithErrorHandler";
            if (beans.containsSingleton(name)) { throw new UnsupportedOperationException("Reserved bean: " + name); }
            try {
                beans.registerSingleton(name, create(handlerType.get(), backoff));
                return name;
            } catch (RuntimeException failure) {
                throw new UnsupportedOperationException(
                        "Kafka inbound requires an unbounded CommonErrorHandler", failure);
            }
        });
    }

    static Object create(Class<?> type, long backoff) {
        try {
            var handler = BeanUtils.instantiateClass(type.getConstructor(BackOff.class),
                    new FixedBackOff(backoff, FixedBackOff.UNLIMITED_ATTEMPTS));
            // Include normally fatal exceptions: no failure may be recovered and acknowledged.
            ReflectionUtils.invokeMethod(type.getMethod("setClassifications", Map.class, boolean.class),
                    handler, Map.of(), true);
            ReflectionUtils.invokeMethod(type.getMethod("setAckAfterHandle", boolean.class), handler, false);
            ReflectionUtils.invokeMethod(type.getMethod("setCommitRecovered", boolean.class), handler, false);
            return handler;
        } catch (NoSuchMethodException failure) {
            throw new IllegalStateException("Kafka error handler lacks the required retry policy", failure);
        }
    }
}
