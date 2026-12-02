package io.github.rey5137.topolith.events.good;

@org.springframework.boot.autoconfigure.AutoConfiguration
@org.springframework.boot.autoconfigure.condition.ConditionalOnClass(org.springframework.kafka.core.KafkaTemplate.class)
public class GoodKafkaConfiguration {
    org.springframework.kafka.core.KafkaTemplate<?, ?> template;
}
