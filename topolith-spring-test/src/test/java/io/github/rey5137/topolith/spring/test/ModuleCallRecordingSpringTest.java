package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import fixture.recording.alpha.api.Alpha;
import fixture.recording.beta.api.Beta;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.engine.JupiterTestEngine;
import org.junit.platform.engine.CancellationToken;
import org.junit.platform.engine.ConfigurationParameters;
import org.junit.platform.engine.DiscoveryFilter;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.EngineExecutionListener;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.OutputDirectoryCreator;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.store.Namespace;
import org.junit.platform.engine.support.store.NamespacedHierarchicalStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleCallRecordingSpringTest {
    private static URLClassLoader fixtures;
    private static ClassLoader previous;
    private static final List<Class<?>> SCENARIOS = List.of(Absent.class, Disabled.class, NoRegistry.class,
            NoObservations.class, Lifecycle.class, OtherClass.class, Failing.class, Transactions.class,
            None.class, Parallel.class, OutputFailure.class, Loopback.class, External.class,
            DeferredEnabled.class, DeferredDisabled.class, DirtyMethods.class, ZeroCalls.class);

    private static final Map<Class<?>, Path> OUTPUTS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<Path> RUNS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @BeforeAll
    static void fixtures() {
        previous = Thread.currentThread().getContextClassLoader();
        fixtures = FixtureLoader.create("recording-descriptors/");
        Thread.currentThread().setContextClassLoader(fixtures);
    }

    @AfterAll
    static void cleanup() throws Exception {
        for (Class<?> scenario : SCENARIOS) {
            new TestContextManager(scenario).getTestContext().markApplicationContextDirty(HierarchyMode.CURRENT_LEVEL);
            Path file = output(scenario);
            if (Files.isDirectory(file)) {
                Files.deleteIfExists(file.resolve("sentinel"));
            }
            Files.deleteIfExists(file);
            Files.deleteIfExists(temporary(scenario));
        }
        for (Path directory : RUNS) {
            if (Files.exists(directory)) {
                try (var paths = Files.walk(directory)) {
                    for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
        Thread.currentThread().setContextClassLoader(previous);
        fixtures.close();
    }

    @Test
    void ac_test_47_absent_and_false_register_no_handler_or_state_and_preserve_files() throws Exception {
        for (Class<?> scenario : List.of(Absent.class, Disabled.class)) {
            Files.deleteIfExists(output(scenario));
            assertSuccess(scenario);
            assertFalse(Files.exists(output(scenario)));
            assertFalse(Files.exists(temporary(scenario)));
            Files.createDirectories(output(scenario).getParent());
            Files.writeString(output(scenario), "previous evidence");
            Files.writeString(temporary(scenario), "previous temporary");
            assertSuccess(scenario);
            assertEquals("previous evidence", Files.readString(output(scenario)));
            assertEquals("previous temporary", Files.readString(temporary(scenario)));
        }
    }

    @Test
    void ac_test_47_no_registry_and_disabled_observations_fail_setup() {
        for (Class<?> scenario : List.of(NoRegistry.class, NoObservations.class)) {
            List<Throwable> failures = execute(scenario);
            assertFalse(failures.isEmpty());
            assertTrue(failures.stream().anyMatch(failure -> {
                Throwable root = failure;
                while (root.getCause() != null) { root = root.getCause(); }
                return root instanceof io.github.rey5137.topolith.core.TopolithException coded
                        && coded.code() == io.github.rey5137.topolith.core.TopolithCode.TL0084;
            }));
            assertFalse(Files.exists(output(scenario)));
        }
    }

    @Test
    void ac_test_49_zero_call_class_publishes_complete_audit_without_fabricated_rows() throws Exception {
        assertSuccess(ZeroCalls.class);
        assertTrue(rows(ZeroCalls.class).isEmpty());
        var lines = Files.readAllLines(output(ZeroCalls.class));
        assertEquals(2, lines.size());
        JsonNode audit = JsonMapper.builder().build().readTree(lines.getLast());
        assertEquals("complete", audit.path("status").asString());
        assertEquals(0, audit.path("eligible-starts").asInt());
        JsonNode manifest = JsonMapper.builder().build().readTree(
                Files.readString(output(ZeroCalls.class).getParent().resolve("manifest.json")));
        assertEquals("complete", manifest.path("status").asString());
        assertTrue(manifest.path("contexts").get(0).path("audit").path("fixture").asInt() >= 2);
    }

    @Test
    void ac_test_35_real_boundary_suspends_transaction_before_provider_callback() throws Exception {
        assertSuccess(Transactions.class);
        List<JsonNode> rows = rows(Transactions.class);
        JsonNode outer = rows.stream().filter(row -> row.path("callee").asString().equals("beta"))
                .findFirst().orElseThrow();
        JsonNode callback = rows.stream().filter(row -> row.path("caller").asString().equals("beta"))
                .findFirst().orElseThrow();
        assertEquals(2, outer.path("count").asInt());
        assertEquals(1, outer.path("in-transaction").asInt());
        assertEquals(2, callback.path("count").asInt());
        assertEquals(0, callback.path("in-transaction").asInt());
    }

    @Test
    void inv_2_ac_test_36_none_provider_and_caller_leave_no_entry() throws Exception {
        assertSuccess(None.class);
        assertFalse(rows(None.class).isEmpty());
        assertTrue(rows(None.class).stream().allMatch(row -> !row.path("caller").asString().equals("beta")
                && !row.path("callee").asString().equals("beta")));
    }

    @Test
    void ac_test_37_loopback_callback_is_skipped_and_independent_internal_calls_record() throws Exception {
        assertSuccess(Loopback.class);
        assertEligibleAlphaOnly(Loopback.class);
    }

    @Test
    void ac_test_37_external_call_is_skipped_and_internal_parent_still_records() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] response = "false".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, response.length);
            try (var body = exchange.getResponseBody()) { body.write(response); }
        });
        server.start();
        try {
            External.url = "http://127.0.0.1:" + server.getAddress().getPort();
            assertSuccess(External.class);
            assertEligibleAlphaOnly(External.class);
        } finally { server.stop(0); }
    }

    @Test
    void ac_test_38_cached_contexts_classes_and_reruns_have_fresh_evidence() throws Exception {
        Files.createDirectories(output(Lifecycle.class).getParent());
        Files.writeString(output(Lifecycle.class), "old");
        Files.writeString(temporary(Lifecycle.class), "interrupted");
        assertSuccess(Lifecycle.class);
        assertEquals(3, rows(Lifecycle.class).getFirst().path("count").asInt());
        String firstRun = rows(Lifecycle.class).toString();
        assertSuccess(OtherClass.class);
        assertSame(Lifecycle.context, OtherClass.context);
        assertEquals(4, rows(OtherClass.class).getFirst().path("count").asInt());
        assertSuccess(Lifecycle.class);
        assertEquals(firstRun, rows(Lifecycle.class).toString());
        assertFalse(Files.exists(temporary(Lifecycle.class)));
        assertTrue(rows(Lifecycle.class).getFirst().path("test").asString().startsWith(Lifecycle.class.getName()));
        assertTrue(rows(OtherClass.class).getFirst().path("test").asString().startsWith(OtherClass.class.getName()));
    }

    @Test
    void ac_test_31_before_all_dynamic_properties_start_with_recording_disabled() {
        DeferredDisabled.value = null;
        assertSuccess(DeferredDisabled.class);
        assertFalse(Files.exists(output(DeferredDisabled.class)));
        assertFalse(Files.exists(temporary(DeferredDisabled.class)));
    }

    @Test
    void ac_test_38_before_all_dynamic_properties_start_with_recording_enabled() throws Exception {
        DeferredEnabled.value = null;
        assertSuccess(DeferredEnabled.class);
        assertEquals(1, rows(DeferredEnabled.class).getFirst().path("count").asInt());
    }

    @Test
    void ac_test_38_dirtied_contexts_share_class_evidence() throws Exception {
        DirtyMethods.contexts.clear();
        assertSuccess(DirtyMethods.class);
        assertEquals(2, DirtyMethods.contexts.size());
        assertFalse(DirtyMethods.contexts.get(0) == DirtyMethods.contexts.get(1));
        var evidence = rows(DirtyMethods.class);
        assertEquals(2, evidence.size());
        assertEquals(Set.of(DirtyMethods.class.getName() + "#ac_test_38_first",
                        DirtyMethods.class.getName() + "#ac_test_38_second"),
                Set.of(evidence.get(0).path("test").asString(), evidence.get(1).path("test").asString()));
        evidence.forEach(row -> assertEquals(3, row.path("count").asInt()));
    }

    @Test
    void ac_test_38_failed_test_publishes_setup_body_and_teardown() throws Exception {
        List<Throwable> failures = execute(Failing.class);
        assertEquals(1, failures.size(), failures.toString());
        assertEquals("intentional failure", failures.getFirst().getMessage());
        assertEquals(3, rows(Failing.class).getFirst().path("count").asInt());
    }

    @Test
    void ac_test_38_concurrent_methods_are_attributed_to_their_own_test() throws Exception {
        assertSuccess(Parallel.class);
        assertEquals(2, rows(Parallel.class).size());
        for (JsonNode row : rows(Parallel.class)) {
            assertEquals(row.path("test").asString().endsWith("#ac_test_38_three") ? 5 : 9,
                    row.path("count").asInt());
        }
    }

    @Test
    void ac_test_38_listener_releases_invocation_and_class_state() throws Exception {
        try (var session = RecordingSession.open()) {
        selectOutput(session, Lifecycle.class);
        var manager = new TestContextManager(Lifecycle.class);
        var instance = new Lifecycle();
        manager.beforeTestClass();
        manager.prepareTestInstance(instance);
        var method = Lifecycle.class.getDeclaredMethod("ac_test_38_body");
        manager.beforeTestMethod(instance, method);
        instance.alpha.ping();
        manager.afterTestMethod(instance, method, null);
        var recorder = manager.getTestContext().getApplicationContext().getBean(ModuleCallRecorder.class);
        var threadState = (ThreadLocal<?>) ReflectionTestUtils.getField(recorder, "current");
        assertNotNull(threadState);
        assertEquals("State[token=null, ancestor=null, activity=CLASS_FIXTURE, conflict=false]",
                threadState.get().toString());
        var listener = manager.getTestExecutionListeners().stream()
                .filter(TopolithCallRecordingTestExecutionListener.class::isInstance).findFirst().orElseThrow();
        var classes = (Map<?, ?>) ReflectionTestUtils.getField(listener, "classes");
        assertNotNull(classes);
        assertEquals(1, classes.size());
        manager.afterTestClass();
        assertTrue(classes.isEmpty());
        assertEquals(null, threadState.get());
        }
    }

    @Test
    void ac_test_39_listener_failure_names_file_cleans_temp_and_releases_state() throws Exception {
        List<Throwable> failures = execute(OutputFailure.class);
        assertFalse(failures.isEmpty());
        assertTrue(failures.stream().allMatch(failure -> failure instanceof IllegalStateException
                && failure.getCause() instanceof io.github.rey5137.topolith.core.TopolithException coded
                && coded.code() == io.github.rey5137.topolith.core.TopolithCode.TL0084), failures.toString());
        assertTrue(failures.stream().anyMatch(failure ->
                failure.getMessage().contains(output(OutputFailure.class).toString())));
        assertFalse(Files.exists(temporary(OutputFailure.class)));
        assertEquals("existing", Files.readString(output(OutputFailure.class).resolve("sentinel")));
        var recorder = new TestContextManager(OutputFailure.class).getTestContext().getApplicationContext()
                .getBean(ModuleCallRecorder.class);
        assertEquals(null, ((ThreadLocal<?>) ReflectionTestUtils.getField(recorder, "current")).get());
        Files.delete(output(OutputFailure.class).resolve("sentinel"));
        Files.delete(output(OutputFailure.class));
    }

    private static void assertEligibleAlphaOnly(Class<?> scenario) throws Exception {
        List<JsonNode> rows = rows(scenario);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(row -> row.path("caller").asString().equals("_host")
                && row.path("callee").asString().equals("alpha") && row.path("nested").isEmpty()));
        assertTrue(rows.stream().allMatch(row -> row.path("largest-per-root").asInt() == 1));
    }

    private static Path output(Class<?> scenario) {
        return OUTPUTS.getOrDefault(scenario, Path.of("target/topolith/calls", scenario.getName() + ".jsonl"));
    }

    private static Path temporary(Class<?> scenario) {
        return output(scenario).resolveSibling(output(scenario).getFileName() + ".tmp");
    }

    private static List<JsonNode> rows(Class<?> scenario) throws Exception {
        List<JsonNode> result = new ArrayList<>();
        Files.readAllLines(output(scenario)).forEach(line -> {
            JsonNode row = JsonMapper.builder().build().readTree(line);
            if (row.path("type").asString().equals("call")) { result.add(row); }
        });
        return result;
    }

    private static void selectOutput(RecordingSession session, Class<?> scenario) {
        if (session.generatedId == null) { session.generatedId = java.util.UUID.randomUUID().toString(); }
        Path directory = Path.of("target/topolith/calls/runs", session.generatedId);
        OUTPUTS.put(scenario, directory.resolve(scenario.getName() + ".jsonl"));
        RUNS.add(directory);
    }

    private static void assertSuccess(Class<?> scenario) {
        assertEquals(List.of(), execute(scenario));
    }

    /** Execute real Jupiter fixtures without turning expected failures into failures of this outer suite. */
    private static List<Throwable> execute(Class<?> scenario) {
        RecordingSession session = RecordingSession.open();
        if (scenario != Absent.class && scenario != Disabled.class && scenario != DeferredDisabled.class) {
            selectOutput(session, scenario);
        }
        Map<String, String> values = Map.of("junit.jupiter.execution.parallel.enabled",
                Boolean.toString(scenario == Parallel.class),
                "junit.jupiter.execution.timeout.test.method.default", "30s");
        ConfigurationParameters parameters = new ConfigurationParameters() {
            @Override public Optional<String> get(String key) { return Optional.ofNullable(values.get(key)); }
            @Override public Optional<Boolean> getBoolean(String key) { return get(key).map(Boolean::valueOf); }
            @Override public Set<String> keySet() { return values.keySet(); }
        };
        var directories = new OutputDirectoryCreator() {
            @Override public Path getRootDirectory() { return Path.of("target/junit-fixtures"); }
            @Override public Path createOutputDirectory(TestDescriptor descriptor) throws IOException {
                return Files.createDirectories(getRootDirectory());
            }
        };
        EngineDiscoveryRequest request = new EngineDiscoveryRequest() {
            @Override public <T extends DiscoverySelector> List<T> getSelectorsByType(Class<T> type) {
                var selector = DiscoverySelectors.selectClass(scenario);
                return type.isInstance(selector) ? List.of(type.cast(selector)) : List.of();
            }
            @Override public <T extends DiscoveryFilter<?>> List<T> getFiltersByType(Class<T> type) {
                return List.of();
            }
            @Override public ConfigurationParameters getConfigurationParameters() { return parameters; }
            @Override public OutputDirectoryCreator getOutputDirectoryCreator() {
                return directories;
            }
        };
        var engine = new JupiterTestEngine();
        var root = engine.discover(request, UniqueId.forEngine(engine.getId()));
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        var completed = new AtomicInteger();
        var listener = new EngineExecutionListener() {
            @Override public void executionFinished(TestDescriptor descriptor, TestExecutionResult result) {
                if (descriptor.isTest()) { completed.incrementAndGet(); }
                result.getThrowable().ifPresent(failures::add);
            }
        };
        try (var store = new NamespacedHierarchicalStore<Namespace>(null)) {
            engine.execute(ExecutionRequest.create(root, listener, parameters, directories, store.newChild(),
                    CancellationToken.disabled()));
        }
        try { session.close(); }
        catch (RuntimeException failure) { failures.add(failure); }
        assertTrue(completed.get() > 0 || !failures.isEmpty(), "No fixture tests executed");
        return failures;
    }

    static class FixtureContext implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            context.setClassLoader(fixtures);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Host {
        @Bean ApplicationRunner startup(Alpha alpha) { return ignored -> alpha.ping(); }
        @Bean PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override protected Object doGetTransaction() { return new Object(); }
                @Override protected boolean isExistingTransaction(Object transaction) {
                    return TransactionSynchronizationManager.isActualTransactionActive();
                }
                @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
                @Override protected void doCommit(DefaultTransactionStatus status) { }
                @Override protected void doRollback(DefaultTransactionStatus status) { }
                @Override protected Object doSuspend(Object transaction) { return transaction; }
                @Override protected void doResume(Object transaction, Object suspended) { }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class RegistryConfiguration {
        @Bean ObservationRegistry registry(ObjectProvider<ModuleCallRecorder> recorder, Environment environment) {
            var registry = ObservationRegistry.create();
            // Also exercise duplicate discovery by a host's registry configuration, as Boot does.
            recorder.ifAvailable(handler -> registry.observationConfig().observationHandler(handler));
            if (!environment.getProperty("fixture.observations", Boolean.class, true)) {
                registry.observationConfig().observationPredicate((name, context) -> false);
            }
            return registry;
        }
    }

    @ContextConfiguration(initializers = FixtureContext.class)
    @SpringBootTest(classes = Host.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
    @TestPropertySource(properties = {"topolith.modules.alpha.mode=internal", "topolith.modules.beta.mode=internal",
            "topolith.modules.alpha.remote.url=", "topolith.modules.beta.remote.url=",
            "spring.liquibase.enabled=false", "spring.main.banner-mode=off"})
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    static abstract class Base {
        @Autowired Alpha alpha;
        @Autowired ApplicationContext application;

        @BeforeAll void beforeAll() { alpha.ping(); }
        @AfterAll void afterAll() { alpha.ping(); }
        @BeforeEach void beforeEach() { alpha.ping(); }
        @AfterEach void afterEach() { alpha.ping(); }
    }

    @Import(RegistryConfiguration.class)
    static abstract class WithRegistry extends Base { }

    @TestPropertySource(properties = "topolith.test.record-calls=true")
    static abstract class Enabled extends WithRegistry { }

    static class Absent extends WithRegistry {
        @Test void ac_test_31_call() {
            assertFalse(application.containsBean(ModuleCallRecorder.class.getName()));
            assertFalse(alpha.ping().isEmpty());
        }
    }

    @TestPropertySource(properties = "topolith.test.record-calls=false")
    static class Disabled extends Absent { }

    @TestPropertySource(properties = "topolith.test.record-calls=true")
    static class NoRegistry extends Base {
        @Test void ac_test_32_call() {
            assertTrue(application.getBeansOfType(ObservationRegistry.class).isEmpty());
            alpha.ping();
        }
    }

    @TestPropertySource(properties = "management.observations.enable.topolith.module.call=false")
    static class NoObservations extends Enabled {
        @Test void ac_test_32_call() { alpha.ping(); }
    }

    static class Lifecycle extends Enabled {
        static ApplicationContext context;
        @BeforeEach void invalidated() throws Exception {
            assertTrue(Files.readString(output(getClass())).contains("\"status\":\"open\""));
            assertFalse(Files.exists(temporary(getClass())));
        }
        @Test void ac_test_38_body() { context = application; alpha.ping(); }
    }

    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
    static class DirtyMethods extends Enabled {
        static final List<ApplicationContext> contexts = new CopyOnWriteArrayList<>();
        @Test void ac_test_38_first() { contexts.add(application); alpha.ping(); }
        @Test void ac_test_38_second() { contexts.add(application); alpha.ping(); }
    }

    @ContextConfiguration(initializers = FixtureContext.class)
    @SpringBootTest(classes = Host.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
    @Import(RegistryConfiguration.class)
    @TestPropertySource(properties = {"topolith.modules.alpha.mode=internal", "topolith.modules.beta.mode=internal",
            "topolith.modules.alpha.remote.url=", "topolith.modules.beta.remote.url=",
            "spring.liquibase.enabled=false", "spring.main.banner-mode=off"})
    static abstract class Deferred {
        @Autowired Alpha alpha;
        @Autowired ApplicationContext application;
        @Test void ac_test_38_call() {
            assertEquals("ready", application.getEnvironment().getProperty("fixture.before-all"));
            alpha.ping();
        }
    }

    @TestPropertySource(properties = "topolith.test.record-calls=true")
    static class DeferredEnabled extends Deferred {
        static String value;
        @BeforeAll static void initialize() { value = "ready"; }
        @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
            assertNotNull(value, "context must load after @BeforeAll");
            registry.add("fixture.before-all", () -> value);
        }
    }

    @TestPropertySource(properties = "topolith.test.record-calls=false")
    static class DeferredDisabled extends Deferred {
        static String value;
        @BeforeAll static void initialize() { value = "ready"; }
        @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
            assertNotNull(value, "context must load after @BeforeAll");
            registry.add("fixture.before-all", () -> value);
        }
    }

    static class ZeroCalls extends Enabled {
        @Override void beforeEach() { }
        @Override void afterEach() { }
        @Test void ac_test_49_no_calls() { assertNotNull(application); }
    }

    static class OtherClass extends Enabled {
        static ApplicationContext context;
        @Test void ac_test_38_body() { context = application; alpha.ping(); alpha.ping(); }
    }

    static class Failing extends Enabled {
        @Test void ac_test_38_failed() { alpha.ping(); throw new AssertionError("intentional failure"); }
    }

    static class Transactions extends Enabled {
        @Autowired Beta beta;
        @Autowired PlatformTransactionManager transactions;
        @Test void ac_test_35_callback() {
            new TransactionTemplate(transactions).executeWithoutResult(ignored -> assertEquals("false", beta.bounce()));
            assertEquals("false", beta.bounce());
        }
    }

    @TestPropertySource(properties = "topolith.modules.beta.mode=none")
    static class None extends Enabled {
        @Test void inv_2_ac_test_36_call() {
            assertTrue(application.getBeansOfType(Beta.class).isEmpty());
            alpha.ping();
        }
    }

    @Execution(ExecutionMode.CONCURRENT)
    static class Parallel extends Enabled {
        private static final CyclicBarrier BARRIER = new CyclicBarrier(2);
        @Test void ac_test_38_three() throws Exception { calls(3); }
        @Test void ac_test_38_seven() throws Exception { calls(7); }
        private void calls(int count) throws Exception {
            BARRIER.await(10, TimeUnit.SECONDS);
            for (int i = 0; i < count; i++) { alpha.ping(); }
        }
    }

    static class OutputFailure extends Enabled {
        @Test void ac_test_39_failure() throws Exception {
            alpha.ping();
            Files.delete(output(getClass()));
            Files.createDirectory(output(getClass()));
            Files.writeString(output(getClass()).resolve("sentinel"), "existing");
        }
    }

    @SpringBootTest(classes = Host.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @TestPropertySource(properties = "topolith.modules.beta.mode=loopback")
    static class Loopback extends Enabled {
        @Test void ac_test_37_call() { assertEquals("false", alpha.callBeta()); }
    }

    @TestPropertySource(properties = "topolith.modules.beta.mode=external")
    static class External extends Enabled {
        static String url;
        @org.springframework.test.context.DynamicPropertySource
        static void remote(org.springframework.test.context.DynamicPropertyRegistry registry) {
            registry.add("topolith.modules.beta.remote.url", () -> url);
        }
        @Test void ac_test_37_call() { assertEquals("false", alpha.callBeta()); }
    }
}
