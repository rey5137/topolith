package io.github.rey5137.topolith.spring.test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.EventValuePolicy;
import io.github.rey5137.topolith.spring.boot.internal.InboundEvent;
import io.github.rey5137.topolith.spring.boot.internal.OutboundEvent;
import io.github.rey5137.topolith.core.Topology;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.ResolvableType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Captures detached local values and tracks the published original for post-publication mutation (D-189). */
final class EventByValue implements GenericApplicationListener, EventValuePolicy {
    private final ConfigurableListableBeanFactory beans;
    private final ByValueRecorder recorder;
    private final Set<String> warned = new HashSet<>();
    private ByValueSerializer serializer;
    private final Map<ApplicationEvent, Object> snapshots =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    EventByValue(ConfigurableListableBeanFactory beans, ByValueRecorder recorder) {
        this.beans = beans;
        this.recorder = recorder;
    }

    @Override
    public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }

    @Override
    public boolean supportsAsyncExecution() { return false; }

    @Override
    public boolean supportsEventType(ResolvableType type) {
        Class<?> raw = type.getRawClass();
        return raw != null && ApplicationEvent.class.isAssignableFrom(raw);
    }

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        if (event instanceof InboundEvent<?>
                || event instanceof OutboundEvent) { return; }
        Map<String, String> publishers = publishers();
        if (publishers.isEmpty()) { return; }
        ByValueSerializer codec = serializer();
        Object value = event instanceof PayloadApplicationEvent<?> payload ? payload.getPayload() : event;
        String type = value.getClass().getName();
        String module = publishers.get(type);
        if (module == null) { return; }
        String path;
        ByValueSerializer.Copy detached = null;
        try {
            detached = codec.copy(value, value.getClass());
            path = ByValueJson.diff(detached.tree(), codec.tree(detached.copy(), value.getClass()), "$");
        } catch (RuntimeException failure) {
            path = "$";
            if (failure instanceof JacksonException jackson) {
                for (var part : jackson.getPath()) {
                    if (part.getPropertyName() != null) { path += "." + part.getPropertyName(); }
                    else if (part.getIndex() >= 0) { path += "[" + part.getIndex() + "]"; }
                }
            }
        }
        if (path == null) {
            snapshots.put(event, detached.copy());
            recorder.keep(module, new ByValueRecorder.Kept("event " + type, value, value.getClass(),
                    detached.tree(), codec));
            return;
        }
        if (recorder.warning()) {
            synchronized (warned) {
                if (warned.add(type + ":" + path)) { recorder.warning(module, "event " + type, path); }
            }
            return;
        }
        throw recorder.record(new AssertionError("TL0070: Publisher module '" + module + "', event '" + type
                + "' does not survive the JSON round trip at " + path));
    }

    @Override
    public Object copy(ApplicationEvent event, Object payload) {
        Object snapshot = snapshots.get(event);
        return snapshot == null ? payload : serializer().copy(snapshot, snapshot.getClass()).copy();
    }

    private Map<String, String> publishers() {
        Map<String, String> result = new TreeMap<>();
        if (!beans.containsSingleton("topolithTopology")) { return result; }
        Topology topology = beans.getBean("topolithTopology", Topology.class);
        for (String id : topology.known()) {
            if (topology.mode(id) != Mode.INTERNAL && topology.mode(id) != Mode.LOOPBACK) { continue; }
            topology.graph().module(id).orElseThrow().publishes().forEach(type -> result.put(type, id));
        }
        return result;
    }

    private synchronized ByValueSerializer serializer() {
        if (serializer == null) {
            try {
                var mappers = beans.getBeanProvider(JsonMapper.class).stream().toList();
                if (mappers.size() != 1) {
                    throw new IllegalStateException("Event by-value parity needs exactly one host JsonMapper bean");
                }
                serializer = new JsonMapperSerializer(mappers.get(0));
            } catch (LinkageError failure) {
                throw new IllegalStateException("Event by-value parity needs the host JsonMapper bean");
            }
        }
        return serializer;
    }
}
