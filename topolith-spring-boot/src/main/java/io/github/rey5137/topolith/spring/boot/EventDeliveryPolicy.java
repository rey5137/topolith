package io.github.rey5137.topolith.spring.boot;

import java.util.Map;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.EventValuePolicy;
import io.github.rey5137.topolith.spring.boot.internal.InboundEvent;
import io.github.rey5137.topolith.spring.boot.internal.OutboundEvent;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.PayloadApplicationEvent;

/** Selects placement before Spring registers an after-commit callback or Modulith records a publication. */
final class EventDeliveryPolicy {
    private final ConfigurableListableBeanFactory beans;

    EventDeliveryPolicy(ConfigurableListableBeanFactory beans) { this.beans = beans; }

    boolean accepts(String bean, ApplicationEvent event, boolean externalizer) {
        if (event instanceof Delivery) { return true; } // A direct listener-id resubmission is already selected.
        Object payload = payload(event);
        var runtime = beans.getBean(EventTransportRuntime.class);
        if (externalizer) {
            if (event instanceof InboundEvent<?>) { return false; }
            return event instanceof OutboundEvent || payload instanceof EventTransport.Envelope
                    || !runtime.events().publishers().containsKey(payload.getClass().getName());
        }
        if (event instanceof OutboundEvent || payload instanceof EventTransport.Envelope) { return false; }
        String owner = owner(bean);
        if (event instanceof InboundEvent<?> inbound) { return inbound.listeningModule().equals(owner); }
        String publisher = runtime.events().publishers().get(payload.getClass().getName());
        if (publisher == null) { return true; }
        Mode publishingMode = runtime.events().topology().mode(publisher);
        if (publishingMode == Mode.NONE) { return false; }
        if (owner == null || publisher.equals(owner)) { return true; }
        return publishingMode == Mode.INTERNAL && runtime.events().topology().mode(owner) == Mode.INTERNAL;
    }

    ApplicationEvent delivery(String bean, ApplicationEvent event) {
        if (event instanceof Delivery) { return event; }
        Object payload = payload(event);
        if (!(event instanceof InboundEvent<?>) && !(event instanceof OutboundEvent)) {
            EventValuePolicy copies = beans.getBeanProvider(EventValuePolicy.class).getIfAvailable();
            if (copies != null) { payload = copies.copy(event, payload); }
        }
        ContextPropagation propagation = propagation();
        String module = owner(bean);
        if (module == null && payload instanceof EventTransport.Envelope envelope) {
            module = envelope.publisherModule();
        }
        ApplicationEvent invocation = event;
        if (payload != payload(event)) {
            invocation = payload instanceof ApplicationEvent applicationEvent ? applicationEvent
                    : new PayloadApplicationEvent<>(event.getSource(), payload);
        }
        return new Delivery<>(event, payload, invocation, propagation == null ? Map.of() : propagation.headers(),
                module == null ? "host" : module);
    }

    ApplicationEvent invocation(ApplicationEvent event) {
        return event instanceof Delivery<?> delivery ? delivery.invocation : event;
    }

    AutoCloseable context(ApplicationEvent event) {
        Delivery<?> delivery = (Delivery<?>) event;
        return EventContext.open(propagation(), delivery.headers, delivery.module);
    }

    private ContextPropagation propagation() {
        return beans.getBeanProvider(ContextPropagation.class).getIfAvailable();
    }

    private String owner(String bean) {
        if (!beans.containsBean(TopologyResolver.RESOLUTION_BEAN) || !beans.containsBeanDefinition(bean)) {
            return null;
        }
        return beans.getBean(TopologyResolver.RESOLUTION_BEAN, TopologyResolver.Resolution.class)
                .definitionOwner(beans.getBeanDefinition(bean)).orElse(null);
    }

    static Object payload(ApplicationEvent event) {
        return event instanceof PayloadApplicationEvent<?> value ? value.getPayload() : event;
    }

    private static final class Delivery<T> extends PayloadApplicationEvent<T> {
        private final ApplicationEvent invocation;
        private final Map<String, String> headers;
        private final String module;

        Delivery(ApplicationEvent source, T payload, ApplicationEvent invocation,
                Map<String, String> headers, String module) {
            super(source, payload);
            this.invocation = invocation;
            this.headers = headers;
            this.module = module;
        }
    }
}
