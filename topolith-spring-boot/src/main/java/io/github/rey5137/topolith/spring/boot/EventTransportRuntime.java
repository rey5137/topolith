package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.EventDeliveryDurability;
import io.github.rey5137.topolith.spring.boot.internal.TestEventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EventSubscriptionLifecycle;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** Resolves the transport and validates all crossings before any adapter subscribes (D-182, D-190). */
final class EventTransportRuntime implements SmartInitializingSingleton, SmartLifecycle, ApplicationContextAware,
        io.github.rey5137.topolith.spring.boot.internal.EventExternalizationSource {
    static final String TRANSPORT = "topolith.events.transport";
    private static final String MODULITH_REGISTRY = "org.springframework.modulith.events.core.EventPublicationRegistry";
    private final ConfigurableListableBeanFactory beans;
    private final Environment environment;
    private final EventTopology events;
    private EventTransport transport;
    private List<EventTransport.Subscription> subscriptions = List.of();
    private AutoCloseable handle;
    private java.util.concurrent.atomic.AtomicBoolean accepting = new java.util.concurrent.atomic.AtomicBoolean();
    private ApplicationContext context;
    private boolean running;
    private volatile boolean resolved;

    EventTransportRuntime(ConfigurableListableBeanFactory beans, Environment environment, Topology topology) {
        this(beans, environment, EventTopology.discover(beans, topology));
    }

    EventTransportRuntime(ConfigurableListableBeanFactory beans, Environment environment, EventTopology events) {
        this.beans = beans;
        this.environment = environment;
        this.events = events;
    }

    @Override
    public void afterSingletonsInstantiated() {
        Map<String, EventTransport> candidates = new TreeMap<>(beans.getBeansOfType(EventTransport.class));
        String selected = environment.getProperty(TRANSPORT);
        if (selected != null && !selected.isBlank()) {
            transport = candidates.get(selected);
            if (transport == null) { throw selection(candidates); }
        } else if (candidates.size() > 1) {
            throw selection(candidates);
        } else if (candidates.size() == 1) {
            transport = candidates.values().iterator().next();
        }
        List<Diagnostic> problems = new ArrayList<>();
        List<EventTransport.Subscription> requested = new ArrayList<>();
        String application = environment.getProperty("spring.application.name", "");
        var crossings = events.crossings();
        for (var crossing : crossings) {
            if (transport == null) {
                problems.add(problem(TopolithCode.TL0072, crossing, "transport is missing"));
            }
            if (transport instanceof TestEventTransport test && (!test.inTestContext()
                    || events.topology().mode(crossing.publisher()) == Mode.EXTERNAL
                    || events.topology().mode(crossing.listener()) == Mode.EXTERNAL)) {
                problems.add(problem(TopolithCode.TL0076, crossing, "in-memory transport use is invalid"));
            }
            if (events.topology().internal().contains(crossing.listener())) {
                if (application.isBlank()) {
                    problems.add(problem(TopolithCode.TL0079, crossing, "spring.application.name is blank"));
                }
                requested.add(new EventTransport.Subscription(crossing.eventType(), destination(crossing.eventType()),
                        crossing.listener(), application));
            }
        }
        if (transport instanceof TestEventTransport test && !test.inTestContext() && crossings.isEmpty()) {
            problems.add(new Diagnostic(TopolithCode.TL0076, "The in-memory event transport is outside a test.",
                    "Use a production EventTransport or a Spring test context."));
        }
        if (transport != null && !requested.isEmpty() && !transport.supportsInbound()) {
            for (var crossing : crossings) {
                if (events.topology().internal().contains(crossing.listener())) {
                    problems.add(problem(TopolithCode.TL0077, crossing, "selected transport has no inbound"));
                }
            }
        }
        if (transport != null) { problems.addAll(durability(requested)); }
        if (!problems.isEmpty()) { throw new TopolithException(problems); }
        subscriptions = List.copyOf(requested);
        resolved = true;
    }

    /** D-203: checked here, not per adapter, so custom and future transports cannot drop events silently. */
    private List<Diagnostic> durability(List<EventTransport.Subscription> requested) {
        List<EventDeliveryDurability> durable = new ArrayList<>();
        if (transport instanceof EventDeliveryDurability own) { durable.add(own); }
        beans.getBeanProvider(EventDeliveryDurability.class).stream()
                .filter(candidate -> !(candidate instanceof EventTransport)).forEach(durable::add);
        String missing = org.springframework.util.ClassUtils.isPresent(MODULITH_REGISTRY, beans.getBeanClassLoader())
                ? "" : "; Spring Modulith is missing";
        String hint = "Add topolith-events and Spring Modulith with a persistent EventPublicationRepository "
                + "(for example spring-modulith-starter-jdbc).";
        List<Diagnostic> problems = new ArrayList<>();
        if (!publishingModules().isEmpty() && durable.stream().noneMatch(EventDeliveryDurability::durableOutbound)) {
            problems.add(new Diagnostic(TopolithCode.TL0074, "Internal publishers " + publishingModules()
                    + "; known listeners " + listeningModules() + " require a registry-backed event externalizer"
                    + " over a persistent Event Publication Registry" + missing + ".", hint));
        }
        if (!requested.isEmpty() && durable.stream().noneMatch(EventDeliveryDurability::durableInbound)) {
            for (var subscription : requested) {
                var crossing = crossing(subscription);
                problems.add(new Diagnostic(TopolithCode.TL0074, "Event '" + crossing.eventType()
                        + "' from publisher '" + crossing.publisher() + "' to listener '" + crossing.listener()
                        + "': inbound delivery requires a persistent Event Publication Registry" + missing + ".",
                        hint));
            }
        }
        return problems;
    }

    /** False until the transport is selected and validated; an externalized event before then would be lost. */
    boolean resolved() { return resolved; }

    @Override public EventTransport transport() { return transport; }

    @Override public java.util.Set<String> publishingModules() {
        return events.publishers().values().stream().filter(events.topology().internal()::contains)
                .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
    }

    @Override public boolean enabled() {
        return beans.getBeanNamesForType(EventTransport.class, false, false).length > 0
                && events.publishers().values().stream().anyMatch(events.topology().internal()::contains);
    }

    @Override public java.util.Set<String> listeningModules() {
        var publishers = publishingModules();
        return events.listens().entrySet().stream().filter(entry -> entry.getValue().stream()
                        .anyMatch(type -> publishers.contains(events.publishers().get(type))))
                .map(java.util.Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
    }

    @Override public boolean publishes(String module, String eventType) {
        return events.topology().internal().contains(module) && module.equals(events.publishers().get(eventType));
    }
    EventTopology events() { return events; }
    List<EventTransport.Subscription> subscriptions() { return subscriptions; }
    ClassLoader classLoader() { return beans.getBeanClassLoader(); }

    @Override public void setApplicationContext(ApplicationContext context) { this.context = context; }
    @Override public boolean isRunning() { return running; }
    @Override public int getPhase() { return 0; }

    @Override
    public void start() {
        if (running) { return; }
        if (transport instanceof EventSubscriptionLifecycle lifecycle) {
            events.publishers().entrySet().stream()
                    .filter(entry -> events.topology().internal().contains(entry.getValue()))
                    .forEach(entry -> lifecycle.prepareOutput(destination(entry.getKey()), entry.getValue()));
        }
        if (!subscriptions.isEmpty()) {
            var inbound = new EventInbound(this, context, beans.getBean(JsonMapper.class),
                    beans.getBeanProvider(ContextPropagation.class).getIfAvailable(),
                    beans.getBean(PlatformTransactionManager.class));
            // D-202: one batch call, so a shared destination starts only once every callback is registered.
            var open = new java.util.concurrent.atomic.AtomicBoolean(true);
            accepting = open;
            Map<EventTransport.Subscription, java.util.function.Consumer<EventTransport.Envelope>> callbacks =
                    new java.util.LinkedHashMap<>();
            for (var subscription : subscriptions) {
                callbacks.put(subscription, envelope -> {
                    if (!open.get()) { throw new IllegalStateException("Event subscriptions are closed"); }
                    inbound.accept(subscription, envelope);
                });
            }
            try {
                try {
                    handle = java.util.Objects.requireNonNull(
                            transport.subscribe(java.util.Collections.unmodifiableMap(callbacks)),
                            "subscription handle");
                } catch (EventSubscriptionLifecycle.ActivationFailure failure) {
                    throw new TopolithException(List.of(problem(TopolithCode.TL0077,
                            crossing(failure.subscription()), failure.getMessage())));
                } catch (UnsupportedOperationException failure) {
                    throw new TopolithException(subscriptions.stream().map(subscription -> problem(
                            TopolithCode.TL0077, crossing(subscription), "selected transport rejected inbound"))
                            .toList());
                }
            } catch (RuntimeException | Error failure) {
                try { stop(); } catch (RuntimeException close) { failure.addSuppressed(close); }
                throw failure;
            }
        }
        running = true;
    }

    @Override
    public void stop() {
        accepting.set(false);
        var closing = handle;
        handle = null;
        running = false;
        if (closing == null) { return; }
        try { closing.close(); }
        catch (Exception exception) {
            throw new IllegalStateException("Cannot close event subscriptions", exception);
        }
    }

    private EventTopology.Crossing crossing(EventTransport.Subscription subscription) {
        return new EventTopology.Crossing(subscription.eventType(), events.publishers().get(subscription.eventType()),
                subscription.listeningModule());
    }

    String handshake(String module, String version) {
        var publishes = events.topology().graph().module(module).orElseThrow().publishes().stream().sorted().toList();
        return ModuleHandshake.write(module, version, publishes, transport, this::destination);
    }


    @Override public String destination(String eventType) {
        return environment.getProperty("topolith.events.destinations." + eventType, eventType);
    }

    private TopolithException selection(Map<String, EventTransport> candidates) {
        return new TopolithException(List.of(new Diagnostic(TopolithCode.TL0073,
                "Event transport selection '" + environment.getProperty(TRANSPORT) + "' with candidates "
                        + candidates.keySet() + " is ambiguous or unknown.",
                "Set " + TRANSPORT + " to an EventTransport bean name.")));
    }

    static Diagnostic problem(TopolithCode code, EventTopology.Crossing crossing, String missing) {
        return new Diagnostic(code, "Event '" + crossing.eventType() + "' from publisher '" + crossing.publisher()
                + "' to listener '" + crossing.listener() + "': " + missing + ".",
                "Configure the transport and inbound for this crossing.");
    }
}
