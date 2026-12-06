package io.github.rey5137.topolith.spring.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.mock.env.MockEnvironment;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModuleCallRecordingExclusiveContextTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    @TempDir Path directory;

    @Test
    void ac_test_46_binding_is_permanent_and_repeated_binding_and_second_owner_fail() {
        try (var fixture = new Fixture("example.Exclusive")) {
            fixture.bind();
            assertEquals("exclusive-context", fixture.recorder.policy());
            assertTrue(fixture.recorder.capabilities().get("exclusive-context"));
            rejected(() -> TopolithRecordingActivities.exclusiveContext(fixture.context));
            rejected(() -> fixture.recorder.begin(fixture.run, "second"));
            fixture.recorder.end();
            rejected(() -> fixture.recorder.begin(new ModuleCallRecorder.Run("example.Other"), "owner"));
            fixture.call("_host", "alpha", "late").stop();
            assertEquals(1, fixture.run.audit.snapshot().late());
            assertEquals("example.Exclusive#owner",
                    fixture.run.audit.snapshot().reasons().getFirst().reason().test());
            assertEquals(0, fixture.run.count());
        }
    }

    @Test
    void ac_test_46_missing_owner_fails_setup_with_tl0084() {
        new ApplicationContextRunner().withInitializer(context -> {
            context.getBeanFactory().registerSingleton(ModuleCallRecorder.class.getName(),
                    new ModuleCallRecorder(id -> Mode.INTERNAL));
            context.addBeanFactoryPostProcessor(beans -> TopolithRecordingActivities.exclusiveContext(context));
        }).run(context -> assertEquals(TopolithCode.TL0084,
                assertInstanceOf(TopolithException.class, context.getStartupFailure()).code()));
    }

    @Test
    void ac_test_46_previously_used_context_or_finished_invocation_cannot_be_bound() {
        try (var fixture = new Fixture("example.Reused")) {
            fixture.recorder.begin(fixture.run, "first");
            fixture.recorder.end();
            fixture.recorder.begin(fixture.run, "second");
            rejected(() -> TopolithRecordingActivities.exclusiveContext(fixture.context));
            assertEquals("causal", fixture.recorder.policy());
            assertFalse(fixture.recorder.capabilities().get("exclusive-context"));
        }
        try (var fixture = new Fixture("example.Finished")) {
            String token = fixture.recorder.begin(fixture.run, "finished");
            fixture.recorder.end();
            try (var ignored = fixture.recorder.restoreToken(token)) {
                rejected(() -> TopolithRecordingActivities.exclusiveContext(fixture.context));
            }
        }
    }

    @Test
    void ac_test_46_exclusive_marker_survives_release_without_retaining_the_owner() {
        try (var fixture = new Fixture("example.Session")) {
            var environment = new MockEnvironment()
                    .withProperty("topolith.test.record-calls.directory", directory.toString());
            ModuleCallRecorder.Run owner;
            try (var session = RecordingSession.open()) {
                owner = fixture.recorder.recording(environment).testClass(fixture.run.className);
                fixture.recorder.begin(owner, "owner");
                TopolithRecordingActivities.exclusiveContext(fixture.context);
                fixture.recorder.end();
            }
            assertTrue(fixture.context.isActive());
            assertFalse(fixture.recorder.hasRecordingState());
            assertFalse(owner.hasRecordingState());
            var next = RecordingSession.open();
            try {
                rejected(() -> fixture.recorder.recording(environment));
                fixture.call("_host", "alpha", "late-session").stop();
                assertEquals(0, owner.audit.snapshot().eligibleStarts());
                assertTrue(owner.audit.snapshot().reasons().isEmpty());
                assertEquals(0, owner.count());
            } finally { rejected(next::close); }
        }
    }

    @Test
    void ac_test_46_independent_contexts_capture_all_activity_routes_concurrently() throws Exception {
        try (var first = new Fixture("example.First"); var second = new Fixture("example.Second")) {
            first.bind();
            second.bind();
            var ready = new CountDownLatch(2);
            var release = new CountDownLatch(1);
            var one = CompletableFuture.runAsync(() -> activity(first, ready, release));
            var two = CompletableFuture.runAsync(() -> activity(second, ready, release));
            try {
                assertTrue(ready.await(10, TimeUnit.SECONDS));
            } finally { release.countDown(); }
            CompletableFuture.allOf(one, two).get(10, TimeUnit.SECONDS);
            for (var fixture : List.of(first, second)) {
                assertEquals(6, fixture.run.count());
                var audit = fixture.run.audit.snapshot();
                assertEquals(6, audit.attributed());
                assertEquals(0, audit.autonomous());
                assertEquals(0, audit.linkageGaps());
                assertFalse(audit.failed());
                assertEquals(0, fixture.recorder.contextAudit().eligibleStarts());
                for (String method : List.of("common-pool", "executor", "scheduled", "listener", "http", "reactive")) {
                    assertTrue(fixture.run.jsonl().contains("\"method\":\"" + method + "\""), method);
                }
            }
            assertFalse(first.run.jsonl().contains("example.Second"));
            assertFalse(second.run.jsonl().contains("example.First"));
        }
    }

    @Test
    void ac_test_46_opaque_module_work_stays_unlinked_while_captured_ancestry_is_preserved() throws Exception {
        try (var fixture = new Fixture("example.Linkage"); var executor = Executors.newSingleThreadExecutor()) {
            fixture.bind();
            Observation parent = fixture.call("_host", "alpha", "parent");
            Runnable captured;
            try (var ignored = parent.openScope()) {
                captured = TopolithRecordingExecutors.runnable(fixture.context,
                        () -> fixture.call("alpha", "beta", "linked").stop());
            }
            parent.stop();
            executor.submit(captured).get(10, TimeUnit.SECONDS);
            executor.submit(() -> {
                Observation opaque = fixture.call("alpha", "beta", "opaque");
                try (var ignored = opaque.openScope()) { fixture.call("beta", "gamma", "opaque-child").stop(); }
                opaque.stop();
            }).get(10, TimeUnit.SECONDS);
            assertEquals(2, fixture.run.count());
            fixture.run.jsonl().lines().forEach(line -> assertEquals(0,
                    JsonMapper.builder().build().readTree(line).path("roots").get(0).path("root").asInt()));
            assertFalse(fixture.run.jsonl().contains("opaque"));
            assertEquals(2, fixture.run.audit.snapshot().linkageGaps());
            assertEquals(2, fixture.run.audit.snapshot().unlinkedAttributed());
            assertTrue(fixture.run.audit.snapshot().failed());
            assertTrue(fixture.run.audit.snapshot().reasons().stream()
                    .allMatch(entry -> entry.reason().test().equals("example.Linkage#owner")));
        }
    }

    @Test
    void ac_test_46_exclusive_ownership_does_not_hide_invalid_http_tokens_or_loopback() throws Exception {
        try (var fixture = new Fixture("example.Http"); var executor = Executors.newSingleThreadExecutor()) {
            fixture.bind();
            executor.submit(() -> {
                var request = new MockHttpServletRequest("GET", "/alpha/read");
                request.addHeader(TestRecordingHeader.NAME, "invalid");
                try {
                    new RecordingServletFilter(fixture.recorder).doFilter(request, new MockHttpServletResponse(),
                            (wrapped, response) -> fixture.call("_host", "alpha", "invalid").stop());
                } catch (Exception failure) { throw new AssertionError(failure); }
                try (var ignored = fixture.recorder.identify(ModuleCallRecorder.Activity.LOOPBACK)) {
                    fixture.call("_host", "alpha", "loopback").stop();
                }
            }).get(10, TimeUnit.SECONDS);
            assertEquals(0, fixture.run.count());
            assertEquals(1, fixture.recorder.contextAudit().unattributed());
            assertEquals("invalid-token", fixture.recorder.contextAudit().reasons().getFirst().reason().code());
            assertTrue(fixture.recorder.contextAudit().failed());
            assertEquals(0, fixture.run.audit.snapshot().eligibleStarts());
        }
    }

    @Test
    void ac_test_46_unpropagated_work_is_tracked_and_late_calls_keep_the_original_owner() throws Exception {
        try (var fixture = new Fixture("example.Late"); var executor = Executors.newSingleThreadExecutor()) {
            fixture.bind();
            var tracked = executor.submit(() -> fixture.recorder.track()).get(10, TimeUnit.SECONDS);
            assertEquals(1, fixture.run.audit.snapshot().outstanding());
            assertEquals(0, fixture.recorder.contextAudit().outstanding());
            fixture.recorder.end();
            executor.submit(() -> {
                try (tracked) { fixture.call("_host", "alpha", "late").stop(); }
            }).get(10, TimeUnit.SECONDS);
            var audit = fixture.run.audit.snapshot();
            assertEquals(1, audit.late());
            assertEquals(0, audit.outstanding());
            assertFalse(audit.failed());
            assertEquals("example.Late#owner", audit.reasons().getFirst().reason().test());
            assertEquals(0, fixture.run.count());
        }
    }

    @Test
    void ac_test_46_evidence_labels_exclusive_mixed_and_each_manifest_context() throws Exception {
        try (var exclusive = new Fixture("example.Policy"); var causal = new Fixture("example.Causal")) {
            exclusive.bind();
            var file = new ModuleCallEvidenceFile(directory, exclusive.run.className);
            file.publish("run", exclusive.run, "open");
            Path evidence = directory.resolve(exclusive.run.className + ".jsonl");
            assertEquals("exclusive-context", audit(evidence).path("policy").asString());
            assertTrue(audit(evidence).path("capabilities").path("exclusive-context").asBoolean());
            causal.recorder.begin(exclusive.run, "causal");
            file.publish("run", exclusive.run, "complete");
            assertEquals("mixed", audit(evidence).path("policy").asString());
            var session = new RecordingSession.Run(directory.resolve("manifest"), "run", 10);
            session.context(exclusive.recorder);
            session.context(causal.recorder);
            session.publish();
            JsonNode contexts = JsonMapper.builder().build()
                    .readTree(Files.readString(directory.resolve("manifest/manifest.json"))).path("contexts");
            assertEquals(2, contexts.size());
            boolean exclusiveSeen = false;
            boolean causalSeen = false;
            for (JsonNode context : contexts) {
                String policy = context.path("policy").asString();
                assertEquals(policy.equals("exclusive-context"),
                        context.path("capabilities").path("exclusive-context").asBoolean());
                exclusiveSeen |= policy.equals("exclusive-context");
                causalSeen |= policy.equals("causal");
            }
            assertTrue(exclusiveSeen && causalSeen);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_46_off_and_none_leave_dormant_beans_and_record_no_entries(boolean enabled) {
        var dormant = new AtomicInteger();
        new ApplicationContextRunner().withInitializer(context -> {
            new TopolithContextCustomizerFactory().createContextCustomizer(getClass(), List.of())
                    .customizeContext(context, null);
            var definition = new RootBeanDefinition(Object.class, () -> {
                dormant.incrementAndGet();
                return new Object();
            });
            definition.setLazyInit(true);
            ((GenericApplicationContext) context).registerBeanDefinition("noneActivity", definition);
        }).withPropertyValues("topolith.test.record-calls=" + enabled)
                .withBean(ObservationRegistry.class, ObservationRegistry::create)
                .withBean(Topology.class, () -> {
                    var topology = mock(Topology.class);
                    when(topology.mode(anyString())).thenReturn(Mode.NONE);
                    return topology;
                }).run(context -> {
                    assertNull(context.getStartupFailure());
                    var application = context.getSourceApplicationContext();
                    if (enabled) {
                        var recorder = context.getBean(ModuleCallRecorder.class.getName(), ModuleCallRecorder.class);
                        var run = new ModuleCallRecorder.Run("example.None");
                        recorder.begin(run, "owner");
                        TopolithRecordingActivities.exclusiveContext(application);
                        var registry = context.getBean(ObservationRegistry.class);
                        var absent = new ModuleCallContext("absent", Mode.NONE,
                                ModuleCallRecorderTest.Contract.class, "none");
                        absent.setCallerModule("_host");
                        Observation.createNotStarted("topolith.module.call", () -> absent, registry).start().stop();
                        assertEquals(0, run.count());
                        assertEquals(0, run.audit.snapshot().eligibleStarts());
                        assertEquals(0, recorder.contextAudit().eligibleStarts());
                        recorder.end();
                    } else {
                        TopolithRecordingActivities.exclusiveContext(application);
                        assertFalse(application.getBeanFactory().containsSingleton(ModuleCallRecorder.class.getName()));
                    }
                    assertEquals(0, dormant.get());
                    assertFalse(application.getBeanFactory().containsSingleton("noneActivity"));
                });
    }

    private static void activity(Fixture fixture, CountDownLatch ready, CountDownLatch release) {
        var scheduler = new ThreadPoolTaskScheduler();
        var reactor = Schedulers.newSingle("exclusive-reactive");
        fixture.recorder.postProcessBeforeInitialization(scheduler, "scheduled");
        scheduler.initialize();
        try (var executor = Executors.newSingleThreadExecutor();
                var filter = new RecordingReactiveFilter(fixture.recorder, id -> false)) {
            ready.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            fixture.call("_host", "alpha", "common-pool").stop();
            executor.submit(() -> fixture.call("_host", "alpha", "executor").stop()).get(10, TimeUnit.SECONDS);
            TopolithRecordingActivities.scheduler(fixture.context, scheduler)
                    .schedule(() -> fixture.call("_host", "alpha", "scheduled").stop(), Instant.now())
                    .get(10, TimeUnit.SECONDS);
            var delivered = new CompletableFuture<String>();
            var events = new SimpleApplicationEventMulticaster();
            events.setTaskExecutor(executor);
            events.addApplicationListener((ApplicationListener<ActivityEvent>) event -> {
                try (var ignored = TopolithRecordingActivities.brokerScope(fixture.context)) {
                    fixture.call("_host", "alpha", "listener").stop();
                    delivered.complete(Thread.currentThread().getName());
                } catch (Throwable failure) { delivered.completeExceptionally(failure); }
            });
            String publisher = Thread.currentThread().getName();
            events.multicastEvent(new ActivityEvent(fixture));
            assertNotEquals(publisher, delivered.get(10, TimeUnit.SECONDS));
            new RecordingServletFilter(fixture.recorder).doFilter(
                    new MockHttpServletRequest("GET", "/alpha/read"), new MockHttpServletResponse(),
                    (request, response) -> fixture.call("_host", "alpha", "http").stop());
            filter.filter(MockServerWebExchange.from(MockServerHttpRequest.get("/alpha/read")), exchange ->
                    Mono.just("value").publishOn(reactor)
                            .doOnNext(value -> fixture.call("_host", "alpha", "reactive").stop())
                            .then().subscribeOn(reactor)).block(TIMEOUT);
        } catch (Exception failure) { throw new AssertionError(failure); }
        finally { scheduler.shutdown(); reactor.dispose(); }
    }

    private static void rejected(Runnable action) {
        assertEquals(TopolithCode.TL0084, assertThrows(TopolithException.class, action::run).code());
    }

    private static JsonNode audit(Path path) throws Exception {
        return JsonMapper.builder().build().readTree(Files.readAllLines(path).getLast());
    }

    private static Observation observation(ObservationRegistry registry, String caller, String callee, String method) {
        return Observation.createNotStarted("topolith.module.call", () -> {
            var context = new ModuleCallContext(callee, Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, method);
            context.setName("topolith.module.call");
            context.setCallerModule(caller);
            return context;
        }, registry);
    }

    private static final class ActivityEvent extends ApplicationEvent {
        ActivityEvent(Object source) { super(source); }
    }

    private static final class Fixture implements AutoCloseable {
        final ModuleCallRecorder recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        final ObservationRegistry registry = ObservationRegistry.create();
        final GenericApplicationContext context = new GenericApplicationContext();
        final ModuleCallRecorder.Run run;

        Fixture(String className) {
            run = new ModuleCallRecorder.Run(className);
            registry.observationConfig().observationHandler(recorder);
            context.getBeanFactory().registerSingleton(ModuleCallRecorder.class.getName(), recorder);
            context.refresh();
        }

        void bind() {
            recorder.begin(run, "owner");
            TopolithRecordingActivities.exclusiveContext(context);
        }

        Observation call(String caller, String callee, String method) {
            return observation(registry, caller, callee, method).start();
        }

        @Override public void close() { recorder.end(); context.close(); }
    }
}
