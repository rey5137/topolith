package io.github.rey5137.topolith.spring.test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.spring.boot.observation.DefaultModuleCallObservationConvention;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.context.ThreadLocalAccessor;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.util.ClassUtils;

/** R-TEST-07: counts starts, retaining only the evidence vocabulary of D-227. */
final class ModuleCallRecorder implements ObservationHandler<ModuleCallContext>, BeanPostProcessor {
    private final Function<String, Mode> modes;
    final RecordingReflection reflection;
    private final java.util.function.BooleanSupplier transactionActive;
    private final Object startKey = new Object();
    private final ThreadLocal<State> current = new ThreadLocal<>();
    private final ThreadLocal<Deque<State>> scopes = new ThreadLocal<>();
    private final Map<String, Invocation> invocations = new ConcurrentHashMap<>();
    private final Map<String, State> httpTokens = new ConcurrentHashMap<>();
    private volatile RecordingAudit contextAudit = new RecordingAudit();
    private final ContextSnapshotFactory snapshots;
    private final Map<String, Boolean> capabilities = new ConcurrentHashMap<>(RecordingJson.capabilities());
    private volatile Invocation exclusiveOwner;
    // D-238 survives release without retaining the owner's completed recording graph.
    private volatile boolean exclusiveContext;
    private volatile boolean released;
    private long invocationCount;

    enum Activity {
        NORMAL(null), STARTUP("startup"), CLASS_FIXTURE("class-fixture"),
        LOOPBACK(null), EXPLICIT_SCHEDULED(null), AUTONOMOUS_SCHEDULED("autonomous-scheduled"),
        AUTONOMOUS_BROKER("autonomous-broker");

        private final String code;
        Activity(String code) { this.code = code; }
    }

    ModuleCallRecorder(Function<String, Mode> modes) {
        this(modes, ModuleCallRecorder.class.getClassLoader());
    }

    ModuleCallRecorder(Function<String, Mode> modes, ClassLoader loader) {
        this(modes, loader, new RecordingReflection());
    }

    ModuleCallRecorder(Function<String, Mode> modes, ClassLoader loader, RecordingReflection reflection) {
        this.modes = modes;
        this.reflection = reflection;
        var registry = new ContextRegistry().registerThreadLocalAccessor(new ThreadLocalAccessor<State>() {
            private final Object key = new Object();
            @Override public Object key() { return key; }
            @Override public State getValue() { return released ? null : current.get(); }
            @Override public void setValue(State value) {
                if (released) { current.remove(); }
                else { current.set(value); }
            }
            @Override public void setValue() { current.remove(); }
        });
        snapshots = ContextSnapshotFactory.builder().contextRegistry(registry).clearMissing(true).build();
        this.transactionActive = ClassUtils.isPresent(Transactions.PROBE, loader)
                ? Transactions::active : () -> false;
    }

    /** Keeps spring-tx (optional) unloaded unless the probe found it. */
    private static final class Transactions {
        static final String PROBE = "org.springframework.transaction.support.TransactionSynchronizationManager";

        static boolean active() {
            return org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive();
        }
    }

    private volatile RecordingSession.Run recording;
    private volatile RecordingSession sqlSession;
    private boolean starting;

    static void install(ConfigurableApplicationContext context) {
        var beans = context.getBeanFactory();
        var recorder = new ModuleCallRecorder(id -> beans.getBean(Topology.class).mode(id),
                context.getClassLoader() != null ? context.getClassLoader()
                        : ModuleCallRecorder.class.getClassLoader());
        recorder.starting = true;
        recorder.sqlSession = RecordingSession.current();
        RecordingSession.timeout(context.getEnvironment());
        String redirectGuard = context.getEnvironment().getProperty("topolith.test.record-calls.redirect-guard");
        if (redirectGuard != null && !redirectGuard.equalsIgnoreCase("true")
                && !redirectGuard.equalsIgnoreCase("false")) {
            throw unavailable("Invalid recording redirect-guard: expected true or false");
        }
        beans.registerSingleton(ModuleCallRecorder.class.getName(), recorder);
        recorder.capability("spring-executor");
        recorder.capability("completable-future");
        ClassLoader loader = context.getClassLoader();
        if (ClassUtils.isPresent("jakarta.servlet.Filter", loader)
                && ClassUtils.isPresent("org.springframework.boot.web.servlet.FilterRegistrationBean", loader)) {
            RecordingServletFilter.install(beans, recorder);
        }
        RecordingHttpSupport.install(context, recorder);
        if (ClassUtils.isPresent("org.springframework.web.reactive.DispatcherHandler", loader)
                && ClassUtils.isPresent("reactor.core.scheduler.Schedulers", loader)) {
            RecordingReactiveFilter.install(context, recorder);
        }
        RecordingScheduling.install(context, recorder);
        RecordingListeners.install(context, recorder);
        context.addApplicationListener(event -> {
            if (event instanceof ContextRefreshedEvent refreshed && refreshed.getApplicationContext() == context) {
                var registries = beans.getBeansOfType(ObservationRegistry.class);
                if (registries.size() != 1 || registries.values().iterator().next().isNoop()
                        || !context.getEnvironment().getProperty(
                                "management.observations.enable.topolith.module.call", Boolean.class, true)) {
                    throw unavailable("Recording requires one usable ObservationRegistry"
                            + " and enabled module observations");
                }
            }
        });
    }

    @Override
    public Object postProcessBeforeInitialization(Object bean, String beanName) {
        return RecordingExecutors.configure(this, bean, beanName);
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof ObservationRegistry registry) {
            registry.observationConfig().observationHandler(this);
        }
        RecordingAsync.configure(this, bean, beanName);
        return RecordingListeners.configure(this, bean);
    }

    synchronized RecordingSession.Run recording(org.springframework.core.env.Environment environment) {
        RecordingSession session = RecordingSession.current();
        RecordingSession.Run active = session.attach(environment, this);
        if (active != recording) {
            if (exclusiveContext) { throw reusedExclusiveContext(); }
            invocations.clear();
            httpTokens.clear();
            if (recording != null || released) { contextAudit = new RecordingAudit(); }
            recording = active;
            released = false;
            active.context(this);
        }
        sqlSession = session;
        starting = false;
        return active;
    }

    synchronized void release(RecordingSession.Run run) {
        if (recording != null && recording != run) { return; }
        released = true;
        invocations.clear();
        httpTokens.clear();
        exclusiveOwner = null;
        contextAudit.release();
        contextAudit = new RecordingAudit();
        recording = null;
        current.remove();
        scopes.remove();
    }

    void recordSql(org.springframework.core.env.Environment environment, SqlHitEvidence.Key hit) {
        RecordingSession session = sqlSession;
        if (session != null) session.recordSql(environment, hit);
    }

    synchronized boolean hasRecordingState() {
        return recording != null || !invocations.isEmpty() || !httpTokens.isEmpty() || exclusiveOwner != null
                || current.get() != null || scopes.get() != null || contextAudit.hasState();
    }

    RecordingAudit audit() { return contextAudit; }

    void capability(String name) { capabilities.put(name, true); }

    Map<String, Boolean> capabilities() { return Map.copyOf(capabilities); }

    String policy() { return exclusiveContext ? "exclusive-context" : "causal"; }

    synchronized void exclusiveContext() {
        if (exclusiveContext) { throw reusedExclusiveContext(); }
        State state = current.get();
        Invocation owner = state == null || state.token == null ? null : invocations.get(state.token);
        if (invocationCount != 1 || owner == null) {
            contextAudit.reject();
            throw unavailable("Exclusive recording requires a fresh context and its first test invocation");
        }
        synchronized (owner.run) {
            if (!owner.active) { throw reusedExclusiveContext(); }
            exclusiveOwner = owner;
            exclusiveContext = true;
            capability("exclusive-context");
            owner.run.policies.put(this, policy());
            owner.run.capabilities.put("exclusive-context", true);
        }
    }

    private RuntimeException reusedExclusiveContext() {
        contextAudit.reject();
        return unavailable("Exclusive recording context cannot be reused or assigned a second owner");
    }

    boolean active(Run run) {
        synchronized (run) {
            return invocations.values().stream().anyMatch(invocation -> invocation.run == run && invocation.active);
        }
    }

    synchronized String begin(Run run, String method) {
        if (exclusiveContext) { throw reusedExclusiveContext(); }
        synchronized (run) {
            capabilities.forEach((name, available) -> run.capabilities.merge(name, available, Boolean::logicalOr));
            run.policies.put(this, policy());
        }
        invocationCount++;
        String token = UUID.randomUUID().toString();
        invocations.put(token, new Invocation(run, run.className + "#" + method));
        current.set(new State(token, null, Activity.NORMAL));
        return token;
    }

    void end() {
        State state = current.get();
        Invocation invocation = state == null || state.token == null ? null : invocations.get(state.token);
        if (invocation != null) {
            synchronized (invocation.run) {
                invocation.active = false;
            }
        }
        current.remove();
    }

    ContextSnapshot capture() { return snapshots.captureAll(); }

    Object invocationIdentity() {
        State state = current.get();
        return state == null || state.token == null || state.conflict ? null : invocations.get(state.token);
    }

    ContextSnapshot.Scope restoreToken(String token) { return restore(new State(token, null, Activity.NORMAL)); }

    synchronized String httpToken() {
        if (released) { return null; }
        State state = current.get();
        if (state == null) { return null; }
        Invocation invocation = state.token == null ? null : invocations.get(state.token);
        if (invocation == null && state.activity == Activity.NORMAL) { return null; }
        String token = UUID.randomUUID().toString();
        if (invocation == null) {
            httpTokens.put(token, new State(null, null, state.activity, state.conflict));
        } else {
            synchronized (invocation.run) {
                if (!invocation.active) { return null; }
                httpTokens.put(token, new State(state.token, null, state.activity, state.conflict));
            }
        }
        return token;
    }

    void releaseHttpToken(String token) { if (token != null) { httpTokens.remove(token); } }

    ContextSnapshot.Scope restoreHttpToken(String token) {
        return restoreHttpTokens(token == null ? List.of() : List.of(token));
    }

    ContextSnapshot.Scope restoreHttpTokens(List<String> tokens) {
        if (released) { return () -> { }; }
        if (tokens.isEmpty()) { return () -> { }; }
        State owner = null;
        boolean invalid = false;
        boolean conflict = false;
        for (String token : tokens) {
            State candidate = httpTokens.get(token);
            if (candidate == null) { invalid = true; continue; }
            if (owner == null) { owner = candidate; }
            else if (!owner.equals(candidate)) { conflict = true; }
        }
        State previous = current.get();
        conflict |= previous != null && previous.token != null && owner != null && owner.token != null
                && !previous.token.equals(owner.token);
        if (invalid) { return restore(new State("invalid-http-token", null, Activity.NORMAL, conflict)); }
        return restore(new State(owner.token, null, owner.activity, conflict || owner.conflict));
    }

    ContextSnapshot.Scope identify(Activity activity) { return restore(new State(null, null, activity)); }

    ContextSnapshot.Scope scheduledScope() {
        State state = current.get();
        return restore(state == null ? new State(null, null, Activity.EXPLICIT_SCHEDULED)
                : new State(state.token, state.ancestor, Activity.EXPLICIT_SCHEDULED, state.conflict));
    }

    ContextSnapshot.Scope scheduling() {
        State state = current.get();
        return state != null && state.activity == Activity.EXPLICIT_SCHEDULED
                ? restore(state) : identify(Activity.AUTONOMOUS_SCHEDULED);
    }

    private ContextSnapshot.Scope restore(State state) {
        if (released) { return () -> { }; }
        State previous = current.get();
        current.set(state);
        return () -> {
            if (released || previous == null) { current.remove(); }
            else { current.set(previous); }
        };
    }

    RecordingAudit.Snapshot contextAudit() { return contextAudit.snapshot(); }

    ContextSnapshot.Scope track() {
        return track(null);
    }

    synchronized ContextSnapshot.Scope track(java.util.function.BooleanSupplier cancelled) {
        if (released) { return () -> { }; }
        State state = current.get();
        Invocation invocation = state == null || state.token == null ? null : invocations.get(state.token);
        if (invocation == null && state != null && state.ancestor != null) { invocation = state.ancestor.invocation; }
        if (invocation == null) { invocation = exclusiveOwner; }
        if (invocation != null && invocation.run.released) { return () -> { }; }
        RecordingAudit audit = invocation == null ? contextAudit : invocation.run.audit;
        if (cancelled != null) { return audit.track(cancelled); }
        audit.submitted();
        AtomicBoolean completed = new AtomicBoolean();
        return () -> { if (completed.compareAndSet(false, true)) { audit.completed(); } };
    }

    static TopolithException unavailable(String message) {
        return new TopolithException(new Diagnostic(TopolithCode.TL0084, message,
                "Enable usable recording infrastructure and resolve the recording audit before verification."));
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
        // Micrometer selects handlers before applying the convention name.
        return context instanceof ModuleCallContext;
    }

    @Override
    public synchronized void onStart(ModuleCallContext context) {
        if (released) { return; }
        if (!DefaultModuleCallObservationConvention.NAME.equals(context.getName())) { return; }
        // Boot may also discover the handler bean; each observation start is counted exactly once.
        if (context.get(startKey) != null) { return; }
        State state = current.get();
        List<Start> ancestors = new ArrayList<>();
        if (state != null && state.ancestor != null) { ancestors.addAll(state.ancestor.chain()); }
        List<ModuleCallContext> observed = new ArrayList<>();
        for (var parent = context.getParentObservation(); parent != null;
                parent = parent.getContextView().getParentObservation()) {
            if (parent.getContextView() instanceof ModuleCallContext module
                    && DefaultModuleCallObservationConvention.NAME.equals(module.getName())) {
                observed.addFirst(module);
            }
        }
        List<Start> sources = new ArrayList<>(ancestors);
        boolean gap = false;
        boolean excluded = !eligible(context) || state != null && state.activity == Activity.LOOPBACK;
        for (var ancestor : observed) {
            excluded |= !eligible(ancestor);
            Start start = ancestor.get(startKey);
            if (start == null) { gap = true; }
            else {
                List<Start> chain = start.chain();
                sources.addAll(chain);
                int shared = Math.min(ancestors.size(), chain.size());
                if (!ancestors.subList(0, shared).equals(chain.subList(0, shared))) { gap = true; }
                else if (chain.size() > ancestors.size()) { ancestors = new ArrayList<>(chain); }
            }
        }
        ancestors.removeIf(ancestor -> ancestor.invocation != null && ancestor.invocation.run.released);
        gap |= sources.removeIf(ancestor -> ancestor.invocation != null && ancestor.invocation.run.released);
        excluded |= ancestors.stream().anyMatch(Start::excluded);
        gap |= ancestors.stream().anyMatch(Start::gap);
        Invocation explicit = state == null || state.token == null ? null : invocations.get(state.token);
        Invocation invocation = explicit;
        boolean invalid = state != null && state.token != null && explicit == null;
        boolean conflict = state != null && state.conflict;
        for (Start ancestor : sources) {
            if (ancestor.invocation == null) { continue; }
            if (invocation == null) { invocation = ancestor.invocation; }
            else if (invocation != ancestor.invocation) { conflict = true; }
        }
        Invocation owner = exclusiveOwner;
        if (owner != null) {
            if (invocation == null && !invalid) { invocation = owner; }
            else if (invocation != null && invocation != owner) { conflict = true; }
        }
        Start root = ancestors.isEmpty() ? null : ancestors.getFirst();
        // Context ownership proves no missing module parent; only observed host entries start new roots.
        if (owner != null && root == null && !"_host".equals(context.callerModule())) { gap = true; }
        if (invocation != null && root != null && root.ordinal < 0) { gap = true; }
        if (excluded) {
            context.put(startKey, new Start(null, -1, context.callerModule(), context.moduleId(),
                    List.copyOf(ancestors), true, false));
            return;
        }
        // Conflicts have no chosen owner; their single partition entry belongs to the context audit.
        if (conflict) { invocation = null; }
        RecordingAudit audit = invocation == null ? contextAudit : invocation.run.audit;
        var tuple = new RecordingAudit.Tuple(context.callerModule(), context.moduleId(),
                context.contract().getName(), context.method());
        if (invocation == null) {
            String code = conflict ? "conflicting-owner" : invalid ? "invalid-token"
                    : state != null && state.activity.code != null ? state.activity.code
                    : starting ? "startup" : "missing-token";
            boolean fixture = code.equals("startup") || code.equals("class-fixture");
            audit.start(fixture ? "fixture" : "unattributed", code, tuple, null, gap);
            context.put(startKey, new Start(null, -1, context.callerModule(), context.moduleId(),
                    List.copyOf(ancestors), false, gap));
            return;
        }
        synchronized (invocation.run) {
            if (invalid) {
                audit.start(invocation.active ? "unattributed" : "late", "invalid-token", tuple, invocation.test, gap);
                audit.reject();
                context.put(startKey, new Start(invocation, -1, context.callerModule(), context.moduleId(),
                        List.copyOf(ancestors), false, gap));
                return;
            }
            String category = invocation.active ? "attributed" : "late";
            audit.start(category, invocation.active ? null : "finished-invocation", tuple, invocation.test, gap);
            int ordinal = gap ? -1
                    : root == null ? invocation.run.nextRoot(invocation.test) : root.ordinal;
            context.put(startKey, new Start(invocation, ordinal, context.callerModule(), context.moduleId(),
                    List.copyOf(ancestors), false, gap || invalid));
            if (ordinal < 0 || !invocation.active) { return; }
            var key = new Key(invocation.test, context.callerModule(), context.moduleId(),
                    context.contract().getName(), context.method());
            Row row = invocation.run.rows.computeIfAbsent(key, ignored -> new Row());
            row.roots.merge(ordinal, 1L, Long::sum);
            if (transactionActive.getAsBoolean()) { row.inTransaction++; }
            for (int i = 0; i < ancestors.size(); i++) {
                if (!ancestors.get(i).caller.equals(context.moduleId())) { continue; }
                List<String> chain = new ArrayList<>();
                chain.add(ancestors.get(i).caller);
                for (int j = i; j < ancestors.size(); j++) { chain.add(ancestors.get(j).callee); }
                chain.add(context.moduleId());
                row.nested.merge(List.copyOf(chain), 1L, Long::sum);
            }
        }
    }

    @Override
    public void onScopeOpened(ModuleCallContext context) {
        if (released) { return; }
        Start start = context.get(startKey);
        if (start == null) { return; }
        if (start.invocation != null && start.invocation.run.released) { return; }
        Deque<State> stack = scopes.get();
        if (stack == null) { stack = new ArrayDeque<>(); scopes.set(stack); }
        State previous = current.get();
        // ArrayDeque cannot store null; a state without sources represents the empty scope.
        stack.push(previous == null ? new State(null, null, Activity.NORMAL) : previous);
        current.set(new State(previous == null ? null : previous.token, start,
                previous == null ? Activity.NORMAL : previous.activity, previous != null && previous.conflict));
    }

    @Override
    public void onScopeClosed(ModuleCallContext context) {
        Start start = context.get(startKey);
        if (start == null) { return; }
        Deque<State> stack = scopes.get();
        if (stack == null || stack.isEmpty()) {
            if (released) { current.remove(); scopes.remove(); }
            return;
        }
        State previous = stack.pop();
        if (released || previous.token == null && previous.ancestor == null && previous.activity == Activity.NORMAL) {
            current.remove();
        } else { current.set(previous); }
        if (released || stack.isEmpty()) { scopes.remove(); }
    }

    private boolean eligible(ModuleCallContext context) {
        return context.mode() == Mode.INTERNAL && (ModuleCallContext.HOST.equals(context.callerModule())
                || modes.apply(context.callerModule()) == Mode.INTERNAL);
    }

    static final class Run {
        final String className;
        final RecordingAudit audit = new RecordingAudit();
        final Map<String, Boolean> capabilities = RecordingJson.capabilities();
        private final Map<ModuleCallRecorder, String> policies = new java.util.IdentityHashMap<>();
        private final Map<String, Integer> ordinals = new TreeMap<>();
        private volatile boolean released;
        private final Map<Key, Row> rows = new TreeMap<>(Comparator.comparing(Key::test)
                .thenComparing(Key::caller).thenComparing(Key::callee).thenComparing(Key::contract)
                .thenComparing(Key::method));

        Run(String className) { this.className = className; }

        synchronized void release() {
            released = true;
            capabilities.clear();
            policies.clear();
            ordinals.clear();
            rows.clear();
            audit.release();
        }

        synchronized boolean hasRecordingState() {
            return !capabilities.isEmpty() || !policies.isEmpty() || !ordinals.isEmpty() || !rows.isEmpty()
                    || audit.hasState();
        }

        synchronized String policy() {
            var values = policies.values().stream().distinct().toList();
            return values.size() > 1 ? "mixed" : values.isEmpty() ? "causal" : values.getFirst();
        }

        private int nextRoot(String test) { return ordinals.merge(test, 1, Integer::sum) - 1; }

        synchronized long count() {
            return rows.values().stream().flatMap(row -> row.roots.values().stream()).mapToLong(Long::longValue).sum();
        }

        synchronized String jsonl() {
            StringBuilder result = new StringBuilder();
            rows.forEach((key, row) -> {
                long count = row.roots.values().stream().mapToLong(Long::longValue).sum();
                long largest = row.roots.values().stream().mapToLong(Long::longValue).max().orElseThrow();
                result.append("{\"test\":").append(quote(key.test)).append(",\"caller\":").append(quote(key.caller))
                        .append(",\"callee\":").append(quote(key.callee))
                        .append(",\"contract\":").append(quote(key.contract))
                        .append(",\"method\":").append(quote(key.method)).append(",\"count\":").append(count)
                        .append(",\"largest-per-root\":").append(largest)
                        .append(",\"in-transaction\":").append(row.inTransaction).append(",\"roots\":[");
                List<String> roots = new ArrayList<>();
                row.roots.forEach((ordinal, starts) -> roots.add(
                        "{\"root\":" + ordinal + ",\"count\":" + starts + "}"));
                result.append(String.join(",", roots)).append("],\"nested\":[");
                List<String> nested = new ArrayList<>();
                row.nested.forEach((chain, starts) -> nested.add("{\"chain\":["
                        + String.join(",", chain.stream().map(ModuleCallRecorder::quote).toList())
                        + "],\"count\":" + starts + "}"));
                result.append(String.join(",", nested)).append("]}\n");
            });
            return result.toString();
        }
    }

    static String quote(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                default -> {
                    if (c < 0x20) { result.append(String.format("\\u%04x", (int) c)); }
                    else { result.append(c); }
                }
            }
        }
        return result.append('"').toString();
    }

    private static final class Row {
        private final Map<Integer, Long> roots = new TreeMap<>();
        private long inTransaction;
        private final Map<List<String>, Long> nested = new TreeMap<>(ModuleCallRecorder::compareChains);
    }

    private static int compareChains(List<String> left, List<String> right) {
        for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
            int compared = left.get(i).compareTo(right.get(i));
            if (compared != 0) { return compared; }
        }
        return Integer.compare(left.size(), right.size());
    }

    private record Key(String test, String caller, String callee, String contract, String method) { }
    private record State(String token, Start ancestor, Activity activity, boolean conflict) {
        State(String token, Start ancestor, Activity activity) { this(token, ancestor, activity, false); }
    }
    private record Start(Invocation invocation, int ordinal, String caller, String callee,
                         List<Start> ancestors, boolean excluded, boolean gap) {
        List<Start> chain() {
            var chain = new ArrayList<>(ancestors);
            chain.add(this);
            return List.copyOf(chain);
        }
    }
    private static final class Invocation {
        private final Run run;
        private final String test;
        private boolean active = true;

        Invocation(Run run, String test) { this.run = run; this.test = test; }
    }
}
