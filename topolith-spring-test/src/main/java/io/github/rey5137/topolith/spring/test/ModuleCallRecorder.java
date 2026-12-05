package io.github.rey5137.topolith.spring.test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.observation.DefaultModuleCallObservationConvention;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.ClassUtils;

/** R-TEST-07: counts starts, retaining only the evidence vocabulary of D-227. */
final class ModuleCallRecorder implements ObservationHandler<ModuleCallContext>, BeanPostProcessor {
    private final Function<String, Mode> modes;
    private final java.util.function.BooleanSupplier transactionActive;
    private final Object startKey = new Object();
    private final ThreadLocal<Invocation> current = new ThreadLocal<>();

    ModuleCallRecorder(Function<String, Mode> modes) {
        this(modes, ModuleCallRecorder.class.getClassLoader());
    }

    ModuleCallRecorder(Function<String, Mode> modes, ClassLoader loader) {
        this.modes = modes;
        this.transactionActive = ClassUtils.isPresent(Transactions.PROBE, loader) ? Transactions::active : () -> false;
    }

    /** Keeps spring-tx (optional) unloaded unless the probe found it. */
    private static final class Transactions {
        static final String PROBE = "org.springframework.transaction.support.TransactionSynchronizationManager";

        static boolean active() {
            return org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive();
        }
    }

    static void install(ConfigurableApplicationContext context) {
        var beans = context.getBeanFactory();
        var recorder = new ModuleCallRecorder(id -> beans.getBean(Topology.class).mode(id),
                context.getClassLoader() != null ? context.getClassLoader() : ModuleCallRecorder.class.getClassLoader());
        beans.registerSingleton(ModuleCallRecorder.class.getName(), recorder);
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof ObservationRegistry registry) {
            registry.observationConfig().observationHandler(this);
        }
        return bean;
    }

    void begin(Run run, String method) {
        current.set(new Invocation(run, run.className + "#" + method));
    }

    void end() {
        Invocation invocation = current.get();
        if (invocation != null) {
            synchronized (invocation.run) { invocation.active = false; }
        }
        current.remove();
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
        // Micrometer selects handlers before applying the convention name.
        return context instanceof ModuleCallContext;
    }

    @Override
    public void onStart(ModuleCallContext context) {
        if (!DefaultModuleCallObservationConvention.NAME.equals(context.getName())) { return; }
        // Boot may also discover the handler bean; each observation start is counted exactly once.
        if (context.get(startKey) != null) { return; }
        List<ModuleCallContext> ancestors = new ArrayList<>();
        for (var parent = context.getParentObservation(); parent != null;
                parent = parent.getContextView().getParentObservation()) {
            if (parent.getContextView() instanceof ModuleCallContext module
                    && DefaultModuleCallObservationConvention.NAME.equals(module.getName())) {
                ancestors.addFirst(module);
            }
        }
        if (!eligible(context) || ancestors.stream().anyMatch(ancestor -> !eligible(ancestor))) { return; }
        Start root = ancestors.isEmpty() ? null : ancestors.getFirst().get(startKey);
        Invocation invocation = root == null ? current.get() : root.invocation;
        // An unrecorded module ancestor cannot become an inferred root in a later test lifecycle.
        if ((!ancestors.isEmpty() && root == null) || invocation == null) { return; }
        synchronized (invocation.run) {
            if (!invocation.active) { return; }
            int ordinal = root == null ? invocation.run.nextRoot(invocation.test) : root.ordinal;
            context.put(startKey, new Start(invocation, ordinal));
            var key = new Key(invocation.test, context.callerModule(), context.moduleId(),
                    context.contract().getName(), context.method());
            Row row = invocation.run.rows.computeIfAbsent(key, ignored -> new Row());
            row.roots.merge(ordinal, 1L, Long::sum);
            if (transactionActive.getAsBoolean()) { row.inTransaction++; }
            for (int i = 0; i < ancestors.size(); i++) {
                if (!ancestors.get(i).callerModule().equals(context.moduleId())) { continue; }
                List<String> chain = new ArrayList<>();
                chain.add(ancestors.get(i).callerModule());
                for (int j = i; j < ancestors.size(); j++) { chain.add(ancestors.get(j).moduleId()); }
                chain.add(context.moduleId());
                row.nested.merge(List.copyOf(chain), 1L, Long::sum);
            }
        }
    }

    @Override
    public void onStop(ModuleCallContext context) { context.remove(startKey); }

    private boolean eligible(ModuleCallContext context) {
        return context.mode() == Mode.INTERNAL && (ModuleCallContext.HOST.equals(context.callerModule())
                || modes.apply(context.callerModule()) == Mode.INTERNAL);
    }

    static final class Run {
        private final String className;
        private final Map<String, Integer> ordinals = new TreeMap<>();
        private final Map<Key, Row> rows = new TreeMap<>(Comparator.comparing(Key::test)
                .thenComparing(Key::caller).thenComparing(Key::callee).thenComparing(Key::contract)
                .thenComparing(Key::method));

        Run(String className) { this.className = className; }

        private int nextRoot(String test) { return ordinals.merge(test, 1, Integer::sum) - 1; }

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

    private static String quote(String value) {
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
    private record Start(Invocation invocation, int ordinal) { }
    private static final class Invocation {
        private final Run run;
        private final String test;
        private boolean active = true;

        Invocation(Run run, String test) { this.run = run; this.test = test; }
    }
}
