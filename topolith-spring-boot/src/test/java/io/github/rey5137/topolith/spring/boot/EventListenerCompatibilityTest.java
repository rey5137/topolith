package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.github.rey5137.topolith.core.Topology;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

class EventListenerCompatibilityTest {
    static class Ordinary {
        final AtomicReference<ContextRefreshedEvent> refreshed = new AtomicReference<>();
        final AtomicReference<ContextRefreshedEvent> conditional = new AtomicReference<>();

        @EventListener(ContextRefreshedEvent.class)
        public void refreshed(ContextRefreshedEvent event) { refreshed.set(event); }

        @EventListener(condition = "#root.event instanceof T(org.springframework.context.event.ContextRefreshedEvent)")
        public void conditional(ContextRefreshedEvent event) { conditional.set(event); }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(EventListenerConfiguration.class)
    static class PlainHost {
        @Bean Ordinary ordinary() { return new Ordinary(); }
        @Bean AtomicReference<ContextRefreshedEvent> refreshed(Ordinary ordinary) { return ordinary.refreshed; }
        @Bean EventTransportRuntime runtime(ConfigurableListableBeanFactory beans, Environment environment) {
            var topology = Topology.resolve(List.of(), List.of(), Map.of(), null);
            return new EventTransportRuntime(beans, environment, new EventTopology(topology, Map.of(), Map.of()));
        }
    }

    static final class FinalExecutor implements Executor, AutoCloseable {
        private final java.util.concurrent.ExecutorService delegate = Executors.newSingleThreadExecutor();
        @Override public void execute(Runnable task) { delegate.execute(task); }
        @Override public void close() throws InterruptedException {
            delegate.shutdownNow();
            assertTrue(delegate.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    static class ConditionalListener {
        private boolean enabled;
        private final List<String> received = new java.util.ArrayList<>();
        public boolean isEnabled() { return enabled; }
        @TransactionalEventListener(condition = "@conditionalListener.enabled")
        public void receive(String event) { received.add(event); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TransactionalHost {
        @Bean ConditionalListener conditionalListener() { return new ConditionalListener(); }
        @Bean EventTransportTest.Manager transactionManager() { return new EventTransportTest.Manager(); }
    }

    record ExecutorConsumer(FinalExecutor executor) { }

    static class AsyncListener {
        final BlockingQueue<String> traces = new LinkedBlockingQueue<>();
        public BlockingQueue<String> traces() { return traces; }
        @Async("listenerExecutor")
        @EventListener
        public void receive(String value) { traces.add(value + ":" + MDC.get("trace")); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync(proxyTargetClass = true)
    @Import(PlainHost.class)
    static class ExecutorHost {
        @Bean FinalExecutor listenerExecutor() { return new FinalExecutor(); }
        @Bean ExecutorConsumer consumer(FinalExecutor executor) { return new ExecutorConsumer(executor); }
        @Bean AsyncListener asyncListener() { return new AsyncListener(); }
        @Bean ContextPropagation context(ConfigurableListableBeanFactory beans) {
            return new ContextPropagation(List.of("trace"), 0, true,
                    beans.getBeanProvider(TenantContext.class), List.of());
        }
    }

    @Test
    void ac_evt_11_ordinary_application_events_and_spel_conditions_keep_the_original_event() {
        new ApplicationContextRunner().withUserConfiguration(PlainHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var ordinary = context.getBean(Ordinary.class);
            assertNotNull(ordinary.refreshed.get());
            assertSame(context.getSourceApplicationContext(), ordinary.refreshed.get().getApplicationContext());
            assertSame(ordinary.refreshed.get(), ordinary.conditional.get());
        });
    }

    @Test
    void ac_evt_11_spel_condition_sees_the_original_application_event() {
        new ApplicationContextRunner().withUserConfiguration(PlainHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var conditional = context.getBean(Ordinary.class).conditional.get();
            assertNotNull(conditional);
            assertSame(context.getSourceApplicationContext(), conditional.getApplicationContext());
        });
    }

    @Test
    void ac_evt_11_ordinary_tests_keep_modulith_core_off_the_runtime_classpath() {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("org.springframework.modulith.events.core.EventPublicationRegistry"));
    }

    @Test
    void ac_evt_11_transactional_condition_is_evaluated_at_commit_like_plain_spring() {
        for (boolean decorated : List.of(false, true)) {
            var runner = new ApplicationContextRunner().withUserConfiguration(TransactionalHost.class);
            if (decorated) { runner = runner.withUserConfiguration(PlainHost.class); }
            runner.run(context -> {
                assertNull(context.getStartupFailure());
                var listener = context.getBean(ConditionalListener.class);
                new TransactionTemplate(context.getBean(EventTransportTest.Manager.class)).executeWithoutResult(tx -> {
                    context.publishEvent("event");
                    assertTrue(listener.received.isEmpty());
                    listener.enabled = true;
                });
                assertEquals(List.of("event"), listener.received, "decorated=" + decorated);
            });
        }
    }

    @Test
    void ac_evt_11_ordinary_listener_starts_without_optional_spring_tx() throws Exception {
        try (var loader = new WithoutTransactions()) {
            Class<?> host = loader.loadClass(PlainHost.class.getName());
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(host).run(context -> {
                assertNull(context.getStartupFailure());
                assertNotNull(context.getBean(AtomicReference.class).get());
            });
        }
    }

    @Test
    void ac_evt_15_final_executor_keeps_its_type_and_named_async_listener_restores_context() {
        new ApplicationContextRunner().withUserConfiguration(ExecutorHost.class).run(context -> {
            assertNull(context.getStartupFailure());
            var executor = context.getBean(FinalExecutor.class);
            assertSame(executor, context.getBean(ExecutorConsumer.class).executor());
            MDC.put("trace", "published");
            try { context.publishEvent("event"); } finally { MDC.remove("trace"); }
            assertEquals("event:published", context.getBean(AsyncListener.class).traces().poll(5, TimeUnit.SECONDS));
            var unrelated = new java.util.concurrent.CompletableFuture<String>();
            MDC.put("trace", "unrelated");
            try { executor.execute(() -> unrelated.complete(String.valueOf(MDC.get("trace")))); }
            finally { MDC.remove("trace"); }
            assertEquals("null", unrelated.get(5, TimeUnit.SECONDS));
        });
    }

    /** Reload production classes through the filter so direct optional-type references really fail linkage. */
    private static final class WithoutTransactions extends FilteredClassLoader {
        WithoutTransactions() { super("org.springframework.transaction"); }

        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("io.github.rey5137.topolith.spring.boot.")) { return super.loadClass(name, resolve); }
            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name);
                if (type == null) {
                    String resource = name.replace('.', '/') + ".class";
                    try (var input = getParent().getResourceAsStream(resource)) {
                        if (input == null) { throw new ClassNotFoundException(name); }
                        byte[] bytes = input.readAllBytes();
                        type = defineClass(name, bytes, 0, bytes.length);
                    } catch (IOException failure) { throw new ClassNotFoundException(name, failure); }
                }
                if (resolve) { resolveClass(type); }
                return type;
            }
        }
    }
}
