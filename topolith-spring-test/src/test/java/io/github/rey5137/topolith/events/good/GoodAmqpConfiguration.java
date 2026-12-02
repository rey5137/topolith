package io.github.rey5137.topolith.events.good;

@org.springframework.boot.autoconfigure.AutoConfiguration
@org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
        org.springframework.amqp.rabbit.core.RabbitTemplate.class)
public class GoodAmqpConfiguration {
    org.springframework.amqp.rabbit.core.RabbitTemplate template;
}
