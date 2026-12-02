package io.github.rey5137.topolith.spring.boot;

import io.github.rey5137.topolith.spring.boot.internal.InboundEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.json.JsonMapper;

/** An adapter acknowledges only after this method returns, after the independent local transaction commits. */
final class EventInbound {
    private final EventTransportRuntime runtime;
    private final ApplicationEventPublisher publisher;
    private final JsonMapper mapper;
    private final ContextPropagation propagation;
    private final TransactionTemplate transaction;

    EventInbound(EventTransportRuntime runtime, ApplicationEventPublisher publisher, JsonMapper mapper,
            ContextPropagation propagation, PlatformTransactionManager manager) {
        this.runtime = runtime;
        this.publisher = publisher;
        this.mapper = mapper;
        this.propagation = propagation;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void accept(EventTransport.Subscription subscription, EventTransport.Envelope envelope) {
        if (!runtime.subscriptions().contains(subscription) || !subscription.eventType().equals(envelope.eventType())
                || !envelope.publisherModule().equals(runtime.events().publishers().get(envelope.eventType()))) {
            throw new IllegalArgumentException("Event envelope does not match its subscription");
        }
        Class<?> type = ClassUtils.resolveClassName(subscription.eventType(), runtime.classLoader());
        Object payload = mapper.readValue(envelope.payload(), type);
        try (var ignored = EventContext.open(propagation, envelope.headers(), subscription.listeningModule())) {
            transaction.executeWithoutResult(status -> publisher.publishEvent(
                    new InboundEvent<>(this, payload, subscription.listeningModule())));
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot restore inbound event context", failure);
        }
    }
}
