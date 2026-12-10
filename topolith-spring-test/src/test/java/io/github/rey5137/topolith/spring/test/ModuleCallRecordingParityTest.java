package io.github.rey5137.topolith.spring.test;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import fixture.parity.account.api.Account;
import fixture.parity.support.RequestState;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.contract.ModuleUnavailableException;
import io.github.rey5137.topolith.spring.boot.ModuleClients;
import io.github.rey5137.topolith.spring.boot.TenantContext;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.context.ContextRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ClassUtils;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock("recording-global-context")
class ModuleCallRecordingParityTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @ParameterizedTest
    @CsvSource({"INTERNAL,false", "INTERNAL,true", "LOOPBACK,false", "LOOPBACK,true"})
    void ac_test_48_results_context_transactions_and_parents_match(Mode mode, boolean exclusive) throws Exception {
        compare(mode, exclusive, false);
    }

    @ParameterizedTest
    @CsvSource({"false", "true"})
    void ac_test_48_loopback_fault_has_the_same_exception_and_parent(boolean exclusive) throws Exception {
        compare(Mode.LOOPBACK, exclusive, true);
    }

    @ParameterizedTest
    @CsvSource({"INTERNAL,false", "INTERNAL,true", "LOOPBACK,false", "LOOPBACK,true"})
    void ac_test_48_with_tracing_preserves_results_transactions_and_trace_parents(Mode mode,
            boolean exclusive) throws Exception {
        compare(mode, exclusive, false, true);
    }

    @ParameterizedTest
    @CsvSource({"false", "true"})
    void ac_test_48_with_tracing_preserves_loopback_fault_and_trace_parent(boolean exclusive) throws Exception {
        compare(Mode.LOOPBACK, exclusive, true, true);
    }

    @Test
    void ac_test_48_without_optional_libraries_preserves_boundary_and_async_behavior() throws Exception {
        Path log = java.nio.file.Files.createTempFile("topolith-parity-classpath-", ".log");
        Process child = null;
        try {
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", classPath(), RecordingParityClasspathProbe.class.getName());
            builder.environment().clear();
            child = builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
            assertTrue(child.waitFor(60, TimeUnit.SECONDS), "optional-classpath probe timed out");
            String output = java.nio.file.Files.readString(log);
            var lines = output.lines().toList();
            String diagnostic = String.join("\n", lines.subList(Math.max(0, lines.size() - 20), lines.size()));
            assertEquals(0, child.exitValue(), diagnostic);
            assertTrue(output.contains("Optional classpath parity: PASS"), output);
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
                assertTrue(child.waitFor(10, TimeUnit.SECONDS), "optional-classpath probe did not stop");
            }
            java.nio.file.Files.deleteIfExists(log);
        }
    }

    @Test
    void ac_test_48_off_without_observations_keeps_public_adapters_inert() throws Exception {
        isolated(List.of("io.micrometer.observation.", "io.micrometer.tracing."),
                RecordingOffClasspathProbe.class.getName(), "check");
    }

    static void withoutOptionalLibraries() throws Exception {
        assertFalse(ClassUtils.isPresent("org.springframework.transaction.PlatformTransactionManager", loader()));
        assertFalse(ClassUtils.isPresent("reactor.core.publisher.Mono", loader()));
        assertFalse(ClassUtils.isPresent("io.micrometer.tracing.Tracer", loader()));
        assertFalse(ClassUtils.isPresent("org.springframework.kafka.core.KafkaTemplate", loader()));
        assertFalse(ClassUtils.isPresent("org.springframework.amqp.rabbit.core.RabbitTemplate", loader()));
        assertFalse(ClassUtils.isPresent("org.springframework.modulith.events.ApplicationModuleListener", loader()));
        for (Mode mode : List.of(Mode.INTERNAL, Mode.LOOPBACK)) {
            for (boolean exclusive : List.of(false, true)) { compare(mode, exclusive, false); }
        }
        compare(Mode.LOOPBACK, false, true);
        compare(Mode.LOOPBACK, true, true);
    }

    static void isolated(List<String> excluded, String type, String method) throws Exception {
        URL[] urls = Arrays.stream(classPath().split(java.io.File.pathSeparator))
                .map(Path::of)
                .filter(path -> !excluded.contains("reactor.")
                        || !path.getFileName().toString().startsWith("reactor-"))
                // These Boot auto-configurations require Spring JDBC and its transaction API.
                .filter(path -> !excluded.contains("org.springframework.transaction.")
                        || !path.getFileName().toString().matches("spring-(tx|boot-jdbc|boot-flyway)-.*"))
                .filter(path -> !excluded.contains("org.springframework.modulith.")
                        || !path.getFileName().toString().startsWith("spring-modulith-"))
                .filter(path -> !excluded.contains("org.springframework.kafka.")
                        || !path.getFileName().toString().startsWith("spring-kafka-"))
                .filter(path -> !excluded.contains("org.springframework.amqp.")
                        || !path.getFileName().toString().matches("spring-(amqp|rabbit)-.*"))
                .filter(path -> !excluded.contains("org.springframework.web.reactive.")
                        || !path.getFileName().toString().startsWith("spring-webflux-"))
                .map(path -> {
                    try { return path.toUri().toURL(); }
                    catch (java.net.MalformedURLException failure) { throw new AssertionError(failure); }
                }).toArray(URL[]::new);
        var previous = Thread.currentThread().getContextClassLoader();
        try (var isolated = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (excluded.stream().anyMatch(name::startsWith)) { throw new ClassNotFoundException(name); }
                return super.loadClass(name, resolve);
            }
        }) {
            Thread.currentThread().setContextClassLoader(isolated);
            var check = isolated.loadClass(type).getDeclaredMethod(method);
            check.setAccessible(true);
            assertDoesNotThrow(() -> check.invoke(null));
        } finally { Thread.currentThread().setContextClassLoader(previous); }
    }

    private static ClassLoader loader() { return ModuleCallRecordingParityTest.class.getClassLoader(); }

    private static String classPath() {
        return System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    }

    private static void compare(Mode mode, boolean exclusive, boolean fault) throws Exception {
        compare(mode, exclusive, fault, false);
    }

    private static void compare(Mode mode, boolean exclusive, boolean fault, boolean tracing) throws Exception {
        var global = ContextRegistry.getInstance();
        var accessors = List.copyOf(global.getThreadLocalAccessors());
        String key = ModuleCallRecordingParityTest.class.getName() + ".unrelated";
        var unrelated = new ThreadLocal<String>();
        global.registerThreadLocalAccessor(key, unrelated);
        unrelated.set("caller");
        try {
            List<String> off = run(mode, false, exclusive, fault, tracing, unrelated, key);
            List<String> on = run(mode, true, exclusive, fault, tracing, unrelated, key);
            assertEquals(off, on, mode + " exclusive=" + exclusive + " fault=" + fault);
            assertEquals("caller", unrelated.get());
            assertEquals(accessors.size() + 1, global.getThreadLocalAccessors().size());
        } finally {
            unrelated.remove();
            global.removeThreadLocalAccessor(key);
            assertEquals(accessors, global.getThreadLocalAccessors());
        }
    }

    private static List<String> run(Mode mode, boolean enabled, boolean exclusive, boolean fault, boolean tracing,
            ThreadLocal<String> unrelated, String key) throws Exception {
        var outcomes = new ArrayList<String>();
        var previous = Thread.currentThread().getContextClassLoader();
        try (var fixtures = FixtureLoader.create("parity-descriptors/"); var session = RecordingSession.open();
                var probe = new ProductionObservations(tracing)) {
            Thread.currentThread().setContextClassLoader(fixtures);
            boolean transactions = ClassUtils.isPresent("org.springframework.transaction.PlatformTransactionManager",
                    loader());
            var runner = new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(fixtures).withUserConfiguration(Host.class)
                    .withBean(ObservationRegistry.class, probe::registry)
                    .withPropertyValues("server.port=0", "spring.main.banner-mode=off",
                            "spring.liquibase.enabled=false",
                            "topolith.modules.account.mode=" + mode.name().toLowerCase(java.util.Locale.ROOT),
                            "topolith.test.record-calls=" + enabled, "topolith.context.mdc-keys=user.id",
                            "spring.http.clients.connect-timeout=2s", "spring.http.clients.read-timeout=2s");
            if (mode == Mode.LOOPBACK) {
                runner = runner.withPropertyValues("topolith.modules.account.loopback.fault.rate="
                        + (fault ? "1" : "0"));
            }
            if (transactions) { runner = runner.withUserConfiguration(Transactions.class); }
            if (enabled) { runner = runner.withInitializer(ModuleCallRecorder::install); }
            runner.run(context -> {
                assertNull(context.getStartupFailure());
                var application = context.getSourceApplicationContext();
                var recorder = enabled ? application.getBean(ModuleCallRecorder.class) : null;
                var evidence = new ModuleCallRecorder.Run("example.ParityTest");
                if (enabled) {
                    recorder.begin(evidence, "parity");
                    if (exclusive) { TopolithRecordingActivities.exclusiveContext(application); }
                } else { TopolithRecordingActivities.exclusiveContext(application); }
                try {
                    try (var ignored = probe.openTrace()) {
                        exercise(application, probe, mode, fault, recorder, exclusive, outcomes, unrelated, key);
                    }
                    probe.assertTraceCleared();
                    if (enabled) {
                        long expected = 0;
                        if (mode == Mode.INTERNAL) {
                            expected = 8 + (transactions ? 2 : 0)
                                    + (ClassUtils.isPresent("reactor.core.publisher.Mono", loader()) ? 2 : 0)
                                    + (exclusive ? 2 : 0);
                            int inTransaction = transactions ? 1 : 0;
                            assertTrue(evidence.jsonl().lines().allMatch(line ->
                                    line.contains("\"in-transaction\":" + inTransaction)));
                        }
                        assertEquals(expected, evidence.count(), evidence.jsonl());
                        assertEquals(exclusive ? "exclusive-context" : "causal", evidence.policy());
                        assertFalse(evidence.audit.snapshot().failed());
                    } else { assertFalse(RecordingSupport.enabled(application)); }
                } finally {
                    if (enabled) { recorder.end(); }
                    RequestState.clear();
                }
            });
        } finally { Thread.currentThread().setContextClassLoader(previous); }
        return outcomes;
    }

    private static void exercise(ConfigurableApplicationContext context, ProductionObservations probe, Mode mode,
            boolean fault, ModuleCallRecorder recorder, boolean exclusive, List<String> outcomes,
            ThreadLocal<String> unrelated, String key) throws Exception {
        Account account = context.getBean(AccountHolder.class).account();
        RequestState.set("alice", "visible", "caller-only", "tenant-a");
        var registry = context.getBean(ObservationRegistry.class);
        Observation root = Observation.start("host.operation", registry);
        try (var ignored = root.openScope()) {
            outcomes.add(invoke(probe, account, mode, fault, root, false));
            assertSame(root, registry.getCurrentObservation());
            assertEquals("alice|visible|caller-only|tenant-a|false", RequestState.current());
            if (!fault && ClassUtils.isPresent("org.springframework.transaction.PlatformTransactionManager",
                    loader())) {
                Transactions.call(context, () -> {
                    assertTrue(RequestState.transactionActive());
                    outcomes.add(invoke(probe, account, mode, false, root, false));
                    assertTrue(RequestState.transactionActive());
                });
                assertFalse(RequestState.transactionActive());
            }
            if (fault) { return; }
            var executor = context.getBean(ThreadPoolTaskExecutor.class);
            var supplier = (Supplier<String>) () -> worker(probe, account, mode, unrelated);
            var task = exclusive ? supplier : TopolithRecordingExecutors.supplier(context, supplier);
            outcomes.add(CompletableFuture.supplyAsync(task, executor).get(10, TimeUnit.SECONDS));
            outcomes.add(CompletableFuture.supplyAsync(task).get(10, TimeUnit.SECONDS));

            var scheduled = new CompletableFuture<String>();
            var scheduler = TopolithRecordingActivities.scheduler(context,
                    context.getBean(ThreadPoolTaskScheduler.class));
            scheduler.schedule(() -> complete(scheduled, supplier), Instant.now());
            outcomes.add(scheduled.get(10, TimeUnit.SECONDS));

            var event = new CompletableFuture<String>();
            var events = new SimpleApplicationEventMulticaster();
            events.setTaskExecutor(executor);
            events.addApplicationListener((ApplicationListener<PayloadApplicationEvent<Runnable>>)
                    message -> message.getPayload().run());
            Runnable listener = TopolithRecordingActivities.consumer(context, () -> complete(event, supplier));
            events.multicastEvent(new PayloadApplicationEvent<>(context, listener));
            outcomes.add(event.get(10, TimeUnit.SECONDS));

            if (ClassUtils.isPresent("reactor.core.publisher.Mono", loader())) {
                outcomes.add(Reactive.call(probe, account, mode, recorder, unrelated, key));
            }
            assertSame(root, registry.getCurrentObservation());
            assertEquals("alice|visible|caller-only|tenant-a|false", RequestState.current());
        } finally { root.stop(); }
    }

    private static void complete(CompletableFuture<String> future, Supplier<String> action) {
        try { future.complete(action.get()); }
        catch (Throwable failure) { future.completeExceptionally(failure); }
    }

    private static String worker(ProductionObservations probe, Account account, Mode mode,
            ThreadLocal<String> unrelated) {
        assertNull(unrelated.get(), "an unrelated global accessor must not propagate");
        assertEquals("null|null|null|null|false", RequestState.current());
        RequestState.set("worker", "worker-mdc", "worker-private", "worker-tenant");
        try { return invoke(probe, account, mode, false, null, true); }
        finally { RequestState.clear(); }
    }

    private static String invoke(ProductionObservations probe, Account account, Mode mode, boolean fault,
            Observation parent, boolean worker) {
        probe.stopped.clear();
        String outcome;
        if (fault) {
            var failure = assertThrows(ModuleUnavailableException.class, account::state);
            probe.assertCall("state", mode, parent, failure);
            outcome = failure.getClass().getName() + ":" + failure.getMessage();
        } else {
            String auth = worker ? "worker" : "alice";
            String mdc = worker ? "worker-mdc" : "visible";
            String privateValue = mode == Mode.LOOPBACK ? "null" : worker ? "worker-private" : "caller-only";
            String tenant = worker ? "worker-tenant" : "tenant-a";
            String expected = auth + "|" + mdc + "|" + privateValue + "|" + tenant + "|false";
            assertEquals(expected, account.twice());
            probe.assertCall("twice", mode, parent, null);
            outcome = expected + ":" + probe.shape();
            probe.stopped.clear();
            var failure = assertThrows(IllegalArgumentException.class, account::failure);
            assertEquals("rejected", failure.getMessage());
            probe.assertCall("failure", mode, parent, failure);
            outcome += ":" + failure.getClass().getName() + ":" + failure.getMessage();
        }
        return outcome + ":" + probe.shape();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Host {
        @Bean AccountHolder accountHolder(Account account) { return new AccountHolder(account); }
        @Bean org.springframework.boot.restclient.RestClientCustomizer observations(ObservationRegistry registry) {
            return builder -> builder.observationRegistry(registry);
        }
        @Bean ThreadPoolTaskExecutor executor() {
            var executor = new ThreadPoolTaskExecutor();
            executor.setThreadNamePrefix("parity-event-");
            return executor;
        }
        @Bean ThreadPoolTaskScheduler scheduler() { return new ThreadPoolTaskScheduler(); }
        @Bean TenantContext tenant() {
            return new TenantContext() {
                @Override public String current() { return RequestState.TENANT.get(); }
                @Override public Scope open(Request request) {
                    String previous = current();
                    RequestState.TENANT.set(request.tenant());
                    return () -> {
                        if (previous == null) { RequestState.TENANT.remove(); }
                        else { RequestState.TENANT.set(previous); }
                    };
                }
            };
        }
        @Bean Filter authentication() {
            return (request, response, chain) -> {
                var http = (jakarta.servlet.http.HttpServletRequest) request;
                String previous = RequestState.AUTH.get();
                String authorization = http.getHeader("Authorization");
                if (authorization != null) { RequestState.AUTH.set(authorization.substring("Bearer ".length())); }
                try { chain.doFilter(request, response); }
                finally {
                    if (previous == null) { RequestState.AUTH.remove(); }
                    else { RequestState.AUTH.set(previous); }
                }
            };
        }
        @Bean
        @ConditionalOnProperty(name = "topolith.modules.account.mode", havingValue = "loopback")
        RestClientHttpServiceGroupConfigurer auth() {
            return ModuleClients.authenticate("account", (request, body, execution) -> {
                request.getHeaders().setBearerAuth(RequestState.AUTH.get());
                return execution.execute(request, body);
            });
        }
    }

    record AccountHolder(Account account) { }

    @Configuration(proxyBeanMethods = false)
    static class Transactions {
        @Bean org.springframework.transaction.PlatformTransactionManager transactions() {
            return new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
                @Override protected Object doGetTransaction() { return new Object(); }
                @Override protected boolean isExistingTransaction(Object transaction) {
                    return RequestState.transactionActive();
                }
                @Override protected void doBegin(Object transaction,
                        org.springframework.transaction.TransactionDefinition definition) { }
                @Override protected void doCommit(
                        org.springframework.transaction.support.DefaultTransactionStatus status) { }
                @Override protected void doRollback(
                        org.springframework.transaction.support.DefaultTransactionStatus status) { }
                @Override protected Object doSuspend(Object transaction) { return transaction; }
                @Override protected void doResume(Object transaction, Object suspended) { }
            };
        }
        static void call(ConfigurableApplicationContext context, Runnable action) {
            new org.springframework.transaction.support.TransactionTemplate(
                    context.getBean(org.springframework.transaction.PlatformTransactionManager.class))
                    .executeWithoutResult(ignored -> action.run());
        }
    }

    private static final class Reactive {
        static String call(ProductionObservations probe, Account account, Mode mode, ModuleCallRecorder recorder,
                ThreadLocal<String> unrelated, String key) throws Exception {
            var scheduler = reactor.core.scheduler.Schedulers.newSingle("parity-reactive");
            RecordingReactiveFilter filter = recorder == null ? null
                    : new RecordingReactiveFilter(recorder, id -> false);
            String before = propagation(unrelated, key);
            try {
                var request = org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/parity");
                if (recorder != null && recorder.httpToken() != null) {
                    request.header("X-Topolith-Test-Recording", recorder.httpToken());
                }
                var exchange = org.springframework.mock.web.server.MockServerWebExchange.from(request);
                var result = new java.util.concurrent.atomic.AtomicReference<String>();
                org.springframework.web.server.WebFilterChain chain = ignored ->
                        reactor.core.publisher.Mono.defer(() -> {
                    assertNull(ignored.getRequest().getHeaders().getFirst("X-Topolith-Test-Recording"));
                    return reactor.core.publisher.Mono.just("deferred").publishOn(scheduler)
                            .doOnNext(value -> result.set(worker(probe, account, mode, unrelated))).then();
                }).subscribeOn(scheduler);
                (filter == null ? chain.filter(exchange) : filter.filter(exchange, chain))
                        .contextWrite(reactor.util.context.Context.of(key, "reactor"))
                        .block(TIMEOUT);
                var failure = new IllegalStateException("reactive-failure");
                org.springframework.web.server.WebFilterChain error = ignored -> reactor.core.publisher.Mono
                        .<Void>error(failure).publishOn(scheduler).subscribeOn(scheduler);
                assertSame(failure, assertThrows(IllegalStateException.class, () ->
                        (filter == null ? error.filter(exchange) : filter.filter(exchange, error)).block(TIMEOUT)));
                var started = new java.util.concurrent.CountDownLatch(1);
                var cancelled = new java.util.concurrent.CountDownLatch(1);
                org.springframework.web.server.WebFilterChain pending = ignored -> reactor.core.publisher.Mono
                        .<Void>never().doOnSubscribe(value -> started.countDown())
                        .doOnCancel(cancelled::countDown).subscribeOn(scheduler);
                var subscription = (filter == null ? pending.filter(exchange) : filter.filter(exchange, pending))
                        .subscribe();
                try { assertTrue(started.await(10, TimeUnit.SECONDS)); }
                finally { subscription.dispose(); }
                assertTrue(cancelled.await(10, TimeUnit.SECONDS));
                reactor.core.publisher.Mono.fromRunnable(() -> {
                    assertNull(unrelated.get());
                    assertEquals("null|null|null|null|false", RequestState.current());
                    assertNull(probe.registry().getCurrentObservation());
                    if (recorder != null) { assertNull(recorder.httpToken()); }
                }).subscribeOn(scheduler).block(TIMEOUT);
                assertEquals(before, propagation(unrelated, key));
                return result.get() + ":reactive-failure:cancelled";
            } finally {
                if (filter != null) { filter.close(); }
                scheduler.dispose();
                assertEquals(before, propagation(unrelated, key));
            }
        }
        private static String propagation(ThreadLocal<String> unrelated, String key) {
            return reactor.core.publisher.Mono.defer(() -> reactor.core.publisher.Mono.just(unrelated.get()))
                    .contextWrite(reactor.util.context.Context.of(key, "reactor")).block(TIMEOUT);
        }
    }

    private static final class ProductionObservations
            implements ObservationHandler<Observation.Context>, AutoCloseable {
        private final List<Observation.Context> stopped = new CopyOnWriteArrayList<>();
        private final ObservationRegistry registry = ObservationRegistry.create();
        private final RecordingParityTracing tracing;

        private ProductionObservations(boolean enabled) {
            registry.observationConfig().observationHandler(this);
            tracing = enabled ? new RecordingParityTracing(registry) : null;
        }
        AutoCloseable openTrace() { return tracing == null ? () -> { } : tracing.openTrace(); }
        void assertTraceCleared() { if (tracing != null) { tracing.assertCleared(); } }
        @Override public void close() { if (tracing != null) { tracing.close(); } }
        ObservationRegistry registry() { return registry; }
        @Override public boolean supportsContext(Observation.Context context) { return true; }
        @Override public void onStop(Observation.Context context) {
            if (context instanceof ModuleCallContext || "http.client.requests".equals(context.getName())) {
                stopped.add(context);
            }
        }
        void assertCall(String method, Mode mode, Observation parent, Throwable failure) {
            var calls = stopped.stream().filter(ModuleCallContext.class::isInstance)
                    .map(ModuleCallContext.class::cast).toList();
            assertEquals(1, calls.size(), stopped.toString());
            var call = calls.get(0);
            assertEquals(method, call.method());
            assertEquals("account", call.moduleId());
            assertEquals(mode, call.mode());
            assertEquals("_host", call.callerModule());
            assertSame(failure, call.getError());
            assertSame(parent == null ? null : parent.getContext(),
                    call.getParentObservation() == null ? null : call.getParentObservation().getContextView());
            var http = stopped.stream().filter(item -> "http.client.requests".equals(item.getName())).toList();
            if (mode == Mode.INTERNAL) { assertTrue(http.isEmpty()); }
            else {
                assertEquals(method.equals("twice") ? 2 : 1, http.size());
                for (var child : http) {
                    assertNotNull(child.getParentObservation());
                    assertSame(call, child.getParentObservation().getContextView());
                }
            }
            if (tracing != null) { tracing.assertCall(call, parent, http); }
        }
        String shape() {
            return stopped.stream().map(item -> item.getName() + "<"
                    + (item.getParentObservation() == null ? "none"
                            : item.getParentObservation().getContextView().getName()))
                    .sorted().toList().toString() + (tracing == null ? "" : tracing.shape(stopped));
        }
    }
}
