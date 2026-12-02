package io.github.rey5137.topolith.events.bad;

@org.springframework.boot.autoconfigure.AutoConfiguration
public class BadKafkaConfiguration {
    org.springframework.kafka.core.KafkaTemplate<?, ?> kafka;
}
