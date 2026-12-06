package io.github.rey5137.topolith.spring.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.context.ContextRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reactivestreams.Publisher;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.web.context.reactive.GenericReactiveWebApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.Fuseable;
import reactor.core.Scannable;
import reactor.core.publisher.ConnectableFlux;
import reactor.core.publisher.Flux;
import reactor.core.publisher.GroupedFlux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.ParallelFlux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingWebFluxTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final ModuleCallRecorder recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
    private final ModuleCallRecorder.Run run = new ModuleCallRecorder.Run("example.ReactiveTest");
    private final ObservationRegistry registry = ObservationRegistry.create();

    ModuleCallRecordingWebFluxTest() { registry.observationConfig().observationHandler(recorder); }

    @Test
    void ac_test_43_deferred_subscription_and_both_scheduler_hops_keep_owner_and_consume_header() {
        var first = Schedulers.newSingle("recording-subscribe");
        var second = Schedulers.newSingle("recording-publish");
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "deferred");
            String token = recorder.httpToken();
            Mono<Void> result = filter.filter(exchange(token), exchange -> {
                assertFalse(exchange.getRequest().getHeaders().containsHeader(TestRecordingHeader.NAME));
                return Mono.fromCallable(() -> { call("deferred"); return "value"; })
                        .publishOn(second).doOnNext(value -> call("hop"))
                        .then().subscribeOn(first);
            });
            assertEquals(0, run.count());
            // A deferred subscription must use the request, even on a thread with a different test scope.
            recorder.begin(run, "other");
            result.block(TIMEOUT);
            assertEquals(2, run.count());
            assertTrue(run.jsonl().contains("ReactiveTest#deferred"));
            assertFalse(run.jsonl().contains("ReactiveTest#other"));
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(first).block(TIMEOUT));
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(second).block(TIMEOUT));
            recorder.end();
        } finally { first.dispose(); second.dispose(); }
    }

    @Test
    void ac_test_43_foreign_future_completion_keeps_owner_across_publish_on() throws Exception {
        var worker = Schedulers.newSingle("recording-future-worker");
        var foreign = Executors.newSingleThreadExecutor();
        var future = new CompletableFuture<Integer>();
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "future");
            var response = filter.filter(exchange(recorder.httpToken()), exchange -> Mono.fromFuture(future)
                    .publishOn(worker).doOnNext(value -> call("future-hop")).then()).toFuture();
            assertFalse(response.isDone());
            foreign.submit(() -> {
                assertNull(recorder.httpToken());
                future.complete(7);
                assertNull(recorder.httpToken());
            }).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            response.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals(1, run.count());
            assertTrue(run.jsonl().contains("ReactiveTest#future"));
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(worker).block(TIMEOUT));
        } finally { recorder.end(); foreign.shutdownNow(); worker.dispose(); }
    }

    @Test
    void ac_test_43_preassembled_future_restores_owner_before_application_callback() throws Exception {
        var foreign = Executors.newSingleThreadExecutor();
        var future = new CompletableFuture<Integer>();
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            var input = Mono.fromFuture(future);
            recorder.begin(run, "preassembled");
            var response = filter.filter(exchange(recorder.httpToken()), exchange ->
                    input.doOnNext(value -> call("read")).then()).toFuture();
            assertFalse(response.isDone());
            foreign.submit(() -> {
                assertNull(recorder.httpToken());
                future.complete(7);
                assertNull(recorder.httpToken());
            }).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            response.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals(1, run.count());
            assertTrue(run.jsonl().contains("ReactiveTest#preassembled"));
            assertFalse(run.audit.snapshot().failed());
        } finally { recorder.end(); foreign.shutdownNow(); }
    }

    @Test
    void ac_test_43_preassembled_cache_keeps_each_marked_subscribers_owner() throws Exception {
        var foreign = Executors.newSingleThreadExecutor();
        var future = new CompletableFuture<Integer>();
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            var input = Mono.fromFuture(future).cache();
            String first = recorder.begin(run, "cached-first");
            try {
                var firstResponse = filter.filter(exchange(recorder.httpToken()), exchange ->
                        input.doOnNext(value -> call("cached-read")).then()).toFuture();
                recorder.begin(run, "cached-second");
                var secondResponse = filter.filter(exchange(recorder.httpToken()), exchange ->
                        input.doOnNext(value -> call("cached-read")).then()).toFuture();
                assertFalse(firstResponse.isDone());
                assertFalse(secondResponse.isDone());
                foreign.submit(() -> {
                    assertNull(recorder.httpToken());
                    future.complete(7);
                    assertNull(recorder.httpToken());
                }).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                firstResponse.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                secondResponse.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                assertEquals(2, run.count());
                assertEquals(1, run.jsonl().lines().filter(line -> line.contains("ReactiveTest#cached-first")).count());
                assertEquals(1, run.jsonl().lines()
                        .filter(line -> line.contains("ReactiveTest#cached-second")).count());
                assertFalse(run.audit.snapshot().failed());
            } finally {
                recorder.end();
                try (var ignored = recorder.restoreToken(first)) { recorder.end(); }
            }
        } finally { foreign.shutdownNow(); }
    }

    @Test
    void ac_test_43_timer_sources_keep_owner_across_publish_on() {
        var timer = Schedulers.newSingle("recording-timer");
        var worker = Schedulers.newSingle("recording-timer-worker");
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "timer");
            filter.filter(exchange(recorder.httpToken()), exchange -> Mono.delay(Duration.ofMillis(1), timer)
                    .publishOn(worker).doOnNext(value -> call("delay-hop"))
                    .thenMany(Flux.interval(Duration.ofMillis(1), timer).take(2)
                            .publishOn(worker).doOnNext(value -> call("interval-hop"))).then()).block(TIMEOUT);
            assertEquals(3, run.count());
            assertTrue(run.jsonl().contains("ReactiveTest#timer"));
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(timer).block(TIMEOUT));
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(worker).block(TIMEOUT));
        } finally { recorder.end(); timer.dispose(); worker.dispose(); }
    }

    @Test
    void ac_test_43_captured_ancestry_survives_a_stopped_parent_without_reopening_observation() {
        var scheduler = Schedulers.newSingle("recording-ancestry");
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "ancestry");
            Observation parent = observation("parent").start();
            Mono<Void> result;
            try (var ignored = parent.openScope()) {
                result = filter.filter(exchange(null), exchange -> Mono.fromRunnable(() -> {
                    assertNull(registry.getCurrentObservation());
                    call("child");
                }).then().subscribeOn(scheduler));
            }
            parent.stop();
            result.block(TIMEOUT);
            assertEquals(2, run.count());
            assertFalse(run.jsonl().contains("\"root\":1"));
            assertEquals(0, run.audit.snapshot().linkageGaps());
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(scheduler).block(TIMEOUT));
            recorder.end();
        } finally { scheduler.dispose(); }
    }

    @Test
    void ac_test_43_signal_preserves_newer_ancestry_captured_when_scheduling() {
        var scheduler = Schedulers.newSingle("recording-signal-ancestry");
        var parentStopped = new CountDownLatch(1);
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "signalAncestry");
            filter.filter(exchange(recorder.httpToken()), exchange -> Mono.<Integer>create(sink -> {
                Observation parent = observation("parent").start();
                try (var ignored = parent.openScope()) {
                    scheduler.schedule(() -> {
                        try {
                            assertTrue(parentStopped.await(10, TimeUnit.SECONDS));
                            assertNull(registry.getCurrentObservation());
                            sink.success(1);
                        } catch (Throwable failure) { sink.error(failure); }
                    });
                } finally {
                    parent.stop();
                    parentStopped.countDown();
                }
            }).doOnNext(value -> {
                assertNull(registry.getCurrentObservation());
                call("child");
            }).then()).block(TIMEOUT);
            assertEquals(2, run.count());
            assertFalse(run.jsonl().contains("\"root\":1"), run.jsonl());
            assertEquals(0, run.audit.snapshot().linkageGaps());
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(scheduler).block(TIMEOUT));
        } finally { recorder.end(); scheduler.dispose(); }
    }

    @Test
    void ac_test_43_error_and_cancellation_restore_worker_and_caller_state() throws Exception {
        var scheduler = Schedulers.newSingle("recording-terminal");
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "terminal");
            String token = recorder.httpToken();
            var failure = new IllegalArgumentException("expected");
            var thrown = assertThrows(IllegalArgumentException.class, () -> filter.filter(exchange(token),
                    exchange -> Mono.defer(() -> { call("error"); return Mono.error(failure); })
                            .then().subscribeOn(scheduler)).block(TIMEOUT));
            assertSame(failure, thrown);
            var subscribed = new CountDownLatch(1);
            var cancelled = new CountDownLatch(1);
            var pending = filter.filter(exchange(token), exchange -> Mono.<Void>never()
                    .doOnSubscribe(ignored -> subscribed.countDown()).doOnCancel(() -> {
                        call("cancel");
                        cancelled.countDown();
                    }).subscribeOn(scheduler)).subscribe();
            assertTrue(subscribed.await(10, TimeUnit.SECONDS));
            pending.dispose();
            assertTrue(cancelled.await(10, TimeUnit.SECONDS));
            assertEquals(2, run.count());
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(scheduler).block(TIMEOUT));
            assertNotNull(recorder.httpToken());
            recorder.end();
            assertNull(recorder.httpToken());
        } finally { scheduler.dispose(); }
    }

    @Test
    void ac_test_43_unrelated_accessors_and_automatic_propagation_are_unchanged() {
        var unrelated = new ThreadLocal<String>();
        String key = getClass().getName() + ".unrelated";
        var global = ContextRegistry.getInstance();
        int accessors = global.getThreadLocalAccessors().size();
        global.registerThreadLocalAccessor(key, unrelated);
        unrelated.set("caller");
        String before = Mono.defer(() -> Mono.just(unrelated.get()))
                .contextWrite(Context.of(key, "reactor")).block(TIMEOUT);
        var scheduler = Schedulers.newSingle("recording-unrelated");
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "isolated");
            filter.filter(exchange(recorder.httpToken()), exchange -> Mono.fromRunnable(() -> {
                assertNull(unrelated.get());
                call("isolated");
            }).then().subscribeOn(scheduler)).contextWrite(Context.of(key, "reactor")).block(TIMEOUT);
            assertEquals("caller", unrelated.get());
            assertEquals(before, Mono.defer(() -> Mono.just(unrelated.get()))
                    .contextWrite(Context.of(key, "reactor")).block(TIMEOUT));
            assertTrue(global.getThreadLocalAccessors().stream().anyMatch(accessor -> key.equals(accessor.key())));
            recorder.end();
        } finally {
            scheduler.dispose();
            assertEquals(before, Mono.defer(() -> Mono.just(unrelated.get()))
                    .contextWrite(Context.of(key, "reactor")).block(TIMEOUT));
            global.removeThreadLocalAccessor(key);
            unrelated.remove();
            assertEquals(accessors, global.getThreadLocalAccessors().size());
        }
    }

    @Test
    void ac_test_43_context_destruction_and_failed_refresh_remove_only_their_own_hook() {
        String otherHook = getClass().getName() + ".other";
        var scheduled = new AtomicInteger();
        var assembled = new AtomicReference<Publisher<Object>>();
        Schedulers.onScheduleHook(otherHook, task -> { scheduled.incrementAndGet(); return task; });
        Hooks.onEachOperator(otherHook, publisher -> { assembled.set(publisher); return publisher; });
        Runnable task = () -> { };
        try {
            for (boolean fail : new boolean[] {false, true}) {
                RecordingReactiveFilter filter;
                try (var context = new GenericReactiveWebApplicationContext()) {
                    RecordingReactiveFilter.install(context, recorder);
                    filter = (RecordingReactiveFilter) context.getBeanFactory()
                            .getSingleton(RecordingReactiveFilter.class.getName());
                    assertNotSame(task, scheduleWithin(filter, task));
                    assertLiftWithin(filter, assembled, true);
                    if (fail) {
                        context.registerBean("failure", Object.class, () -> {
                            throw new IllegalStateException("expected refresh failure");
                        });
                        assertThrows(org.springframework.beans.BeansException.class, context::refresh);
                    } else { context.refresh(); }
                }
                int before = scheduled.get();
                assertSame(task, scheduleWithin(filter, task));
                assertLiftWithin(filter, assembled, false);
                assertTrue(scheduled.get() > before);
            }
        } finally { Hooks.resetOnEachOperator(otherHook); Schedulers.resetOnScheduleHook(otherHook); }
    }

    @Test
    void ac_test_43_cached_contexts_share_hook_until_last_close_and_close_is_idempotent() {
        var other = new ModuleCallRecorder(id -> Mode.INTERNAL);
        Runnable task = () -> { };
        String observer = getClass().getName() + ".cached";
        var assembled = new AtomicReference<Publisher<Object>>();
        Hooks.onEachOperator(observer, publisher -> { assembled.set(publisher); return publisher; });
        try (var first = new RecordingReactiveFilter(recorder, id -> false);
                var second = new RecordingReactiveFilter(other, id -> false)) {
            assertNotSame(task, scheduleWithin(first, task));
            assertLiftWithin(first, assembled, true);
            first.close();
            first.close();
            assertNotSame(task, scheduleWithin(second, task));
            assertLiftWithin(second, assembled, true);
            second.close();
            assertSame(task, scheduleWithin(second, task));
            assertLiftWithin(second, assembled, false);
        } finally { Hooks.resetOnEachOperator(observer); }
    }

    private void assertLiftWithin(RecordingReactiveFilter filter,
            AtomicReference<Publisher<Object>> assembled, boolean installed) {
        filter.filter(exchange(null), exchange -> {
            assembled.set(null);
            var publisher = Flux.range(1, 2);
            assertNotNull(assembled.get());
            if (installed) { assertNotSame(assembled.get(), publisher); }
            else { assertSame(assembled.get(), publisher); }
            return Mono.empty();
        }).block(TIMEOUT);
    }

    private Runnable scheduleWithin(RecordingReactiveFilter filter, Runnable task) {
        var scheduled = new AtomicReference<Runnable>();
        filter.filter(exchange(null), exchange -> Mono.fromRunnable(() ->
                scheduled.set(Schedulers.onSchedule(task)))).block(TIMEOUT);
        return scheduled.get();
    }

    @Test
    void ac_test_43_invalid_conflicting_and_late_tokens_are_audited_and_loopback_is_excluded() {
        try (var filter = new RecordingReactiveFilter(recorder, id -> id.equals("beta"))) {
            recorder.begin(run, "original");
            String first = recorder.httpToken();
            recorder.end();
            filter.filter(exchange(first), exchange -> Mono.fromRunnable(() -> call("late"))).block(TIMEOUT);
            filter.filter(exchange("unknown"), exchange -> Mono.fromRunnable(() -> call("invalid"))).block(TIMEOUT);
            recorder.begin(run, "second");
            String second = recorder.httpToken();
            recorder.end();
            var conflicting = MockServerWebExchange.from(MockServerHttpRequest.get("/alpha")
                    .header(TestRecordingHeader.NAME, first, second));
            filter.filter(conflicting, exchange -> Mono.fromRunnable(() -> call("conflict"))).block(TIMEOUT);
            var loopback = MockServerWebExchange.from(MockServerHttpRequest.get("/beta/read")
                    .header(TestRecordingHeader.NAME, "unknown"));
            filter.filter(loopback, exchange -> Mono.fromRunnable(() -> call("excluded"))).block(TIMEOUT);
            assertEquals(1, run.audit.snapshot().late());
            assertEquals(2, recorder.contextAudit().unattributed());
            assertEquals(0, run.count());
            assertNull(recorder.httpToken());
        }
    }

    @Test
    void ac_test_43_installs_only_in_reactive_context_and_reports_capability_without_dormant_beans(
            @TempDir Path directory) throws Exception {
        try (var ordinary = new GenericApplicationContext()) {
            RecordingReactiveFilter.install(ordinary, recorder);
            assertFalse(ordinary.getBeanFactory().containsSingleton(RecordingReactiveFilter.class.getName()));
            assertFalse(recorder.capabilities().get("reactor"));
            assertFalse(recorder.capabilities().get("http-reactive"));
        }
        var created = new AtomicInteger();
        try (var context = new GenericReactiveWebApplicationContext()) {
            var dormant = new RootBeanDefinition(Object.class, () -> {
                created.incrementAndGet();
                return new Object();
            });
            dormant.setLazyInit(true);
            context.registerBeanDefinition("noneModuleRoute", dormant);
            RecordingReactiveFilter.install(context, recorder);
            assertTrue(context.getBeanFactory().containsSingleton(RecordingReactiveFilter.class.getName()));
            assertEquals(0, created.get());
            assertTrue(recorder.capabilities().get("reactor"));
            assertTrue(recorder.capabilities().get("http-reactive"));
            recorder.begin(run, "capability");
            recorder.end();
            new ModuleCallEvidenceFile(directory, run.className).publish("run", run, "complete");
            assertTrue(Files.readString(directory.resolve(run.className + ".jsonl")).contains("\"reactor\":true"));
            assertTrue(Files.readString(directory.resolve(run.className + ".jsonl"))
                    .contains("\"http-reactive\":true"));
            context.refresh();
        }
        assertEquals(0, created.get());
    }

    @Test
    void ac_test_43_unmarked_chains_preserve_results_errors_and_scalar_block() {
        var off = unmarkedOutcome();
        assertEquals(new UnmarkedOutcome(List.of(4, 6, 8), IllegalStateException.class, "unmarked", 7), off);
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            assertEquals(off, unmarkedOutcome());
        }
    }

    private UnmarkedOutcome unmarkedOutcome() {
        var values = Flux.range(1, 4).map(value -> value * 2).filter(value -> value > 2).collectList().block(TIMEOUT);
        var failure = new IllegalStateException("unmarked");
        var thrown = assertThrows(IllegalStateException.class, () ->
                Mono.error(failure).map(value -> value).block(TIMEOUT));
        assertSame(failure, thrown);
        assertNull(recorder.httpToken());
        return new UnmarkedOutcome(values, thrown.getClass(), thrown.getMessage(), Mono.just(7).block());
    }

    private record UnmarkedOutcome(List<Integer> values, Class<?> exception, String message, Integer scalar) { }

    @Test
    void ac_test_43_scalar_and_callable_sources_retain_identity_inside_request() {
        String observer = getClass().getName() + ".scalar";
        var assembled = new AtomicReference<Publisher<Object>>();
        Hooks.onEachOperator(observer, publisher -> { assembled.set(publisher); return publisher; });
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            recorder.begin(run, "scalar");
            filter.filter(exchange(recorder.httpToken()), exchange -> Mono.fromRunnable(() -> {
                assertTrue(Schedulers.isInNonBlockingThread());
                List<Supplier<Publisher<?>>> factories = List.of(
                        () -> Mono.just(7), () -> Mono.fromCallable(() -> 7), () -> Flux.just(7));
                for (var factory : factories) {
                    var publisher = factory.get();
                    assertSame(assembled.get(), publisher, publisher.getClass().getName());
                }
                assertEquals(7, Mono.just(7).block());
            }).then().subscribeOn(Schedulers.parallel())).block(TIMEOUT);
        } finally { recorder.end(); Hooks.resetOnEachOperator(observer); }
    }

    @Test
    void ac_test_43_scalar_block_on_parallel_scheduler_matches_recording_off() {
        BlockingOutcome off = scalarBlockOnParallel();
        assertEquals(new BlockingOutcome(7, null, null), off);
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            assertEquals(off, scalarBlockOnParallel());
        }
    }

    private BlockingOutcome scalarBlockOnParallel() {
        return Mono.fromCallable(() -> {
            try { return new BlockingOutcome(Mono.just(7).block(), null, null); }
            catch (RuntimeException failure) {
                return new BlockingOutcome(null, failure.getClass(), failure.getMessage());
            }
        }).subscribeOn(Schedulers.parallel()).block(TIMEOUT);
    }

    private record BlockingOutcome(Integer value, Class<?> exception, String message) { }

    @Test
    void ac_test_43_specialized_publishers_keep_types_fusion_scanning_and_results() {
        String monoStep = Scannable.from(Mono.just(1)).stepName();
        String connectableStep = Scannable.from(Flux.just(1).publish()).stepName();
        var scheduler = Schedulers.newParallel("recording-specialized", 2);
        try (var filter = new RecordingReactiveFilter(recorder, id -> false)) {
            assertEquals(monoStep, Scannable.from(Mono.just(1)).stepName());
            assertEquals(connectableStep, Scannable.from(Flux.just(1).publish()).stepName());
            publisherPaths(scheduler).block(TIMEOUT);
            recorder.begin(run, "publishers");
            String token = recorder.httpToken();
            filter.filter(exchange(token), exchange -> publisherPaths(scheduler)
                    .then(Mono.fromRunnable(() -> call("publishers")))).block(TIMEOUT);
            assertEquals(1, run.count());
            assertTrue(run.jsonl().contains("ReactiveTest#publishers"));
            assertNull(Mono.fromCallable(recorder::httpToken).subscribeOn(scheduler).block(TIMEOUT));
            recorder.end();
            assertNull(recorder.httpToken());
        } finally { scheduler.dispose(); }
    }

    private Mono<Void> publisherPaths(Scheduler scheduler) {
        ConnectableFlux<Integer> published = Flux.just(1).publish();
        ConnectableFlux<Integer> replayed = Flux.just(2).replay();
        Mono<Integer> mono = Mono.just(3);
        ParallelFlux<Integer> parallel = Flux.range(4, 2).parallel(2).runOn(scheduler);
        Flux<Integer> source = Flux.just(6).name("recording-source");
        assertInstanceOf(ConnectableFlux.class, published);
        assertInstanceOf(ConnectableFlux.class, replayed);
        assertInstanceOf(Mono.class, mono);
        assertInstanceOf(ParallelFlux.class, parallel);
        assertInstanceOf(Fuseable.class, mono);
        assertInstanceOf(Fuseable.class, source);
        assertTrue(Scannable.from(source).isScanAvailable());
        assertEquals("recording-source", Scannable.from(source).name());
        assertTrue(Scannable.from(published).isScanAvailable());
        assertTrue(Scannable.from(replayed).isScanAvailable());
        assertTrue(Scannable.from(parallel).isScanAvailable());
        Flux<Integer> grouped = source.map(value -> value).filter(value -> value > 0)
                .publishOn(scheduler).groupBy(value -> "group").flatMap(group -> {
            assertInstanceOf(GroupedFlux.class, group);
            assertEquals("group", group.key());
            assertTrue(Scannable.from(group).isScanAvailable());
            return group.map(value -> value);
        });
        return Flux.concat(published.autoConnect(), replayed.autoConnect(), mono, parallel.sequential(),
                        grouped, Flux.just(7).share())
                .collectList().doOnNext(values ->
                        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), values.stream().sorted().toList()))
                .then();
    }

    private MockServerWebExchange exchange(String token) {
        var request = MockServerHttpRequest.get("/alpha/read");
        if (token != null) { request.header(TestRecordingHeader.NAME, token); }
        return MockServerWebExchange.from(request);
    }

    private void call(String method) { observation(method).start().stop(); }

    private Observation observation(String method) {
        return Observation.createNotStarted("topolith.module.call", () -> {
            var context = new ModuleCallContext("alpha", Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, method);
            context.setName("topolith.module.call");
            context.setCallerModule("_host");
            return context;
        }, registry);
    }
}
