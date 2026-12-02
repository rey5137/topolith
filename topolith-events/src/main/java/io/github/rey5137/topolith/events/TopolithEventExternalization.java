package io.github.rey5137.topolith.events;

import java.util.Map;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.boot.internal.EventExternalizationSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.modulith.events.EventExternalizationConfiguration;
import org.springframework.modulith.events.RoutingTarget;

/** Composition hook that preserves Topolith's placement selection and captured publication context. */
@Incubating
@ConditionalOnClass(EventExternalizationConfiguration.class)
public final class TopolithEventExternalization {
    private final EventExternalizationSource source;

    public TopolithEventExternalization(EventExternalizationSource source) { this.source = source; }

    public EventExternalizationConfiguration configuration() {
        return compose(EventExternalizationConfiguration.disabled());
    }

    /** Adds host event selection without replacing Topolith's routing or re-externalizing inbound events. */
    public EventExternalizationConfiguration compose(EventExternalizationConfiguration host) {
        return new Composed(this, java.util.Objects.requireNonNull(host));
    }

    boolean owns(EventExternalizationConfiguration configuration) {
        return configuration instanceof Composed composed && composed.owner == this;
    }

    private record Composed(TopolithEventExternalization owner, EventExternalizationConfiguration host)
            implements EventExternalizationConfiguration {
        private boolean envelope(Object event) { return event instanceof Envelope; }
        @Override public boolean supports(Object event) {
            if (event instanceof Envelope value) {
                return owner.source.publishes(value.publisherModule(), value.eventType());
            }
            return host.supports(event);
        }
        @Override public Object map(Object event) { return envelope(event) ? event : host.map(event); }
        @Override public RoutingTarget determineTarget(Object event) {
            return event instanceof Envelope value
                    ? RoutingTarget.forTarget(owner.source.destination(value.eventType())).withoutKey()
                    : host.determineTarget(event);
        }
        @Override public Map<String, Object> getHeadersFor(Object event) {
            return event instanceof Envelope value ? Map.copyOf(value.headers()) : host.getHeadersFor(event);
        }
        @Override public boolean serializeExternalization() { return host.serializeExternalization(); }
    }
}
