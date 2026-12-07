package io.github.rey5137.topolith.spring.boot;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.events.TopolithModulithAutoConfiguration;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderConfirmed;
import io.github.rey5137.topolith.spring.cloud.TopolithStreamAutoConfiguration;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderPlaced;
import org.h2.jdbcx.JdbcConnectionPool;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.function.cloudevent.CloudEventsFunctionExtensionConfiguration;
import org.springframework.cloud.function.context.config.ContextFunctionCatalogAutoConfiguration;
import org.springframework.cloud.stream.binder.test.TestChannelBinderConfiguration;
import org.springframework.cloud.stream.function.FunctionConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.integration.config.GlobalChannelInterceptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.modulith.events.config.EnablePersistentDomainEvents;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.core.EventSerializer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

public final class CloudStreamHost {
    public static final String TYPE = OrderPlaced.class.getName();

    public static class Gate {
        public final AtomicInteger attempts = new AtomicInteger();
        public final AtomicInteger failures = new AtomicInteger();
        public final AtomicInteger commits = new AtomicInteger();
        public final List<String> traces = new CopyOnWriteArrayList<>();
        public volatile CountDownLatch entered;
        public volatile CountDownLatch release;
        public EventPublicationRepository repository;
        public final List<Integer> publications = new CopyOnWriteArrayList<>();

        @EventListener public void beforeCommit(OrderConfirmed event) { beforeCommit(new OrderPlaced(event.id())); }

        @EventListener public void beforeCommit(OrderPlaced event) {
            attempts.incrementAndGet();
            traces.add(String.valueOf(MDC.get("trace")));
            publications.add(repository.findIncompletePublications().size());
            if (failures.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
                throw new IllegalStateException("inbound transaction rejected");
            }
            if (entered != null) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) { throw new IllegalStateException("gate timed out"); }
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { commits.incrementAndGet(); }
            });
        }
    }

    public static class Listener {
        public final List<String> received = new CopyOnWriteArrayList<>();
        public final List<String> traces = new CopyOnWriteArrayList<>();
        public List<String> received() { return received; }
        public List<String> traces() { return traces; }
        @ApplicationModuleListener public void receive(OrderConfirmed event) { receive(new OrderPlaced(event.id())); }
        @ApplicationModuleListener public void receive(OrderPlaced event) {
            received.add(event.id());
            traces.add(String.valueOf(MDC.get("trace")));
        }
    }

    public static class Outbound implements ChannelInterceptor {
        public final List<Message<?>> messages = new CopyOnWriteArrayList<>();
        public final List<String> threads = new CopyOnWriteArrayList<>();
        public final List<Boolean> transactions = new CopyOnWriteArrayList<>();
        public final List<Exception> errors = new CopyOnWriteArrayList<>();
        public final AtomicInteger failures = new AtomicInteger();
        @Override public void afterSendCompletion(Message<?> message, MessageChannel channel, boolean sent,
                Exception failure) {
            if (failure != null && message.getHeaders().containsKey("topolith-event-type")) { errors.add(failure); }
        }
        @Override public Message<?> preSend(Message<?> message, MessageChannel channel) {
            if (message.getHeaders().containsKey("topolith-event-type")) {
                messages.add(message);
                threads.add(Thread.currentThread().getName());
                transactions.add(TransactionSynchronizationManager.isActualTransactionActive());
                if (failures.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
                    throw new IllegalStateException("send rejected");
                }
            }
            return message;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync(proxyTargetClass = true)
    @EnableTransactionManagement(proxyTargetClass = true)
    @EnablePersistentDomainEvents
    @Import(EventListenerConfiguration.class)
    static class Host {
        @Bean(destroyMethod = "dispose") JdbcConnectionPool dataSource() {
            var source = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
            new ResourceDatabasePopulator(new ClassPathResource(
                    "org/springframework/modulith/events/jdbc/schemas/v2/schema-h2.sql")).execute(source);
            return source;
        }
        @Bean JdbcTemplate jdbcTemplate(javax.sql.DataSource source) { return new JdbcTemplate(source); }
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean JsonMapper hostJsonMapper() { return new JsonMapper(); }
        @Bean EventSerializer eventSerializer(JsonMapper mapper) {
            return new EventSerializer() {
                @Override public Object serialize(Object event) { return mapper.writeValueAsString(event); }
                @Override public <T> T deserialize(Object value, Class<T> type) {
                    return mapper.readValue(value.toString(), type);
                }
            };
        }
        @Bean DataSourceTransactionManager transactionManager(javax.sql.DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean ThreadPoolTaskExecutor taskExecutor() {
            var executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(2);
            executor.setThreadNamePrefix("stream-listener-");
            return executor;
        }
        @Bean @GlobalChannelInterceptor(patterns = "*") Outbound outbound() { return new Outbound(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class PropagationFixture {
        @Bean ContextPropagation contextPropagation(
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans) {
            return new ContextPropagation(List.of("trace"), 0, true,
                    beans.getBeanProvider(TenantContext.class), List.of());
        }
    }

    public static ApplicationContextRunner runner(String publisherMode, String listenerMode, String... properties)
            throws ClassNotFoundException {
        return runner(TestChannelBinderConfiguration.applicationContextRunner(Host.class),
                publisherMode, listenerMode, Set.of(TYPE), true, properties);
    }

    /** The Cloud Stream host with a persistent registry but without topolith-events' Modulith adapter (D-203). */
    public static ApplicationContextRunner withoutEventsAdapter(String publisherMode, String listenerMode)
            throws ClassNotFoundException {
        return runner(TestChannelBinderConfiguration.applicationContextRunner(Host.class),
                publisherMode, listenerMode, Set.of(TYPE), false);
    }

    @Configuration(proxyBeanMethods = false)
    @org.springframework.integration.config.EnableIntegration
    @Import(Host.class)
    static class KafkaHost { }

    @Configuration(proxyBeanMethods = false)
    @org.springframework.boot.autoconfigure.EnableAutoConfiguration
    @Import(Host.class)
    public static class AotHost { }

    public static ApplicationContextRunner rabbitRunner(String publisherMode, String listenerMode,
            String... properties) throws ClassNotFoundException {
        return kafkaRunner(publisherMode, listenerMode, properties)
                .withPropertyValues("spring.cloud.stream.default-binder=rabbit");
    }

    public static ApplicationContextRunner kafkaRunner(String publisherMode, String listenerMode,
            String... properties) throws ClassNotFoundException {
        return runner(new ApplicationContextRunner().withUserConfiguration(KafkaHost.class)
                        .withConfiguration(AutoConfigurations.of(
                                org.springframework.cloud.stream.config.BindingServiceConfiguration.class)),
                publisherMode, listenerMode, Set.of(TYPE, OrderConfirmed.class.getName()),
                true, properties).withPropertyValues("spring.cloud.stream.default-binder=kafka");
    }

    private static ApplicationContextRunner runner(ApplicationContextRunner runner, String publisherMode,
            String listenerMode, Set<String> types, boolean adapter, String... properties)
            throws ClassNotFoundException {
        var payment = ModuleDescriptor.builder("payment")
                .packageName("io.github.rey5137.topolith.spring.cloud.fixture.payment")
                .apiPackages(List.of(OrderPlaced.class.getPackageName())).apiVersion("1.0.0")
                .publishes(types).build();
        var user = ModuleDescriptor.builder("user").packageName("fixture.user")
                .apiPackages(List.of("fixture.user.api")).apiVersion("1.0.0").listens(types).build();
        var topology = Topology.resolve(List.of(payment, user), List.of(),
                Map.of("payment", publisherMode, "user", listenerMode), null);
        var publishers = new java.util.LinkedHashMap<String, String>();
        types.forEach(type -> publishers.put(type, "payment"));
        var events = new EventTopology(topology, publishers, Map.of("user", types));
        return runner
                .withUserConfiguration(PropagationFixture.class)
                .withConfiguration(AutoConfigurations.of(ContextFunctionCatalogAutoConfiguration.class,
                        CloudEventsFunctionExtensionConfiguration.class, FunctionConfiguration.class,
                        TopolithStreamAutoConfiguration.class,
                        Class.forName("org.springframework.modulith.events.jdbc."
                                + "JdbcEventPublicationAutoConfiguration")))
                .withConfiguration(adapter ? AutoConfigurations.of(TopolithModulithAutoConfiguration.class,
                        org.springframework.modulith.events.config.EventExternalizationAutoConfiguration.class)
                        : AutoConfigurations.of())
                .withPropertyValues("spring.application.name=host",
                        "spring.cloud.stream.default.consumer.back-off-initial-interval=1",
                        "spring.cloud.stream.default.consumer.back-off-max-interval=1")
                .withPropertyValues(properties).withInitializer(context -> {
                    var generic = (GenericApplicationContext) context;
                    generic.registerBean("topolithEventTransportRuntime", EventTransportRuntime.class,
                            () -> new EventTransportRuntime(context.getBeanFactory(),
                                    context.getEnvironment(), events));
                    if (topology.internal().contains("user")) {
                        generic.registerBean(Gate.class, () -> {
                            var gate = new Gate();
                            gate.repository = context.getBean(EventPublicationRepository.class);
                            return gate;
                        });
                        generic.registerBean(Listener.class);
                    }
                    context.getBeanFactory().registerSingleton(TopologyResolver.RESOLUTION_BEAN,
                            new TopologyResolver.Resolution(topology, Map.of(Gate.class.getName(), "user",
                                    Listener.class.getName(), "user"), Map.of(), List.of(), Map.of(), Set.of(),
                                    Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of(), Set.of(),
                                    Map.of()));
                });
    }

    public static void stop(org.springframework.context.ApplicationContext context) {
        context.getBean(EventTransportRuntime.class).stop();
    }
    public static void start(org.springframework.context.ApplicationContext context) {
        context.getBean(EventTransportRuntime.class).start();
    }
    private CloudStreamHost() { }
}
