package io.github.rey5137.topolith.spring.boot;

import java.util.Map;

import io.github.rey5137.topolith.spring.boot.internal.InboundEvent;
import io.github.rey5137.topolith.spring.boot.internal.OutboundEvent;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.ResolvableType;
import tools.jackson.databind.json.JsonMapper;

/** Capture happens synchronously on the publishing thread, before any after-commit externalizer (D-191). */
final class EventPublicationCapture implements GenericApplicationListener {
    private final ConfigurableListableBeanFactory beans;
    private final ApplicationEventPublisher publisher;

    EventPublicationCapture(ConfigurableListableBeanFactory beans, ApplicationEventPublisher publisher) {
        this.beans = beans;
        this.publisher = publisher;
    }

    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE + 1; }
    @Override public boolean supportsAsyncExecution() { return false; }
    @Override public boolean supportsEventType(ResolvableType eventType) { return true; }

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        if (event instanceof InboundEvent<?> || event instanceof OutboundEvent
                || !beans.containsBean("topolithEventTransportRuntime")) { return; }
        var runtime = beans.getBean(EventTransportRuntime.class);
        Object payload = EventDeliveryPolicy.payload(event);
        String type = payload.getClass().getName();
        String module = runtime.events().publishers().get(type);
        if (module == null || !runtime.events().topology().internal().contains(module)) { return; }
        if (!runtime.resolved()) {
            if (beans.getBeanNamesForType(EventTransport.class, false, false).length == 0) { return; }
            // D-203: its in-process copy may already be suppressed, so dropping it here would lose it silently.
            throw new IllegalStateException("Event '" + type + "' from internal module '" + module
                    + "' was published before the event transport was resolved; publish it after startup.");
        }
        if (runtime.transport() == null) { return; }
        JsonMapper mapper = beans.getBean(JsonMapper.class);
        ContextPropagation context = beans.getBeanProvider(ContextPropagation.class).getIfAvailable();
        var envelope = new EventTransport.Envelope(type, module, mapper.writeValueAsString(payload),
                context == null ? Map.of() : context.headers());
        publisher.publishEvent(new OutboundEvent(runtime.transport(), runtime.destination(type), envelope));
    }
}
