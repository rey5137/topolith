package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.events.ModulithPersistenceTest;
import io.github.rey5137.topolith.events.TopolithModulithAutoConfiguration;
import io.github.rey5137.topolith.events.fixture.payment.api.OrderPlaced;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Two independent hosts with the production capture, inbound transaction and persistent Modulith listeners. */
public final class BrokerInboundHost {
    public static final String TYPE = OrderPlaced.class.getName();

    public static class Gate {
        public final AtomicBoolean allow = new AtomicBoolean(true);
        public final AtomicInteger attempts = new AtomicInteger();
        public final AtomicInteger commits = new AtomicInteger();
        public void allow(boolean value) { allow.set(value); }
        public int attempts() { return attempts.get(); }
        public int commits() { return commits.get(); }
        @EventListener public void beforeCommit(OrderPlaced event) {
            attempts.incrementAndGet();
            if (!allow.get()) {
                try { Thread.sleep(30); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                throw new IllegalStateException("inbound transaction rejected");
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { commits.incrementAndGet(); }
            });
        }
    }

    public static class Healthy {
        public final AtomicInteger received = new AtomicInteger();
        public int received() { return received.get(); }
        @ApplicationModuleListener public void receive(OrderPlaced event) { received.incrementAndGet(); }
    }

    public static class Failing {
        public final AtomicInteger attempts = new AtomicInteger();
        public final AtomicInteger received = new AtomicInteger();
        public final AtomicBoolean fail = new AtomicBoolean();
        public void fail(boolean value) { fail.set(value); }
        public int attempts() { return attempts.get(); }
        public int received() { return received.get(); }
        @ApplicationModuleListener public void receive(OrderPlaced event) {
            attempts.incrementAndGet();
            if (fail.get()) { throw new IllegalStateException("listener rejected"); }
            received.incrementAndGet();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync(proxyTargetClass = true)
    @EnableTransactionManagement(proxyTargetClass = true)
    @Import({EventListenerConfiguration.class, ModulithPersistenceTest.Database.class})
    static class Host {
        @Bean JsonMapper jsonMapper() { return new JsonMapper(); }
        @Bean DataSourceTransactionManager transactionManager(javax.sql.DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean ThreadPoolTaskExecutor taskExecutor() {
            var executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(2);
            executor.setThreadNamePrefix("broker-listener-");
            return executor;
        }
    }

    public static ApplicationContextRunner runner(EventTransport transport, String app, String destination,
            String publisherMode, String listenerMode) throws ClassNotFoundException {
        var payment = ModuleDescriptor.builder("payment")
                .packageName("io.github.rey5137.topolith.events.fixture.payment")
                .apiPackages(List.of(OrderPlaced.class.getPackageName())).apiVersion("1.0.0")
                .publishes(Set.of(TYPE)).build();
        var user = ModuleDescriptor.builder("user").packageName("fixture.user")
                .apiPackages(List.of("fixture.user.api")).apiVersion("1.0.0").listens(Set.of(TYPE)).build();
        var topology = Topology.resolve(List.of(payment, user), List.of(),
                Map.of("payment", publisherMode, "user", listenerMode), null);
        var events = new EventTopology(topology, Map.of(TYPE, "payment"), Map.of("user", Set.of(TYPE)));
        return new ApplicationContextRunner().withUserConfiguration(Host.class)
                .withConfiguration(AutoConfigurations.of(TopolithModulithAutoConfiguration.class,
                        org.springframework.modulith.events.config.EventExternalizationAutoConfiguration.class,
                        Class.forName("org.springframework.modulith.events.jdbc."
                                + "JdbcEventPublicationAutoConfiguration")))
                .withPropertyValues("spring.application.name=" + app, "topolith.events.destinations." + TYPE
                        + "=" + destination)
                .withBean(EventTransport.class, () -> transport).withInitializer(context -> {
                    var generic = (GenericApplicationContext) context;
                    generic.registerBean("topolithEventTransportRuntime", EventTransportRuntime.class,
                            () -> new EventTransportRuntime(context.getBeanFactory(),
                                    context.getEnvironment(), events));
                    if (topology.internal().contains("user")) {
                        generic.registerBean(Gate.class);
                        generic.registerBean(Healthy.class);
                        generic.registerBean(Failing.class);
                    }
                    context.getBeanFactory().registerSingleton(TopologyResolver.RESOLUTION_BEAN,
                            new TopologyResolver.Resolution(topology, Map.of(Gate.class.getName(), "user",
                                    Healthy.class.getName(), "user", Failing.class.getName(), "user"), Map.of(),
                                    List.of(), Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                                    Map.of(), List.of(), Set.of(), Map.of()));
                });
    }

    public static void publish(ApplicationContext context, String id) {
        new TransactionTemplate(context.getBean(DataSourceTransactionManager.class))
                .executeWithoutResult(status -> context.publishEvent(new OrderPlaced(id)));
    }

    public static void pause(ApplicationContext context) { context.getBean(EventTransportRuntime.class).stop(); }
    public static void resume(ApplicationContext context) { context.getBean(EventTransportRuntime.class).start(); }

    private BrokerInboundHost() { }
}
