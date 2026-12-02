package io.github.rey5137.topolith.spring.cloud;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.spring.boot.CloudStreamHost;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderPlaced;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.cloud.stream.binding.BindingService;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("cloud-stream")
class CloudStreamConfirmationTest {
    @Test void ac_evt_29_channel_acceptance_followed_by_broker_rejection_keeps_publication_failed() throws Exception {
        var producer = new StreamBinderPolicyTest.ProducerSettings();
        var bindings = StreamBinderPolicyTest.kafkaBindings(producer, new StreamBinderPolicyTest.ConsumerSettings());
        var bridge = mock(StreamBridge.class);
        var accepted = new CountDownLatch(1);
        var confirmation = new CompletableFuture<Void>();
        when(bridge.send(anyString(), any())).thenAnswer(call -> {
            accepted.countDown();
            // An asynchronous producer would return now and lose the subsequent broker rejection.
            if (producer.isSync()) {
                try {
                    confirmation.get(producer.getSendTimeoutExpression().getValue(Long.class), TimeUnit.MILLISECONDS);
                }
                catch (Exception failure) { throw new IllegalStateException("broker rejected", failure); }
            }
            return true;
        });
        CloudStreamHost.runner("internal", "none").withInitializer(context ->
                ((GenericApplicationContext) context).registerBean("confirmationStub", BeanPostProcessor.class,
                        () -> new BeanPostProcessor() {
                            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                                if (bean instanceof BindingService) { return bindings; }
                                if (bean instanceof StreamBridge) { return bridge; }
                                return bean;
                            }
                        })).run(context -> {
                            assertThat(context).hasNotFailed();
                            var transaction = new TransactionTemplate(
                                    context.getBean(PlatformTransactionManager.class));
                            transaction.executeWithoutResult(status ->
                                    context.publishEvent(new OrderPlaced("rejected")));
                            assertThat(accepted.await(5, TimeUnit.SECONDS)).isTrue();
                            var repository = context.getBean(EventPublicationRepository.class);
                            assertThat(repository.findIncompletePublications()).hasSize(1);
                            var properties = context.getBean(
                                    org.springframework.cloud.stream.config.BindingServiceProperties.class);
                            assertThat(properties.getProducerProperties(
                                    TopolithStreamAutoConfiguration.StreamTransport.outputBinding(CloudStreamHost.TYPE))
                                    .isErrorChannelEnabled()).isFalse();
                            confirmation.completeExceptionally(new IllegalStateException("late broker rejection"));
                            await(() -> !repository.findFailedPublications(
                                    EventPublicationRepository.FailedCriteria.ALL).isEmpty());
                            assertThat(repository.findIncompletePublications()).hasSize(1);
                            doReturn(true).when(bridge).send(anyString(), any());
                            context.getBean(IncompleteEventPublications.class)
                                    .resubmitIncompletePublications(ignored -> true);
                            await(() -> repository.findIncompletePublications().isEmpty());
                            verify(bridge, times(2)).send(anyString(), any());
                        });
    }

    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) { Thread.sleep(10); }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
