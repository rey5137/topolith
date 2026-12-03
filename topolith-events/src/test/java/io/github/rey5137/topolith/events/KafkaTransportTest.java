package io.github.rey5137.topolith.events;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import static io.github.rey5137.topolith.events.BrokerTestSupport.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class KafkaTransportTest {
    @Test void ac_evt_18_adapters_report_constant_broker_families() {
        var kafka = new TopolithKafkaAutoConfiguration.KafkaTransport(new Template(), null);
        var amqp = new TopolithAmqpAutoConfiguration.AmqpTransport(
                new org.springframework.amqp.rabbit.core.RabbitTemplate(
                        new org.springframework.amqp.rabbit.connection.CachingConnectionFactory()));
        assertThat(kafka.broker("orders")).isEqualTo("kafka");
        assertThat(kafka.broker("receipts")).isEqualTo("kafka");
        assertThat(amqp.broker("orders")).isEqualTo("amqp");
        assertThat(amqp.broker("receipts")).isEqualTo("amqp");
    }

    static final EventTransport.Envelope ENVELOPE = new EventTransport.Envelope(
            "payment.api.OrderPlaced", "payment", "{ \"id\":7 }", Map.of("trace", "captured"));

    static final class Template extends KafkaTemplate<String, String> {
        ProducerRecord<String, String> record;
        RuntimeException failure;
        final CompletableFuture<SendResult<String, String>> result = new CompletableFuture<>();
        Template() { super(new DefaultKafkaProducerFactory<>(Map.of())); }
        @Override public CompletableFuture<SendResult<String, String>> send(ProducerRecord<String, String> value) {
            record = value;
            if (failure != null) { throw failure; }
            return result;
        }
    }

    @Test void ac_evt_16_send_preserves_payload_and_context_and_waits_for_broker_result() throws Exception {
        var template = new Template();
        var transport = new TopolithKafkaAutoConfiguration.KafkaTransport(template, null);
        assertThat(transport.broker("orders")).isEqualTo("kafka");
        var sent = transport.send("orders", ENVELOPE).toCompletableFuture();
        assertThat(sent).isNotDone();
        assertThat(template.record.topic()).isEqualTo("orders");
        var headers = new java.util.LinkedHashMap<String, String>();
        template.record.headers().forEach(header -> headers.put(header.key(),
                new String(header.value(), StandardCharsets.UTF_8)));
        assertThat(EnvelopeHeaders.decode(template.record.value(), headers)).isEqualTo(ENVELOPE);
        template.result.complete(null);
        sent.get(5, TimeUnit.SECONDS);
    }

    @Test void ac_evt_35_failed_send_never_reports_success() {
        for (boolean synchronous : List.of(true, false)) {
            var template = new Template();
            var failure = new IllegalStateException("send failed");
            if (synchronous) { template.failure = failure; }
            else { template.result.completeExceptionally(failure); }
            var transport = new TopolithKafkaAutoConfiguration.KafkaTransport(template, null);
            assertThatThrownBy(() -> transport.send("orders", ENVELOPE).toCompletableFuture().join())
                    .hasCause(failure);
        }
    }

    @Test void ac_evt_34_35_group_and_commit_wait_for_success_beyond_default_retries() throws Exception {
        var consumer = new MockConsumer<String, String>("earliest");
        var partition = new TopicPartition("orders", 0);
        var polls = new AtomicInteger();
        consumer.updateBeginningOffsets(Map.of(partition, 0L));
        consumer.updateEndOffsets(Map.of(partition, 1L));
        consumer.schedulePollTask(() -> {
            consumer.rebalance(List.of(partition));
            scheduleRecord(consumer, partition, polls);
        });
        var factory = new DefaultKafkaConsumerFactory<String, String>(
                Map.of(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, true)) {
            @Override public Consumer<String, String> createConsumer(String group, String prefix,
                    String suffix, Properties properties) {
                assertThat(group).isEqualTo("host.user");
                assertThat(properties.getProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG)).isEqualTo("false");
                return consumer;
            }
        };
        var transport = new TopolithKafkaAutoConfiguration.KafkaTransport(new Template(), factory);
        var attempts = new AtomicInteger();
        var allow = new AtomicBoolean();
        var subscription = new EventTransport.Subscription(ENVELOPE.eventType(), "orders", "user", "host");
        var handle = BrokerTestSupport.subscribe(transport, subscription,
                envelope -> {
                    assertThat(envelope).isEqualTo(ENVELOPE);
                    attempts.incrementAndGet();
                    if (!allow.get()) { throw new ClassCastException("inbound transaction failed"); }
                });
        try {
            await(() -> attempts.get() >= 12);
            var before = consumer.committed(Set.of(partition), Duration.ofSeconds(1)).get(partition);
            assertThat(before == null || before.offset() == 0).isTrue();
            allow.set(true);
            await(() -> {
                var committed = consumer.committed(Set.of(partition), Duration.ofSeconds(1)).get(partition);
                return committed != null && committed.offset() == 1;
            });
        } finally { handle.close(); handle.close(); }
        assertThat(consumer.closed()).isTrue();
        assertThat(polls.get()).isLessThan(2000);
    }

    private static void scheduleRecord(MockConsumer<String, String> consumer, TopicPartition partition,
            AtomicInteger polls) {
        consumer.schedulePollTask(() -> {
            if (polls.incrementAndGet() >= 2000) { throw new IllegalStateException("poll watchdog expired"); }
            if (!consumer.paused().contains(partition) && consumer.position(partition) == 0) {
                var record = new ConsumerRecord<String, String>(partition.topic(), 0, 0, null, ENVELOPE.payload());
                EnvelopeHeaders.encode(ENVELOPE).forEach((key, value) ->
                        record.headers().add(key, value.getBytes(StandardCharsets.UTF_8)));
                consumer.addRecord(record);
            }
            try { Thread.sleep(25); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            scheduleRecord(consumer, partition, polls);
        });
    }
}
