package io.github.rey5137.topolith.spring.test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.boot.EventTransport.Subscription;
import io.github.rey5137.topolith.spring.boot.internal.OutboundEvent;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ConcurrentTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModuleCallRecordingActivitiesTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_42_scheduled_ticks_do_not_inherit_registration_test_or_change_delivery(boolean enabled) {
        var run = new ModuleCallRecorder.Run("scheduled");
        var state = new ScheduledState();
        runner(enabled).withBean(ModuleCallRecorder.Run.class, () -> run)
                .withBean(ScheduledState.class, () -> state).withUserConfiguration(ScheduledHost.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    await(state.delivered);
                    assertEquals(Set.of("default", "qualified", "once"), Set.copyOf(state.calls));
                    assertTrue(state.threads.contains("selected-1"));
                    assertTrue(context.getBean("taskScheduler", ThreadPoolTaskScheduler.class)
                            .getScheduledThreadPoolExecutor().getQueue().size() >= 1);
                    if (enabled) {
                        var recorder = recorder(context.getSourceApplicationContext());
                        assertEquals(0, run.count());
                        assertEquals(0, run.audit.snapshot().outstanding());
                        assertEquals(3, recorder.contextAudit().unattributed());
                        assertEquals(3, recorder.contextAudit().autonomous());
                        assertFalse(recorder.contextAudit().failed());
                        assertTrue(recorder.contextAudit().reasons().stream()
                                .allMatch(entry -> entry.reason().code().equals("autonomous-scheduled")));
                        recorder.end();
                    }
                });
    }

    @Test
    void ac_test_42_explicit_scope_attributes_annotation_ticks_and_keeps_the_existing_decorator() {
        var run = new ModuleCallRecorder.Run("controlled-annotation");
        var state = new ControlledState();
        runner(true).withBean(ModuleCallRecorder.Run.class, () -> run).withBean(ControlledState.class, () -> state)
                .withUserConfiguration(ControlledHost.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    state.registrationScope.close();
                    await(state.delivered);
                    assertTrue(run.audit.await(1000));
                    assertEquals(1, state.decorated.get());
                    assertEquals(1, run.count());
                    assertEquals(0, recorder(context.getSourceApplicationContext()).contextAudit().eligibleStarts());
                    recorder(context.getSourceApplicationContext()).end();
                });
    }

    @Test
    void ac_test_42_application_scheduling_configurer_keeps_its_selected_scheduler() {
        var run = new ModuleCallRecorder.Run("configured");
        var state = new ScheduledState();
        runner(true).withBean(ModuleCallRecorder.Run.class, () -> run).withBean(ScheduledState.class, () -> state)
                .withUserConfiguration(ScheduledHost.class, CustomScheduling.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    await(state.delivered);
                    assertTrue(state.threads.stream().allMatch(thread -> thread.startsWith("custom-")));
                    assertEquals(3, recorder(context.getSourceApplicationContext()).contextAudit().autonomous());
                    assertEquals(0, run.count());
                    recorder(context.getSourceApplicationContext()).end();
                });
    }

    @Test
    void ac_test_42_unavailable_registration_scheduler_fails_closed_with_tl0084() {
        runner(true).withBean(ModuleCallRecorder.Run.class, () -> new ModuleCallRecorder.Run("unavailable"))
                .withBean(ScheduledState.class, ScheduledState::new).withUserConfiguration(ScheduledHost.class)
                .withBean("clearScheduler", SchedulingConfigurer.class, () -> registrar -> registrar.setScheduler(null))
                .run(context -> assertEquals(TopolithCode.TL0084,
                        assertInstanceOf(TopolithException.class, context.getStartupFailure()).code()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"trigger", "instant", "rate-start", "rate", "delay-start", "delay"})
    void ac_test_42_explicit_scheduled_scope_captures_stopped_ancestry_for_every_scheduler_route(String route) {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorder);
        var run = new ModuleCallRecorder.Run("controlled");
        try (var context = context(recorder); var worker = Executors.newSingleThreadScheduledExecutor()) {
            TaskScheduler original = new ConcurrentTaskScheduler(worker);
            TaskScheduler scheduler = TopolithRecordingActivities.scheduler(context, original);
            assertSame(scheduler, TopolithRecordingActivities.scheduler(context, scheduler));
            recorder.begin(run, "controlled");
            var parent = call(registry, "alpha", "beta");
            var delivered = new CountDownLatch(1);
            var stopped = new CountDownLatch(1);
            var first = new AtomicInteger();
            java.util.concurrent.ScheduledFuture<?> future;
            try (var ignored = parent.openScope();
                    var scheduled = TopolithRecordingActivities.scheduledScope(context)) {
                Runnable tick = () -> {
                    if (first.getAndIncrement() == 0) {
                        await(stopped);
                        call(registry, "beta", "alpha").stop();
                        delivered.countDown();
                    }
                };
                Instant start = Instant.now().plusMillis(50);
                Duration period = Duration.ofHours(1);
                future = switch (route) {
                    case "trigger" -> {
                        var triggers = new AtomicInteger();
                        yield scheduler.schedule(tick, trigger -> triggers.getAndIncrement() == 0 ? start : null);
                    }
                    case "instant" -> scheduler.schedule(tick, start);
                    case "rate-start" -> scheduler.scheduleAtFixedRate(tick, start, period);
                    case "rate" -> scheduler.scheduleAtFixedRate(tick, period);
                    case "delay-start" -> scheduler.scheduleWithFixedDelay(tick, start, period);
                    case "delay" -> scheduler.scheduleWithFixedDelay(tick, period);
                    default -> throw new AssertionError(route);
                };
            }
            parent.stop();
            stopped.countDown();
            await(delivered);
            assertNotNull(future);
            future.cancel(false);
            assertEquals(2, run.count());
            assertTrue(run.jsonl().contains("\"chain\":[\"alpha\",\"beta\",\"alpha\"]"));
            assertFalse(run.jsonl().contains("\"root\":1"));
            assertEquals(0, recorder.contextAudit().eligibleStarts());
            recorder.end();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_42_async_multicaster_captures_at_submission_without_changing_delivery(boolean enabled) {
        var state = new ListenerState();
        runner(enabled).withBean(ListenerState.class, () -> state)
                .withUserConfiguration(MulticasterHost.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    var recorder = enabled ? recorder(context.getSourceApplicationContext()) : null;
                    var run = new ModuleCallRecorder.Run("multicaster");
                    var executor = context.getBean(ThreadPoolTaskExecutor.class);
                    var blocked = new CountDownLatch(1);
                    var release = new CountDownLatch(1);
                    executor.execute(() -> { blocked.countDown(); await(release); });
                    await(blocked);
                    try {
                        if (enabled) { recorder.begin(run, "multicaster"); }
                        var parent = call(context.getBean(ObservationRegistry.class), "alpha", "beta");
                        try (var ignored = parent.openScope()) { context.publishEvent(new AsyncEvent()); }
                        parent.stop();
                        assertTrue(state.deliveries.isEmpty());
                        release.countDown();
                        executor.submit(() ->
                                assertFalse(TransactionSynchronizationManager.isActualTransactionActive()))
                                .get(5, TimeUnit.SECONDS);
                        assertEquals(List.of(new Delivery("multicaster", false, 0)), state.deliveries);
                        if (enabled) {
                            assertEquals(2, run.count());
                            assertTrue(run.jsonl().contains("\"chain\":[\"alpha\",\"beta\",\"alpha\"]"));
                            assertFalse(run.jsonl().contains("\"root\":1"));
                            assertEquals(0, recorder.contextAudit().eligibleStarts());
                            assertTrue(run.audit.await(1000));
                            assertEquals(0, run.audit.snapshot().outstanding());
                        }
                    } finally {
                        release.countDown();
                        if (recorder != null) { recorder.end(); }
                    }
                });
    }

    @Test
    void ac_test_42_private_scheduled_ticks_are_autonomous_and_clear_identity_after_failure() throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorder);
        var run = new ModuleCallRecorder.Run("registration");
        try (var context = context(recorder); var worker = Executors.newSingleThreadScheduledExecutor()) {
            recorder.begin(run, "registration");
            var scheduler = TopolithRecordingActivities.scheduler(context, new ConcurrentTaskScheduler(worker));
            var failed = scheduler.schedule(() -> {
                call(registry, "_host", "alpha").stop();
                throw new IllegalStateException("tick failed");
            }, Instant.now());
            assertNotNull(failed);
            assertInstanceOf(IllegalStateException.class,
                    assertThrows(java.util.concurrent.ExecutionException.class,
                            () -> failed.get(5, TimeUnit.SECONDS)).getCause());
            assertEquals(0, run.count());
            assertEquals(1, recorder.contextAudit().autonomous());
            assertFalse(recorder.contextAudit().failed());
            worker.submit(() -> call(registry, "_host", "alpha").stop()).get(5, TimeUnit.SECONDS);
            assertEquals(1, recorder.contextAudit().autonomous());
            assertTrue(recorder.contextAudit().failed());
            recorder.end();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_42_async_and_after_commit_listeners_keep_delivery_rollback_and_transaction_parity(boolean enabled) {
        var run = new ModuleCallRecorder.Run("listeners");
        var state = new ListenerState();
        runner(enabled).withBean(ListenerState.class, () -> state).withUserConfiguration(ListenerHost.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    var recorder = enabled ? recorder(context.getSourceApplicationContext()) : null;
                    var executor = context.getBean(ThreadPoolTaskExecutor.class);
                    var blocked = new CountDownLatch(1);
                    var release = new CountDownLatch(1);
                    executor.execute(() -> { blocked.countDown(); await(release); });
                    await(blocked);
                    try {
                        if (enabled) { recorder.begin(run, "listeners"); }
                        var parent = call(context.getBean(ObservationRegistry.class), "alpha", "beta");
                        var manager = context.getBean(Manager.class);
                        var transaction = new TransactionTemplate(manager);
                        transaction.executeWithoutResult(status -> {
                            try (var ignored = parent.openScope()) {
                                context.publishEvent(new AsyncEvent());
                                context.publishEvent(new CommitEvent());
                                assertTrue(state.deliveries.isEmpty());
                            } finally { parent.stop(); }
                        });
                        assertEquals(List.of(new Delivery("sync-commit", true, 1)), state.deliveries);
                        assertEquals(1, manager.committed.get());
                        release.countDown();
                        await(state.delivered);
                        assertTrue(state.deliveries.contains(new Delivery("async", false, 0)));
                        assertTrue(state.deliveries.contains(new Delivery("async-commit", true, 2)));
                        executor.submit(() ->
                                assertFalse(TransactionSynchronizationManager.isActualTransactionActive()))
                                .get(5, TimeUnit.SECONDS);
                        assertEquals(2, manager.committed.get());
                        transaction.executeWithoutResult(status -> {
                            context.publishEvent(new CommitEvent());
                            status.setRollbackOnly();
                        });
                        context.publishEvent(new CommitEvent());
                        executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
                        assertEquals(3, state.deliveries.size());
                        assertEquals(1, manager.rolledBack.get());
                        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                        if (enabled) {
                            assertEquals(4, run.count());
                            assertTrue(run.jsonl().contains("\"largest-per-root\":3"));
                            assertTrue(run.jsonl().contains("\"chain\":[\"alpha\",\"beta\",\"alpha\"]"));
                            assertEquals(0, recorder.contextAudit().eligibleStarts());
                            assertTrue(run.audit.await(1000));
                            assertEquals(0, run.audit.snapshot().outstanding());
                            assertFalse(run.audit.snapshot().failed());
                        }
                    } finally {
                        release.countDown();
                        if (recorder != null) { recorder.end(); }
                    }
                });
    }

    @Test
    void ac_test_42_broker_correlation_and_positive_identification_do_not_hide_unknown_work() throws Exception {
        var recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
        var registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorder);
        var run = new ModuleCallRecorder.Run("consumer");
        try (var context = context(recorder); var worker = Executors.newSingleThreadExecutor()) {
            recorder.begin(run, "publish");
            var parent = call(registry, "alpha", "beta");
            Runnable delivery;
            try (var ignored = parent.openScope()) {
                delivery = TopolithRecordingActivities.consumer(context, () -> call(registry, "beta", "alpha").stop());
            }
            parent.stop();
            worker.submit(delivery).get(5, TimeUnit.SECONDS);
            assertEquals(2, run.count());
            assertFalse(run.jsonl().contains("\"root\":1"));
            assertTrue(run.jsonl().contains("\"chain\":[\"alpha\",\"beta\",\"alpha\"]"));
            Runnable failing = TopolithRecordingActivities.consumer(context,
                    () -> { throw new IllegalStateException("correlated consumer failed"); });
            assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> worker.submit(failing).get(5, TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.ExecutionException.class, () -> worker.submit(() -> {
                try (var ignored = TopolithRecordingActivities.brokerScope(context)) {
                    call(registry, "_host", "alpha").stop();
                    throw new IllegalStateException("consumer failed");
                }
            }).get(5, TimeUnit.SECONDS));
            assertEquals(1, recorder.contextAudit().autonomous());
            assertEquals(1, recorder.contextAudit().unattributed());
            assertFalse(recorder.contextAudit().failed());
            try (var ignored = TopolithRecordingActivities.brokerScope(context)) {
                call(registry, "_host", "alpha").stop();
            }
            call(registry, "_host", "alpha").stop();
            assertEquals(3, run.count());
            assertEquals(2, recorder.contextAudit().autonomous());
            recorder.end();
            worker.submit(delivery).get(5, TimeUnit.SECONDS);
            assertEquals(3, run.count());
            assertEquals(1, run.audit.snapshot().late());
            assertFalse(run.audit.snapshot().failed());
            worker.submit(() -> call(registry, "_host", "alpha").stop()).get(5, TimeUnit.SECONDS);
            assertEquals(2, recorder.contextAudit().autonomous());
            assertTrue(recorder.contextAudit().failed());
            assertTrue(recorder.contextAudit().reasons().stream()
                    .anyMatch(entry -> entry.reason().code().equals("missing-token")));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_42_in_memory_after_commit_and_held_delivery_keep_correlation_and_transaction_parity(boolean enabled) {
        var mapper = JsonMapper.builder().build();
        runner(enabled).withBean(InMemoryEventTransport.class, () -> new InMemoryEventTransport(mapper))
                .withBean(Manager.class, Manager::new).run(context -> {
                    var recorder = enabled ? recorder(context.getSourceApplicationContext()) : null;
                    var run = new ModuleCallRecorder.Run("in-memory");
                    var releasing = new ModuleCallRecorder.Run("releasing");
                    var transport = context.getBean(InMemoryEventTransport.class);
                    var manager = context.getBean(Manager.class);
                    var transaction = new TransactionTemplate(manager);
                    var deliveries = new CopyOnWriteArrayList<Envelope>();
                    var attempts = new AtomicInteger();
                    var envelope = new Envelope(Creation.class.getName(), "beta",
                            mapper.writeValueAsString(new Creation("one")), Map.of("trace", "unchanged"));
                    try (var subscription = transport.subscribe(Map.of(
                            new Subscription(Creation.class.getName(), Creation.class.getName(), "alpha", "test"),
                            received -> {
                                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                                transaction.executeWithoutResult(status -> {
                                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                                    call(context.getBean(ObservationRegistry.class), "beta", "alpha").stop();
                                    if (attempts.getAndIncrement() == 0) {
                                        throw new IllegalStateException("retry delivery");
                                    }
                                });
                                deliveries.add(received);
                            }))) {
                        transport.hold();
                        if (enabled) { recorder.begin(run, "publish"); }
                        var parent = call(context.getBean(ObservationRegistry.class), "alpha", "beta");
                        transaction.executeWithoutResult(status -> {
                            try (var ignored = parent.openScope()) {
                                transport.onApplicationEvent(new OutboundEvent(transport, Creation.class.getName(),
                                        envelope));
                            }
                            parent.stop();
                            assertTrue(deliveries.isEmpty());
                        });
                        transport.awaitIdle(Duration.ofSeconds(5));
                        assertTrue(deliveries.isEmpty());
                        if (enabled) { recorder.begin(releasing, "release"); }
                        transport.release(true, 2);
                        assertThrows(IllegalStateException.class, () -> transport.awaitIdle(Duration.ofSeconds(5)));
                        assertEquals(List.of(envelope), deliveries);
                        transport.release(false, 1);
                        transport.awaitIdle(Duration.ofSeconds(5));
                        assertEquals(List.of(envelope, envelope), deliveries);
                        assertEquals(3, manager.committed.get());
                        transaction.executeWithoutResult(status -> {
                            transport.onApplicationEvent(new OutboundEvent(transport, Creation.class.getName(),
                                    envelope));
                            status.setRollbackOnly();
                        });
                        transport.awaitIdle(Duration.ofSeconds(5));
                        assertEquals(2, deliveries.size());
                        assertEquals(2, manager.rolledBack.get());
                        if (enabled) {
                            assertTrue(run.audit.await(1000));
                            assertTrue(releasing.audit.await(1000));
                            assertEquals(4, run.count());
                            assertEquals(0, releasing.count());
                            assertTrue(run.jsonl().contains("\"largest-per-root\":3"));
                            assertFalse(run.jsonl().contains("\"root\":1"));
                            assertEquals(0, recorder.contextAudit().eligibleStarts());
                        }
                    } finally {
                        if (recorder != null) { recorder.end(); }
                    }
                });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_test_42_off_and_none_do_not_register_or_activate_scheduled_or_listener_infrastructure(boolean enabled) {
        var dormant = new AtomicInteger();
        runner(enabled, Mode.NONE).withInitializer(context -> {
            var definition = new RootBeanDefinition(Object.class, () -> {
                dormant.incrementAndGet();
                return new DormantHooks();
            });
            definition.setLazyInit(true);
            ((GenericApplicationContext) context).registerBeanDefinition("noneHooks", definition);
        }).run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(0, dormant.get());
            assertTrue(context.getBeansOfType(TaskScheduler.class).isEmpty());
            assertTrue(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class).isEmpty());
            assertFalse(context.getBeanFactory().containsSingleton("noneHooks"));
            context.publishEvent(new AsyncEvent());
            assertEquals(0, dormant.get());
            if (!enabled) {
                var original = mock(TaskScheduler.class);
                Runnable delivery = () -> { };
                var application = context.getSourceApplicationContext();
                assertSame(original, TopolithRecordingActivities.scheduler(application, original));
                assertSame(delivery, TopolithRecordingActivities.consumer(application, delivery));
                try (var scheduled = TopolithRecordingActivities.scheduledScope(application);
                        var broker = TopolithRecordingActivities.brokerScope(application)) {
                    assertFalse(context.getBeanFactory().containsSingleton(ModuleCallRecorder.class.getName()));
                    assertTrue(context.getBeansOfType(SchedulingConfigurer.class).isEmpty());
                }
            }
        });
    }

    private ApplicationContextRunner runner(boolean enabled) {
        return runner(enabled, Mode.INTERNAL);
    }

    private ApplicationContextRunner runner(boolean enabled, Mode mode) {
        return new ApplicationContextRunner().withInitializer(context ->
                new TopolithContextCustomizerFactory().createContextCustomizer(getClass(), List.of())
                        .customizeContext(context, null))
                .withPropertyValues("topolith.test.record-calls=" + enabled)
                .withBean(ObservationRegistry.class, ObservationRegistry::create)
                .withBean(Topology.class, () -> {
                    var topology = mock(Topology.class);
                    when(topology.mode(anyString())).thenReturn(mode);
                    return topology;
                });
    }

    private static GenericApplicationContext context(ModuleCallRecorder recorder) {
        var context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton(ModuleCallRecorder.class.getName(), recorder);
        context.refresh();
        return context;
    }

    private static ModuleCallRecorder recorder(ConfigurableApplicationContext context) {
        return context.getBean(ModuleCallRecorder.class.getName(), ModuleCallRecorder.class);
    }

    private static Observation call(ObservationRegistry registry, String caller, String callee) {
        var context = new ModuleCallContext(callee, Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, "read");
        context.setCallerModule(caller);
        return Observation.createNotStarted("topolith.module.call", () -> context, registry).start();
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    static class ScheduledState {
        final CountDownLatch delivered = new CountDownLatch(3);
        final List<String> calls = new CopyOnWriteArrayList<>();
        final List<String> threads = new CopyOnWriteArrayList<>();
        synchronized void tick(String kind, ObservationRegistry registry) {
            if (calls.contains(kind)) { return; }
            call(registry, "_host", "alpha").stop();
            calls.add(kind);
            threads.add(Thread.currentThread().getName());
            delivered.countDown();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class ScheduledHost {
        @Bean ThreadPoolTaskScheduler taskScheduler() { return scheduler("default-"); }
        @Bean ThreadPoolTaskScheduler selectedScheduler() { return scheduler("selected-"); }
        @Bean ScheduledCalls scheduledCalls(ConfigurableApplicationContext context, ModuleCallRecorder.Run run,
                ScheduledState state, ObservationRegistry registry) {
            if (context.getBeanFactory().containsSingleton(ModuleCallRecorder.class.getName())) {
                recorder(context).begin(run, "registration");
            }
            return new ScheduledCalls(state, registry);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomScheduling {
        @Bean ThreadPoolTaskScheduler customScheduler() { return scheduler("custom-"); }
        @Bean SchedulingConfigurer customConfigurer(
                @Qualifier("customScheduler") ThreadPoolTaskScheduler customScheduler) {
            return registrar -> registrar.setTaskScheduler(customScheduler);
        }
    }

    private static ThreadPoolTaskScheduler scheduler(String prefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix(prefix);
        return scheduler;
    }

    record ScheduledCalls(ScheduledState state, ObservationRegistry registry) {
        @Scheduled(initialDelay = 10, fixedDelay = 20) public void tick() { state.tick("default", registry); }
        @Scheduled(initialDelay = 10, fixedRate = 20, scheduler = "selectedScheduler")
        public void qualified() { state.tick("qualified", registry); }
        @Scheduled(initialDelay = 10) public void once() { state.tick("once", registry); }
        @Scheduled(initialDelay = 3_600_000) public void later() { fail("Long-delay task must not run"); }
    }

    static class ControlledState {
        final CountDownLatch delivered = new CountDownLatch(1);
        final AtomicInteger decorated = new AtomicInteger();
        ContextSnapshot.Scope registrationScope;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class ControlledHost {
        @Bean ThreadPoolTaskScheduler taskScheduler(ControlledState state) {
            var scheduler = scheduler("controlled-");
            scheduler.setTaskDecorator(task -> () -> { state.decorated.incrementAndGet(); task.run(); });
            return scheduler;
        }
        @Bean ControlledCalls controlledCalls(ConfigurableApplicationContext context, ControlledState state,
                ObservationRegistry registry, ModuleCallRecorder.Run run) {
            recorder(context).begin(run, "registration");
            state.registrationScope = TopolithRecordingActivities.scheduledScope(context);
            return new ControlledCalls(state, registry);
        }
    }

    record ControlledCalls(ControlledState state, ObservationRegistry registry) {
        @Scheduled(initialDelay = 10) public void tick() {
            call(registry, "_host", "alpha").stop();
            state.delivered.countDown();
        }
    }

    record AsyncEvent() { }
    record CommitEvent() { }
    public record Creation(String id) { }
    record Delivery(String kind, boolean active, int transaction) { }
    static class ListenerState {
        final CountDownLatch delivered = new CountDownLatch(3);
        final List<Delivery> deliveries = new CopyOnWriteArrayList<>();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @EnableTransactionManagement
    static class ListenerHost {
        @Bean Manager transactionManager() { return new Manager(); }
        @Bean ThreadPoolTaskExecutor taskExecutor() { return new ThreadPoolTaskExecutor(); }
        @Bean Listeners listeners(ObservationRegistry registry, ListenerState state, Manager manager) {
            return new Listeners(registry, state, manager);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MulticasterHost {
        @Bean ThreadPoolTaskExecutor taskExecutor() { return new ThreadPoolTaskExecutor(); }
        @Bean SimpleApplicationEventMulticaster applicationEventMulticaster(ThreadPoolTaskExecutor executor) {
            var multicaster = new SimpleApplicationEventMulticaster();
            multicaster.setTaskExecutor(executor);
            return multicaster;
        }
        @Bean MulticasterCalls multicasterCalls(ObservationRegistry registry, ListenerState state) {
            return new MulticasterCalls(registry, state);
        }
    }

    record MulticasterCalls(ObservationRegistry registry, ListenerState state) {
        @EventListener public void event(AsyncEvent event) {
            call(registry, "beta", "alpha").stop();
            state.deliveries.add(new Delivery("multicaster",
                    TransactionSynchronizationManager.isActualTransactionActive(), 0));
        }
    }

    static class Listeners {
        private final ObservationRegistry registry;
        private final ListenerState state;
        private final Manager manager;
        Listeners(ObservationRegistry registry, ListenerState state, Manager manager) {
            this.registry = registry;
            this.state = state;
            this.manager = manager;
        }
        @Async @EventListener public void async(AsyncEvent event) { delivered("async"); }
        @TransactionalEventListener public void committed(CommitEvent event) { delivered("sync-commit"); }
        @Async @TransactionalEventListener @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void committedAsync(CommitEvent event) { delivered("async-commit"); }
        private void delivered(String kind) {
            call(registry, "beta", "alpha").stop();
            state.deliveries.add(new Delivery(kind, TransactionSynchronizationManager.isActualTransactionActive(),
                    manager.current.get() == null ? 0 : manager.current.get().id));
            state.delivered.countDown();
        }
    }

    static class Manager extends AbstractPlatformTransactionManager {
        private final ThreadLocal<Tx> current = new ThreadLocal<>();
        private final AtomicInteger sequence = new AtomicInteger();
        final AtomicInteger committed = new AtomicInteger();
        final AtomicInteger rolledBack = new AtomicInteger();
        private static class Tx { int id; }
        @Override protected Object doGetTransaction() { return current.get() == null ? new Tx() : current.get(); }
        @Override protected boolean isExistingTransaction(Object transaction) { return ((Tx) transaction).id != 0; }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {
            var tx = (Tx) transaction;
            tx.id = sequence.incrementAndGet();
            current.set(tx);
        }
        @Override protected void doCommit(DefaultTransactionStatus status) { committed.incrementAndGet(); }
        @Override protected void doRollback(DefaultTransactionStatus status) { rolledBack.incrementAndGet(); }
        @Override protected void doCleanupAfterCompletion(Object transaction) { current.remove(); }
    }

    static class DormantHooks {
        @Scheduled(fixedDelay = 10) public void tick() { fail("none scheduled work activated"); }
        @Async @EventListener public void listener(AsyncEvent event) { fail("none listener activated"); }
    }
}
