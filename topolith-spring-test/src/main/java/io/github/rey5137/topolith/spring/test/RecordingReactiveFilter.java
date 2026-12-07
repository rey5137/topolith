package io.github.rey5137.topolith.spring.test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import io.micrometer.context.ContextSnapshot;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscription;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.boot.web.context.reactive.ReactiveWebApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.CoreSubscriber;
import reactor.core.Fuseable;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Operators;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;

/** D-237: bounded recorder-only scopes on a marked request, its signals and scheduled tasks. */
final class RecordingReactiveFilter implements WebFilter, Ordered, AutoCloseable {
    private static final String HOOK = RecordingReactiveFilter.class.getName();
    private static final ThreadLocal<List<RecordingReactiveFilter>> ACTIVE = new ThreadLocal<>();
    private static final Function<? super Publisher<Object>, ? extends Publisher<Object>> LIFT =
            Operators.<Object, Object>liftPublisher((source, actual) -> {
                CoreSubscriber<? super Object> subscriber = actual;
                var entries = actual.currentContext().stream().iterator();
                while (entries.hasNext()) {
                    var entry = entries.next();
                    if (entry.getKey() instanceof RecorderKey key) {
                        subscriber = key.filter().new ScopedSubscriber<>(subscriber, (RequestState) entry.getValue());
                    }
                }
                return subscriber;
            });
    private static int users;
    private final ModuleCallRecorder recorder;
    private final RecorderKey key = new RecorderKey(this);
    private final java.util.function.Predicate<String> loopback;
    private boolean closed;

    RecordingReactiveFilter(ModuleCallRecorder recorder, java.util.function.Predicate<String> loopback) {
        this.recorder = recorder;
        this.loopback = loopback;
        synchronized (RecordingReactiveFilter.class) {
            if (users++ == 0) {
                Hooks.onEachOperator(HOOK, RecordingReactiveFilter::lift);
                Schedulers.onScheduleHook(HOOK, RecordingReactiveFilter::scheduled);
            }
        }
    }

    static void install(ConfigurableApplicationContext context, ModuleCallRecorder recorder) {
        if (!(context instanceof ReactiveWebApplicationContext)) { return; }
        var filter = new RecordingReactiveFilter(recorder, id -> {
            var topology = context.getBeanFactory().getBeanProvider(Topology.class).getIfAvailable();
            return topology != null && topology.idsOf(Mode.LOOPBACK).contains(id);
        });
        context.getBeanFactory().registerSingleton(RecordingReactiveFilter.class.getName(), filter);
        ((DefaultSingletonBeanRegistry) context.getBeanFactory())
                .registerDisposableBean(RecordingReactiveFilter.class.getName(), filter::close);
        recorder.capability("reactor");
        recorder.capability("http-reactive");
    }

    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        List<String> tokens = exchange.getRequest().getHeaders().getOrEmpty(TestRecordingHeader.NAME);
        var request = exchange.getRequest().mutate().headers(headers -> headers.remove(TestRecordingHeader.NAME))
                .build();
        var wrapped = exchange.mutate().request(request).build();
        String path = request.getPath().pathWithinApplication().value();
        String id = path.startsWith("/") ? path.substring(1).split("/", 2)[0] : "";
        RequestState state;
        try (var ignored = loopback.test(id) ? recorder.identify(ModuleCallRecorder.Activity.LOOPBACK)
                : recorder.restoreHttpTokens(tokens)) {
            state = new RequestState(recorder.capture(), recorder.invocationIdentity());
        }
        return new ScopedChain(Mono.defer(() -> chain.filter(wrapped)))
                .contextWrite(context -> context.put(key, state));
    }

    private static Publisher<Object> lift(Publisher<Object> publisher) {
        if (publisher instanceof Fuseable.ScalarCallable<?> || publisher instanceof Callable<?>) {
            return publisher;
        }
        return LIFT.apply(publisher);
    }

    private static Runnable scheduled(Runnable task) {
        var active = ACTIVE.get();
        if (active == null) { return task; }
        var snapshots = active.stream().map(filter -> new Restoration(filter, filter.recorder.capture())).toList();
        return () -> {
            var scopes = new ArrayList<ContextSnapshot.Scope>();
            try {
                for (var snapshot : snapshots) { scopes.add(restore(snapshot.filter(), snapshot.snapshot())); }
                task.run();
            } finally {
                for (int i = scopes.size() - 1; i >= 0; i--) { scopes.get(i).close(); }
            }
        };
    }

    private static ContextSnapshot.Scope restore(RecordingReactiveFilter filter, ContextSnapshot snapshot) {
        var previous = ACTIVE.get();
        var active = previous;
        if (previous == null || !previous.contains(filter)) {
            var filters = new ArrayList<RecordingReactiveFilter>(previous == null ? List.of() : previous);
            filters.add(filter);
            active = List.copyOf(filters);
        }
        var scope = snapshot == null ? (ContextSnapshot.Scope) () -> { } : snapshot.setThreadLocals();
        ACTIVE.set(active);
        return () -> {
            try { scope.close(); }
            finally {
                if (previous == null) { ACTIVE.remove(); }
                else { ACTIVE.set(previous); }
            }
        };
    }

    @Override public void close() {
        synchronized (RecordingReactiveFilter.class) {
            if (closed) { return; }
            closed = true;
            if (--users == 0) {
                Hooks.resetOnEachOperator(HOOK);
                Schedulers.resetOnScheduleHook(HOOK);
            }
        }
    }

    private record RecorderKey(RecordingReactiveFilter filter) { }

    private record RequestState(ContextSnapshot snapshot, Object invocation) { }

    private ContextSnapshot.Scope restore(RequestState state) {
        // A scheduler scope can carry newer ancestry than the request snapshot for this invocation.
        boolean sameInvocation = state.invocation() != null && state.invocation() == recorder.invocationIdentity();
        return restore(this, sameInvocation ? null : state.snapshot());
    }

    private record Restoration(RecordingReactiveFilter filter, ContextSnapshot snapshot) { }

    // Deferred assembly and subscription enter the request scope before any application operator is created.
    private final class ScopedChain extends Mono<Void> {
        private final Mono<Void> source;
        ScopedChain(Mono<Void> source) { this.source = source; }
        @Override public void subscribe(CoreSubscriber<? super Void> actual) {
            RequestState state = actual.currentContext().get(key);
            try (var ignored = restore(RecordingReactiveFilter.this, state.snapshot())) {
                source.subscribe(new ScopedSubscriber<>(actual, state));
            }
        }
    }

    private final class ScopedSubscriber<T>
            implements Fuseable.ConditionalSubscriber<T>, Fuseable.QueueSubscription<T> {
        private final CoreSubscriber<? super T> actual;
        private final RequestState state;
        private Subscription subscription;
        private Fuseable.QueueSubscription<T> queue;

        ScopedSubscriber(CoreSubscriber<? super T> actual, RequestState state) {
            this.actual = actual;
            this.state = state;
        }

        @Override public Context currentContext() { return actual.currentContext(); }

        @Override public void onSubscribe(Subscription subscription) {
            try (var ignored = restore(state)) {
                if (!Operators.validate(this.subscription, subscription)) { return; }
                this.subscription = subscription;
                queue = Operators.as(subscription);
                actual.onSubscribe(this);
            }
        }

        @Override public void request(long count) {
            try (var ignored = restore(state)) { subscription.request(count); }
        }

        @Override public void cancel() {
            try (var ignored = restore(state)) { subscription.cancel(); }
        }

        @Override public void onNext(T value) {
            try (var ignored = restore(state)) { actual.onNext(value); }
        }

        @Override @SuppressWarnings("unchecked") public boolean tryOnNext(T value) {
            try (var ignored = restore(state)) {
                if (actual instanceof Fuseable.ConditionalSubscriber<?>) {
                    return ((Fuseable.ConditionalSubscriber<? super T>) actual).tryOnNext(value);
                }
                actual.onNext(value);
                return true;
            }
        }

        @Override public void onError(Throwable failure) {
            try (var ignored = restore(state)) { actual.onError(failure); }
        }

        @Override public void onComplete() {
            try (var ignored = restore(state)) { actual.onComplete(); }
        }

        @Override public int requestFusion(int mode) {
            try (var ignored = restore(state)) {
                return queue == null ? Fuseable.NONE : queue.requestFusion(mode);
            }
        }

        @Override public T poll() {
            try (var ignored = restore(state)) { return queue.poll(); }
        }

        @Override public boolean isEmpty() { return queue == null || queue.isEmpty(); }
        @Override public int size() { return queue == null ? 0 : queue.size(); }
        @Override public void clear() {
            try (var ignored = restore(state)) {
                if (queue != null) { queue.clear(); }
            }
        }
    }
}
