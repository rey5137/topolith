package io.github.rey5137.topolith.spring.boot;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import fixture.eventparity.publisher.api.Created;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.test.EventParitySupport;
import io.github.rey5137.topolith.spring.test.InMemoryEventTransport;
import io.github.rey5137.topolith.spring.test.TopolithPlacementTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class EventPlacementParityTest extends TopolithPlacementTest {
    EventPlacementParityTest() { super("listener"); }

    record Receipt(Created value, String trace, String tenant, String request, boolean transaction, String thread) { }

    static class Tenant implements TenantContext {
        static final ThreadLocal<String> VALUE = new ThreadLocal<>();
        @Override public String current() { return VALUE.get(); }
        @Override public Scope open(Request request) {
            String previous = VALUE.get();
            VALUE.set(request.tenant());
            return () -> { if (previous == null) { VALUE.remove(); } else { VALUE.set(previous); } };
        }
    }

    static class Carrier implements ContextCarrier {
        static final ThreadLocal<String> VALUE = new ThreadLocal<>();
        @Override public String name() { return "request"; }
        @Override public String current() { return VALUE.get(); }
        @Override public Scope open(String value) {
            String previous = VALUE.get();
            VALUE.set(value);
            return () -> { if (previous == null) { VALUE.remove(); } else { VALUE.set(previous); } };
        }
    }

    static class Listener {
        private final BlockingQueue<Receipt> received = new LinkedBlockingQueue<>();
        public BlockingQueue<Receipt> received() { return received; }
        @ApplicationModuleListener
        public void receive(Created event) {
            received.add(new Receipt(event, MDC.get("trace"), Tenant.VALUE.get(), Carrier.VALUE.get(),
                    TransactionSynchronizationManager.isActualTransactionActive(), Thread.currentThread().getName()));
        }
    }

    static class Manager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object tx, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { }
        @Override protected void doRollback(DefaultTransactionStatus status) { }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @EnableTransactionManagement
    @Import(EventListenerConfiguration.class)
    static class Host {
        @Bean JsonMapper jsonMapper() {
            return JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
        }
        @Bean Manager transactionManager() { return new Manager(); }
        @Bean Listener listener() { return new Listener(); }
        @Bean ThreadPoolTaskExecutor taskExecutor() {
            var executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(1);
            executor.setMaxPoolSize(1);
            executor.setQueueCapacity(32);
            executor.setThreadNamePrefix("parity-listener-");
            return executor;
        }
        @Bean InMemoryEventTransport eventTransport(JsonMapper mapper) { return new InMemoryEventTransport(mapper); }
        @Bean Tenant tenantContext() { return new Tenant(); }
        @Bean Carrier requestContext() { return new Carrier(); }
        @Bean ContextPropagation contextPropagation(
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans) {
            return new ContextPropagation(List.of("trace"), 1, true,
                    beans.getBeanProvider(TenantContext.class), List.of(beans.getBean(Carrier.class)));
        }
    }

    private WebApplicationContextRunner runner(String publisherMode) {
        return withPlacement(new WebApplicationContextRunner().withUserConfiguration(Host.class)
                .withPropertyValues("spring.application.name=event-parity")
                .withInitializer(context -> {
                    String type = Created.class.getName();
                    var publisher = ModuleDescriptor.builder("publisher").packageName("fixture.eventparity.publisher")
                            .apiPackages(List.of(Created.class.getPackageName())).apiVersion("1.0.0")
                            .publishes(Set.of(type)).build();
                    var listener = ModuleDescriptor.builder("listener").packageName("fixture.eventparity.listener")
                            .apiPackages(List.of("fixture.eventparity.listener.api")).apiVersion("1.0.0")
                            .listens(Set.of(type)).build();
                    String mode = context.getEnvironment().getProperty("topolith.modules.listener.mode");
                    var topology = Topology.resolve(List.of(publisher, listener), List.of(),
                            Map.of("publisher", publisherMode, "listener", mode), null);
                    var beans = context.getBeanFactory();
                    beans.registerSingleton("topolithTopology", topology);
                    beans.registerSingleton(TopologyResolver.RESOLUTION_BEAN, new TopologyResolver.Resolution(topology,
                            Map.of(Listener.class.getName(), "listener"), Map.of(), List.of(), Map.of(), Set.of(),
                            Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of(), Set.of(), Map.of()));
                    context.addBeanFactoryPostProcessor(factory -> {
                        factory.getBeanDefinition("listener").setBeanClassName(Listener.class.getName());
                        var definition = org.springframework.beans.factory.support.BeanDefinitionBuilder
                                .genericBeanDefinition(EventTransportRuntime.class, () -> new EventTransportRuntime(
                                        factory, context.getEnvironment(), new EventTopology(topology,
                                        Map.of(type, "publisher"), Map.of("listener", Set.of(type)))))
                                .getBeanDefinition();
                        ((org.springframework.beans.factory.support.BeanDefinitionRegistry) factory)
                                .registerBeanDefinition("topolithEventTransportRuntime", definition);
                    });
                    EventParitySupport.install(context);
                }));
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_evt_15_internal_and_loopback_preserve_values_context_commit_and_async_delivery(String publisherMode) {
        runner(publisherMode).run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var listener = context.getBean(Listener.class);
            var transport = context.getBean(InMemoryEventTransport.class);
            var transaction = new TransactionTemplate(context.getBean(Manager.class));
            var original = new Created("order-1");
            String publishingThread = Thread.currentThread().getName();
            MDC.put("trace", "publish-context");
            Tenant.VALUE.set("tenant/one");
            Carrier.VALUE.set("request one");
            try {
                transaction.executeWithoutResult(status -> {
                    context.publishEvent(original);
                    assertTrue(listener.received().isEmpty(), "delivery must wait for commit");
                    MDC.put("trace", "after-publication");
                });
            } finally {
                MDC.remove("trace");
                Tenant.VALUE.remove();
                Carrier.VALUE.remove();
            }
            transport.awaitIdle(Duration.ofSeconds(5));
            var received = listener.received().poll(5, TimeUnit.SECONDS);
            assertNotNull(received, placement().id());
            assertEquals("order-1", received.value().orderId);
            assertNotSame(original, received.value());
            assertEquals("publish-context", received.trace());
            assertEquals("tenant/one", received.tenant());
            assertEquals("request one", received.request());
            assertTrue(received.transaction());
            assertNotEquals(publishingThread, received.thread());
            assertTrue(received.thread().startsWith("parity-listener-"));
            assertNull(listener.received().poll(50, TimeUnit.MILLISECONDS));
            received.value().orderId = "listener change";
            assertEquals("order-1", original.orderId);
            EventParitySupport.assertUnchanged(context.getSourceApplicationContext());
            transaction.executeWithoutResult(status -> {
                context.publishEvent(new Created("rolled-back"));
                status.setRollbackOnly();
            });
            transport.awaitIdle(Duration.ofSeconds(5));
            assertNull(listener.received().poll(50, TimeUnit.MILLISECONDS));
        });
    }

    @Test
    void ac_evt_15_ac_evt_22_duplicate_and_reordered_deliveries_use_the_real_inbound() {
        runner("loopback").run(context -> {
            if (context.getStartupFailure() != null) { throw new AssertionError(context.getStartupFailure()); }
            var transport = context.getBean(InMemoryEventTransport.class);
            var listener = context.getBean(Listener.class);
            var transaction = new TransactionTemplate(context.getBean(Manager.class));
            transport.hold();
            transaction.executeWithoutResult(status -> {
                for (String value : List.of("one", "two", "three")) { context.publishEvent(new Created(value)); }
            });
            transport.awaitIdle(Duration.ofSeconds(5));
            assertTrue(listener.received().isEmpty());
            transport.release(true, 2);
            transport.awaitIdle(Duration.ofSeconds(5));
            var values = new java.util.ArrayList<Receipt>();
            for (int index = 0; index < 6; index++) {
                var receipt = listener.received().poll(5, TimeUnit.SECONDS);
                assertNotNull(receipt);
                values.add(receipt);
            }
            assertEquals(List.of("three", "three", "two", "two", "one", "one"), values.stream()
                    .map(receipt -> receipt.value().orderId).toList());
            assertTrue(values.stream().allMatch(Receipt::transaction));
            assertTrue(values.stream().allMatch(receipt -> receipt.trace() == null && receipt.tenant() == null
                    && receipt.request() == null), "previous delivery context must be cleared");
            assertNotSame(values.getFirst().value(), values.get(1).value());
            assertNull(listener.received().poll(50, TimeUnit.MILLISECONDS));
        });
    }
}
