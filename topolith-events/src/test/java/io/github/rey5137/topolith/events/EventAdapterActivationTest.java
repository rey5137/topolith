package io.github.rey5137.topolith.events;

import java.util.Map;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.EventRegistryHost;
import io.github.rey5137.topolith.core.TopolithException;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.rabbitmq.autoconfigure.RabbitAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import static org.assertj.core.api.Assertions.assertThat;

class EventAdapterActivationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(
            AutoConfigurations.of(TopolithModulithAutoConfiguration.class, TopolithKafkaAutoConfiguration.class,
                    TopolithAmqpAutoConfiguration.class));

    @Test void ac_build_27_boot_kafka_template_activates_the_kafka_transport() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                KafkaAutoConfiguration.class, TopolithKafkaAutoConfiguration.class))
                .run(context -> assertThat(context).hasNotFailed()
                        .hasSingleBean(KafkaTemplate.class)
                        .hasSingleBean(EventTransport.class));
    }

    @Test void ac_evt_40_boot_rabbit_template_activates_the_amqp_transport() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                RabbitAutoConfiguration.class, TopolithAmqpAutoConfiguration.class))
                .run(context -> assertThat(context).hasNotFailed()
                        .hasSingleBean(RabbitTemplate.class)
                        .hasSingleBean(EventTransport.class));
    }

    @Test void ac_build_27_adapters_activate_with_their_libraries() {
        runner.run(context -> assertThat(context).hasNotFailed()
                .hasSingleBean(TopolithModulithAutoConfiguration.class)
                .hasSingleBean(TopolithKafkaAutoConfiguration.class)
                .hasSingleBean(TopolithAmqpAutoConfiguration.class));
    }

    @Test void ac_build_27_broker_infrastructure_is_required() {
        runner.run(context -> assertThat(context).doesNotHaveBean(EventTransport.class));
    }

    @Test void ac_build_27_both_brokers_register_without_picking_a_provider() {
        var producer = new DefaultKafkaProducerFactory<String, String>(Map.of());
        var connection = new CachingConnectionFactory("127.0.0.1", 1);
        try {
            runner.withBean(KafkaTemplate.class, () -> new KafkaTemplate<>(producer))
                    .withBean(ConsumerFactory.class, () -> new DefaultKafkaConsumerFactory<String, String>(Map.of()))
                    .withBean(RabbitTemplate.class, () -> new RabbitTemplate(connection)).run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context.getBeansOfType(EventTransport.class))
                                .containsOnlyKeys("topolithKafkaEventTransport", "topolithAmqpEventTransport");
                        assertThat(context.getBeansOfType(EventTransport.class).values())
                                .allMatch(EventTransport::supportsInbound);
                    });
        } finally { producer.destroy(); connection.destroy(); }
    }

    @Test void ac_build_27_modulith_absence_disables_only_modulith() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.modulith")).run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(TopolithModulithAutoConfiguration.class)
                        .hasSingleBean(TopolithKafkaAutoConfiguration.class)
                        .hasSingleBean(TopolithAmqpAutoConfiguration.class));
    }

    @Test void ac_build_27_modulith_core_absence_disables_modulith() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.modulith.events.core")).run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(TopolithModulithAutoConfiguration.class));
    }

    @Test void ac_build_27_kafka_absence_disables_only_kafka() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.kafka")).run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(TopolithKafkaAutoConfiguration.class)
                        .hasSingleBean(TopolithModulithAutoConfiguration.class)
                        .hasSingleBean(TopolithAmqpAutoConfiguration.class));
    }

    @Test void ac_build_27_amqp_absence_disables_only_amqp() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.amqp")).run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(TopolithAmqpAutoConfiguration.class)
                        .hasSingleBean(TopolithModulithAutoConfiguration.class)
                        .hasSingleBean(TopolithKafkaAutoConfiguration.class));
    }

    @Test void ac_build_27_all_optional_libraries_can_be_absent() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.modulith", "org.springframework.kafka",
                "org.springframework.amqp")).run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(TopolithModulithAutoConfiguration.class)
                        .doesNotHaveBean(TopolithKafkaAutoConfiguration.class)
                        .doesNotHaveBean(TopolithAmqpAutoConfiguration.class));
    }

    @Test void ac_evt_26_kafka_publisher_without_modulith_raises_tl0074() {
        var producer = new DefaultKafkaProducerFactory<String, String>(Map.of());
        try {
            withoutModulith("internal").withBean(KafkaTemplate.class, () -> new KafkaTemplate<>(producer))
                    .withBean(ConsumerFactory.class, () -> new DefaultKafkaConsumerFactory<>(Map.of()))
                    .run(context -> assertThat(context.getStartupFailure())
                            .isInstanceOf(TopolithException.class).hasMessageContaining("TL0074:")
                            .hasMessageContaining("payment").hasMessageContaining("Spring Modulith is missing")
                            .hasMessageContaining("persistent Event Publication Registry"));
        } finally { producer.destroy(); }
    }

    @Test void ac_evt_30_none_publisher_needs_no_registry_without_modulith() {
        var producer = new DefaultKafkaProducerFactory<String, String>(Map.of());
        try {
            withoutModulith("none").withBean(KafkaTemplate.class, () -> new KafkaTemplate<>(producer))
                    .withBean(ConsumerFactory.class, () -> new DefaultKafkaConsumerFactory<>(Map.of()))
                    .run(context -> assertThat(context).hasNotFailed()
                            .doesNotHaveBean("topolithEventExternalizer"));
        } finally { producer.destroy(); }
    }

    @Test void ac_evt_26_internal_publisher_without_transport_needs_no_registry() {
        withoutModulith("internal").run(context -> assertThat(context).hasNotFailed());
    }

    private ApplicationContextRunner withoutModulith(String mode) {
        return EventRegistryHost.publisher(mode).withConfiguration(AutoConfigurations.of(
                TopolithKafkaAutoConfiguration.class, TopolithModulithAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader("org.springframework.modulith"));
    }
}
