package io.github.rey5137.topolith.spring.cloud;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/** Optional binder settings are accessed without making either binder a production dependency. */
final class StreamRuntimeHints implements RuntimeHintsRegistrar {
    @Override public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        hints.reflection().registerTypeIfPresent(classLoader, "org.springframework.cloud.stream.binder.DefaultBinding",
                MemberCategory.INVOKE_DECLARED_METHODS);
        hints.reflection().registerTypeIfPresent(classLoader,
                "org.springframework.integration.amqp.outbound.AmqpOutboundEndpoint",
                MemberCategory.ACCESS_DECLARED_FIELDS);
        for (String type : new String[] {"KafkaProducerProperties", "KafkaConsumerProperties"}) {
            hints.reflection().registerTypeIfPresent(classLoader,
                    "org.springframework.cloud.stream.binder.kafka.properties." + type,
                    MemberCategory.INVOKE_PUBLIC_METHODS);
        }
        hints.reflection().registerTypeIfPresent(classLoader, "org.springframework.kafka.listener.DefaultErrorHandler",
                MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS);
        for (String type : new String[] {
                "org.springframework.cloud.stream.binder.rabbit.properties.RabbitProducerProperties",
                "org.springframework.cloud.stream.binder.rabbit.properties.RabbitConsumerProperties",
                // D-206: RabbitBindingCheck reads the binder's connection factory.
                "org.springframework.cloud.stream.binder.rabbit.RabbitMessageChannelBinder",
                "org.springframework.integration.amqp.outbound.AmqpOutboundEndpoint",
                "org.springframework.amqp.rabbit.core.RabbitTemplate",
                "org.springframework.amqp.rabbit.connection.CachingConnectionFactory"}) {
            hints.reflection().registerTypeIfPresent(classLoader, type, MemberCategory.INVOKE_PUBLIC_METHODS);
        }
    }
}
