package io.github.rey5137.topolith.spring.cloud;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.events.TopolithAmqpAutoConfiguration;
import io.github.rey5137.topolith.events.TopolithKafkaAutoConfiguration;
import io.github.rey5137.topolith.spring.boot.CloudStreamHost;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.boot.EventTransport.Subscription;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import static io.github.rey5137.topolith.spring.boot.CloudStreamHost.TYPE;
import static org.assertj.core.api.Assertions.assertThat;

/** The broker settings and hosts shared by the delivery and cross-adapter contracts. */
abstract class CloudStreamTransportHosts {
    enum Adapter { KAFKA, AMQP, STREAM_KAFKA, STREAM_RABBIT, STREAM_TEST }

    @Container static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.12.14-management")
            .withStartupTimeout(Duration.ofSeconds(60));
    @Container static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1")
            .withStartupTimeout(Duration.ofSeconds(60));
    static final String HOST = "host";
    CachingConnectionFactory connection;
    Admin admin;

    @BeforeEach void connect() {
        connection = new CachingConnectionFactory(RABBIT.getHost(), RABBIT.getAmqpPort());
        connection.setUsername(RABBIT.getAdminUsername());
        connection.setPassword(RABBIT.getAdminPassword());
        connection.setConnectionTimeout(10_000);
        connection.getRabbitConnectionFactory().setChannelRpcTimeout(10_000);
        admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 10_000,
                AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000));
    }

    @AfterEach void disconnect() {
        if (connection != null) { connection.destroy(); }
        if (admin != null) { admin.close(Duration.ofSeconds(5)); }
    }

    static Envelope envelope(String id) {
        return new Envelope(TYPE, "payment", "{\"id\":\"" + id + "\"}",
                Map.of("Topolith-Mdc-trace", "cross-trace", "tenant/id", "t-1"));
    }

    static List<Envelope> envelopes(int count) {
        return java.util.stream.IntStream.range(0, count).mapToObj(id -> envelope(Integer.toString(id))).toList();
    }

    static Subscription subscription(String destination) {
        return new Subscription(TYPE, destination, "user", HOST);
    }

    String topic() throws Exception {
        String topic = "orders-" + UUID.randomUUID();
        admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(10, TimeUnit.SECONDS);
        return topic;
    }

    interface Body { void run(EventTransport transport) throws Exception; }

    void nativeAmqp(Body body) throws Exception { run(Adapter.AMQP, body); }
    void nativeKafka(Body body) throws Exception { run(Adapter.KAFKA, body); }
    void cloudStreamAmqp(Body body) throws Exception { run(Adapter.STREAM_RABBIT, body); }
    void cloudStreamKafka(Body body) throws Exception { run(Adapter.STREAM_KAFKA, body); }

    void run(Adapter adapter, Body body) throws Exception {
        runner(adapter).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EventTransport.class);
            body.run(context.getBean(EventTransport.class));
        });
    }

    ApplicationContextRunner runner(Adapter adapter) throws Exception {
        return switch (adapter) {
            case KAFKA -> kafkaRunner();
            case AMQP -> new ApplicationContextRunner()
                    .withBean(RabbitTemplate.class, () -> new RabbitTemplate(connection))
                    .withConfiguration(AutoConfigurations.of(TopolithAmqpAutoConfiguration.class));
            case STREAM_RABBIT -> CloudStreamHost.rabbitRunner("none", "none",
                    "spring.rabbitmq.host=" + RABBIT.getHost(),
                    "spring.rabbitmq.port=" + RABBIT.getAmqpPort(),
                    "spring.rabbitmq.username=" + RABBIT.getAdminUsername(),
                    "spring.rabbitmq.password=" + RABBIT.getAdminPassword(),
                    "spring.rabbitmq.publisher-confirm-type=correlated",
                    "spring.cloud.stream.default.consumer.back-off-initial-interval=10",
                    "spring.cloud.stream.default.consumer.back-off-max-interval=10");
            case STREAM_KAFKA -> CloudStreamHost.kafkaRunner("none", "none",
                    "spring.cloud.stream.kafka.binder.brokers=" + KAFKA.getBootstrapServers(),
                    "spring.cloud.stream.kafka.binder.auto-create-topics=false",
                    "spring.cloud.stream.default.consumer.back-off-initial-interval=10");
            case STREAM_TEST -> CloudStreamHost.runner("none", "none");
        };
    }

    private ApplicationContextRunner kafkaRunner() {
        var producers = new DefaultKafkaProducerFactory<String, String>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class));
        var consumers = new DefaultKafkaConsumerFactory<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class));
        return new ApplicationContextRunner()
                .withBean(DefaultKafkaProducerFactory.class, () -> producers)
                .withBean(KafkaTemplate.class, () -> new KafkaTemplate<>(producers))
                .withBean(org.springframework.kafka.core.ConsumerFactory.class, () -> consumers)
                .withConfiguration(AutoConfigurations.of(TopolithKafkaAutoConfiguration.class));
    }
}
