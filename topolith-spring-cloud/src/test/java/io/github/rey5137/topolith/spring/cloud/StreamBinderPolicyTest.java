package io.github.rey5137.topolith.spring.cloud;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.cloud.stream.binder.Binder;
import org.springframework.cloud.stream.binder.BinderWrapper;
import org.springframework.cloud.stream.binder.ExtendedPropertiesBinder;
import org.springframework.cloud.stream.binder.test.TestChannelBinder;
import org.springframework.cloud.stream.binding.BindingService;
import org.springframework.expression.Expression;
import org.springframework.messaging.MessageChannel;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Tag("cloud-stream")
class StreamBinderPolicyTest {
    @ParameterizedTest
    @ValueSource(strings = {"ack", "nack", "timeout"})
    void ac_evt_29_rabbit_native_confirms_and_timeout_finish_on_sending_thread(String outcome) {
        var factory = mock(org.springframework.amqp.rabbit.connection.ConnectionFactory.class);
        when(factory.isPublisherConfirms()).thenReturn(true);
        var template = mock(RabbitTemplate.class);
        when(template.getConnectionFactory()).thenReturn(factory);
        when(template.getMessageConverter())
                .thenReturn(new org.springframework.amqp.support.converter.SimpleMessageConverter());
        var sendingThread = Thread.currentThread();
        org.mockito.Mockito.doAnswer(call -> {
            assertThat(Thread.currentThread()).isSameAs(sendingThread);
            var correlation = call.getArgument(3, org.springframework.amqp.rabbit.connection.CorrelationData.class);
            if (!outcome.equals("timeout")) {
                correlation.getFuture().complete(new org.springframework.amqp.rabbit.connection.CorrelationData
                        .Confirm(!outcome.equals("nack"), "rejected"));
            }
            return null;
        }).when(template).send(anyString(), anyString(), org.mockito.ArgumentMatchers.any(
                org.springframework.amqp.core.Message.class), org.mockito.ArgumentMatchers.any(
                org.springframework.amqp.rabbit.connection.CorrelationData.class));
        var endpoint = new org.springframework.integration.amqp.outbound.AmqpOutboundEndpoint(template);
        var beans = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        beans.registerSingleton("integrationEvaluationContext",
                new org.springframework.expression.spel.support.StandardEvaluationContext());
        endpoint.setBeanFactory(beans);
        endpoint.setExchangeName("orders");
        endpoint.setRoutingKey("");
        endpoint.setConfirmCorrelationExpressionString("#root");
        StreamBinderPolicy.customizeProducer(endpoint, "orders", Duration.ofMillis(50));
        endpoint.afterPropertiesSet();
        var message = org.springframework.messaging.support.MessageBuilder.withPayload("{}").build();
        long started = System.nanoTime();
        if (outcome.equals("ack")) { endpoint.handleMessage(message); }
        else {
            var failure = assertThatThrownBy(() -> endpoint.handleMessage(message));
            if (outcome.equals("timeout")) { failure.hasRootCauseInstanceOf(TimeoutException.class); }
            else { failure.hasRootCauseInstanceOf(org.springframework.amqp.AmqpException.class); }
        }
        assertThat(System.nanoTime() - started).isLessThan(Duration.ofSeconds(2).toNanos());
        org.mockito.Mockito.verify(template).setMandatory(false);
    }

    @Test void ac_evt_29_rabbit_requires_correlated_confirms_without_requiring_returns() {
        var factory = mock(org.springframework.amqp.rabbit.connection.ConnectionFactory.class);
        var template = new RabbitTemplate(factory);
        var endpoint = new org.springframework.integration.amqp.outbound.AmqpOutboundEndpoint(template);
        assertThatThrownBy(() -> StreamBinderPolicy.customizeProducer(endpoint, "orders", Duration.ofSeconds(30)))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("correlated publisher confirms");
        when(factory.isPublisherConfirms()).thenReturn(true);
        StreamBinderPolicy.customizeProducer(endpoint, "orders", Duration.ofSeconds(30));
        assertThat(ReflectionTestUtils.getField(endpoint, "waitForConfirm")).isEqualTo(true);
        assertThat(ReflectionTestUtils.getField(endpoint, "waitForConfirmTimeout")).isEqualTo(Duration.ofSeconds(30));
        assertThat(factory.isPublisherReturns()).isFalse();
    }

    @Test void ac_evt_36_rabbit_durable_group_disables_exhausting_binder_retry_and_requeues() {
        var producer = new org.springframework.cloud.stream.binder.rabbit.properties.RabbitProducerProperties();
        var consumer = new org.springframework.cloud.stream.binder.rabbit.properties.RabbitConsumerProperties();
        producer.setUseConfirmHeader(true);
        producer.setBatchingEnabled(true);
        producer.setExchangeType("topic");
        producer.setExchangeDurable(false);
        producer.setExchangeAutoDelete(true);
        consumer.setExchangeType("topic");
        consumer.setExchangeDurable(false);
        consumer.setExchangeAutoDelete(true);
        consumer.setAutoBindDlq(true);
        consumer.setRepublishToDlq(true);
        consumer.setRequeueRejected(false);
        consumer.setDurableSubscription(false);
        consumer.setPrefix("host-prefix-");
        var binder = mock(ExtendedPropertiesBinder.class);
        when(binder.getDefaultsPrefix()).thenReturn("spring.cloud.stream.rabbit.default");
        doReturn(producer).when(binder).getExtendedProducerProperties(anyString());
        doReturn(consumer).when(binder).getExtendedConsumerProperties(anyString());
        var bindings = bindings(binder);
        var properties = new org.springframework.cloud.stream.config.BindingServiceProperties();
        when(bindings.getBindingServiceProperties()).thenReturn(properties);
        StreamBinderPolicy.producer(bindings, "out", Duration.ofSeconds(30));
        assertThat(properties.getProducerProperties("out").isErrorChannelEnabled()).isTrue();
        StreamBinderPolicy.consumer(bindings, "in", () -> { throw new AssertionError("Kafka policy requested"); });
        assertThat(producer.isUseConfirmHeader()).isFalse();
        assertThat(producer.isBatchingEnabled()).isFalse();
        assertThat(consumer.isAutoBindDlq()).isFalse();
        assertThat(consumer.isRepublishToDlq()).isFalse();
        assertThat(consumer.isRequeueRejected()).isTrue();
        assertThat(consumer.isDurableSubscription()).isTrue();
        // D-200: the native AMQP adapter's exchange, so either adapter may declare it first.
        for (var exchange : java.util.List.of(
                new Object[] {producer.getExchangeType(), producer.isExchangeDurable(),
                        producer.isExchangeAutoDelete()},
                new Object[] {consumer.getExchangeType(), consumer.isExchangeDurable(),
                        consumer.isExchangeAutoDelete()})) {
            assertThat(exchange).containsExactly("fanout", true, false);
        }
        assertThat(consumer.getPrefix()).isEmpty();
        assertThat(consumer.getAcknowledgeMode()).isEqualTo(org.springframework.amqp.core.AcknowledgeMode.AUTO);
        assertThat(properties.getConsumerProperties("in").getMaxAttempts()).isEqualTo(1);
    }

    @Test void ac_evt_29_kafka_requires_broker_confirmation_with_native_deadlines() {
        var producer = new ProducerSettings();
        producer.configuration.put("compression.type", "gzip");
        var consumer = new ConsumerSettings();
        var bindings = kafkaBindings(producer, consumer);
        StreamBinderPolicy.producer(bindings, "out", Duration.ofSeconds(30));
        assertThat(producer.isSync()).isTrue();
        assertThat(producer.getSendTimeoutExpression().getValue(Long.class)).isEqualTo(30000L);
        assertThat(producer.configuration).containsAllEntriesOf(Map.of("acks", "all", "max.block.ms", "30000",
                "delivery.timeout.ms", "30000", "request.timeout.ms", "15000", "linger.ms", "0",
                "compression.type", "gzip"));
        assertThat(producer.configuration).containsEntry("key.serializer",
                "org.apache.kafka.common.serialization.ByteArraySerializer").containsEntry("value.serializer",
                "org.apache.kafka.common.serialization.ByteArraySerializer");
        StreamBinderPolicy.consumer(bindings, "in", () -> "unboundedKafkaHandler");
        assertThat(consumer.isEnableDlq()).isFalse();
        assertThat(consumer.getCommonErrorHandlerBeanName()).isEqualTo("unboundedKafkaHandler");
    }

    @Test void ac_evt_36_unverified_binder_is_rejected_before_binding() {
        var bindings = bindings(mock(Binder.class));
        assertThatThrownBy(() -> StreamBinderPolicy.consumer(bindings, "in", () -> "unboundedKafkaHandler"))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("no verified");
        assertThatThrownBy(() -> StreamBinderPolicy.producer(bindings, "out", Duration.ofSeconds(30)))
                .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("no verified");
    }

    /** D-206: only a broker that cannot be reached at all lets a publisher start; a rejecting broker fails it. */
    @Test void ac_evt_39_publisher_tolerates_only_an_unreachable_broker() {
        assertThat(StreamBinderPolicy.unreachable(new org.springframework.amqp.AmqpConnectException(
                new java.net.ConnectException("Connection refused")))).isTrue();
        assertThat(StreamBinderPolicy.unreachable(new org.springframework.amqp.AmqpIOException(
                new java.net.UnknownHostException("broker")))).isTrue();
        assertThat(StreamBinderPolicy.unreachable(new IllegalStateException(new TimeoutException()))).isTrue();
        assertThat(StreamBinderPolicy.unreachable(new org.springframework.amqp.AmqpIOException(
                new java.io.IOException("channel error; PRECONDITION_FAILED")))).isFalse();
        assertThat(StreamBinderPolicy.unreachable(new org.springframework.amqp.AmqpAuthenticationException(
                new IllegalStateException("ACCESS_REFUSED")))).isFalse();
        assertThat(StreamBinderPolicy.unreachable(new UnsupportedOperationException("no endpoint"))).isFalse();
    }

    @Test void ac_evt_39_failed_producer_binding_defers_only_an_unreachable_kafka_broker() throws Exception {
        var unreachable = late("org.apache.kafka.common.errors.TimeoutException: Timed out waiting for a node");
        assertThatThrownBy(() -> StreamBinderPolicy.verifyProducer(unreachable, false))
                .isInstanceOf(StreamBinderPolicy.Unreachable.class).hasMessageContaining("Timed out");
        assertThatThrownBy(() -> StreamBinderPolicy.verifyProducer(late(null), false))
                .isInstanceOf(StreamBinderPolicy.Unreachable.class);
        assertThatThrownBy(() -> StreamBinderPolicy.verifyProducer(unreachable, true))
                .isNotInstanceOf(StreamBinderPolicy.Unreachable.class).isInstanceOf(IllegalStateException.class);
        var refused = late("org.apache.kafka.common.errors.TopicAuthorizationException: Not authorized");
        assertThatThrownBy(() -> StreamBinderPolicy.verifyProducer(refused, false))
                .isNotInstanceOf(StreamBinderPolicy.Unreachable.class)
                .hasMessageContaining("would only retry it in the background");
        StreamBinderPolicy.verifyProducer(mock(org.springframework.cloud.stream.binder.Binding.class), false);
    }

    /** D-206 (Q2): binder internals the RabbitMQ check cannot read fail closed rather than skip the check. */
    @Test void ac_evt_39_rabbit_binding_check_fails_closed_on_unknown_binder_internals() {
        assertThatThrownBy(() -> RabbitBindingCheck.consumer(new Object(), "orders", "host.user"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("destination=orders, group=host.user").hasMessageContaining("connection factory");
        assertThatThrownBy(() -> RabbitBindingCheck.producer(null, "orders"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("destination=orders").hasMessageContaining("RabbitTemplate");
    }

    /** D-206: the native image can read the RabbitMQ binder's connection factory the binding check uses. */
    @Test void ac_evt_39_rabbit_binding_check_getter_is_hinted() {
        var hints = new RuntimeHints();
        new StreamRuntimeHints().registerHints(hints, getClass().getClassLoader());
        assertThat(org.springframework.aot.hint.predicate.RuntimeHintsPredicates.reflection()
                .onType(org.springframework.cloud.stream.binder.rabbit.RabbitMessageChannelBinder.class)
                .withMemberCategory(org.springframework.aot.hint.MemberCategory.INVOKE_PUBLIC_METHODS)).accepts(hints);
    }

    private static BindingService.LateBinding<?> late(String error) throws Exception {
        var constructor = BindingService.LateBinding.class.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return (BindingService.LateBinding<?>) constructor.newInstance("out", error, null, false, null);
    }

    @Test void ac_evt_28_optional_runtime_hints_do_not_require_either_binder() throws Exception {
        var hints = new RuntimeHints();
        try (var loader = new FilteredClassLoader("org.springframework.cloud.stream.binder.kafka",
                "org.springframework.kafka", "org.springframework.cloud.stream.binder.rabbit",
                "org.springframework.integration.amqp", "org.springframework.amqp")) {
            new StreamRuntimeHints().registerHints(hints, loader);
        }
        assertThat(hints.reflection().typeHints()).extracting(hint -> hint.getType().getName())
                .containsExactly("org.springframework.cloud.stream.binder.DefaultBinding");
    }

    @Test void ac_val_16_broker_family_follows_each_destinations_bound_binder() {
        var kafka = mock(ExtendedPropertiesBinder.class);
        when(kafka.getDefaultsPrefix()).thenReturn("spring.cloud.stream.kafka.default");
        var rabbit = mock(ExtendedPropertiesBinder.class);
        when(rabbit.getDefaultsPrefix()).thenReturn("spring.cloud.stream.rabbit.default");
        var test = mock(TestChannelBinder.class);
        var bindings = mock(BindingService.class);
        when(bindings.createBinderWrapper(isNull(), anyString(), eq(MessageChannel.class))).thenAnswer(call -> {
            String destination = call.getArgument(1);
            Binder<?, ?, ?> binder = destination.equals("orders") ? kafka
                    : destination.equals("receipts") ? rabbit : test;
            return new BinderWrapper(binder, destination, destination);
        });
        assertThat(StreamBinderPolicy.broker(bindings, "orders")).isEqualTo("kafka");
        assertThat(StreamBinderPolicy.broker(bindings, "receipts")).isEqualTo("amqp");
        assertThat(StreamBinderPolicy.broker(bindings, "test")).isEqualTo("in-memory");
    }

    static BindingService testBindings() { return bindings(mock(TestChannelBinder.class)); }

    static BindingService kafkaBindings(ProducerSettings producer, ConsumerSettings consumer) {
        var binder = mock(ExtendedPropertiesBinder.class);
        when(binder.getDefaultsPrefix()).thenReturn("spring.cloud.stream.kafka.default");
        doReturn(producer).when(binder).getExtendedProducerProperties(anyString());
        doReturn(consumer).when(binder).getExtendedConsumerProperties(anyString());
        return bindings(binder);
    }

    static BindingService bindings(Binder<?, ?, ?> binder) {
        var bindings = mock(BindingService.class);
        when(bindings.createBinderWrapper(isNull(), anyString(), eq(MessageChannel.class)))
                .thenAnswer(call -> new BinderWrapper(binder, call.getArgument(1), call.getArgument(1)));
        return bindings;
    }

    public static final class ProducerSettings {
        private boolean sync;
        private Expression sendTimeoutExpression;
        private Map<String, String> configuration = new HashMap<>();
        public boolean isSync() { return sync; }
        public void setSync(boolean value) { sync = value; }
        public Expression getSendTimeoutExpression() { return sendTimeoutExpression; }
        public void setSendTimeoutExpression(Expression value) { sendTimeoutExpression = value; }
        public Map<String, String> getConfiguration() { return configuration; }
        public void setConfiguration(Map<String, String> value) { configuration = value; }
    }

    public static final class ConsumerSettings {
        private boolean enableDlq = true;
        private String commonErrorHandlerBeanName;
        public String getCommonErrorHandlerBeanName() { return commonErrorHandlerBeanName; }
        public void setCommonErrorHandlerBeanName(String value) { commonErrorHandlerBeanName = value; }
        public boolean isEnableDlq() { return enableDlq; }
        public void setEnableDlq(boolean value) { enableDlq = value; }
    }
}
