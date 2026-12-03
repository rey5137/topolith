package io.github.rey5137.topolith.spring.cloud;

import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.PropertyAccessorFactory;

/**
 * D-206: the Rabbit binder only logs a failed declaration, so Topolith checks the broker itself through the binder's
 * own connection factory. Loaded only once the Rabbit binder is selected, so spring-rabbit stays optional.
 */
final class RabbitBindingCheck {
    private RabbitBindingCheck() { }

    /** The destination's exchange is the durable fanout D-200 declares, and the group's queue is bound to it. */
    static void consumer(Object binder, String destination, String group) {
        var settings = PropertyAccessorFactory.forBeanPropertyAccess(binder);
        var factory = settings.isReadableProperty("connectionFactory")
                ? settings.getPropertyValue("connectionFactory") : null;
        if (!(factory instanceof ConnectionFactory connections)) {
            throw new UnsupportedOperationException("cannot verify the RabbitMQ consumer binding of destination="
                    + destination + ", group=" + group + ": the binder exposes no connection factory");
        }
        var queue = destination + "." + group;
        new RabbitTemplate(connections).execute(channel -> {
            fanout(channel, destination);
            channel.queueDeclarePassive(queue);
            // AMQP has no passive binding check; re-declaring the binder's fanout binding is idempotent.
            channel.queueBind(queue, destination, "");
            return null;
        });
    }

    /**
     * The destination's exchange exists and is the durable fanout D-200 declares. Checked on the binder's main
     * connection with a plain template, so neither the binder template's retry nor its publisher connection applies.
     */
    static void producer(Object template, String destination) {
        if (!(template instanceof RabbitTemplate rabbit) || rabbit.getConnectionFactory() == null) {
            throw new UnsupportedOperationException("cannot verify the RabbitMQ producer binding of destination="
                    + destination + ": the binder exposes no RabbitTemplate");
        }
        new RabbitTemplate(rabbit.getConnectionFactory()).execute(channel -> {
            fanout(channel, destination);
            return null;
        });
    }

    private static void fanout(com.rabbitmq.client.Channel channel, String destination) throws java.io.IOException {
        channel.exchangeDeclarePassive(destination);
        // A passive declare ignores the type; an equivalent declare of the existing exchange fails with 406 instead.
        channel.exchangeDeclare(destination, "fanout", true, false, null);
    }
}
