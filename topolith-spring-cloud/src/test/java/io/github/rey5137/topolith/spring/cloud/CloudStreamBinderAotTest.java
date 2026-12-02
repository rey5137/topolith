package io.github.rey5137.topolith.spring.cloud;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.boot.CloudStreamHost;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.cloud.fixture.payment.api.OrderPlaced;
import io.github.rey5137.topolith.spring.cloud.fixture.host.Host;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.cloud.stream.binding.BindingService;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.core.env.MapPropertySource;
import org.springframework.modulith.events.core.EventSerializer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("cloud-stream")
@Timeout(120)
@CompileWithForkedClassLoader
// Repeat the generated-host round trips with the optional binders present, rather than excluding their jars.
class CloudStreamBinderAotTest extends TopologyAotServiceIdTest {
    @TempDir Path temp;

    @Override Class<?> hostConfiguration() { return BinderHost.class; }
    @Override Map<String, Object> hostProperties() {
        return Map.of("topolith.events.transport", "topolithStreamEventTransport");
    }

    @Configuration(proxyBeanMethods = false)
    @Import(Host.class)
    static class BinderHost {
        @Bean EventSerializer eventSerializer(JsonMapper mapper) {
            return new EventSerializer() {
                @Override public Object serialize(Object event) { return mapper.writeValueAsString(event); }
                @Override public <T> T deserialize(Object value, Class<T> type) {
                    return mapper.readValue(value.toString(), type);
                }
            };
        }
    }

    @Test void ac_evt_28_generated_kafka_host_runs_with_prepared_output() throws Exception {
        generatedBinderHost("kafka");
    }

    @Test void ac_evt_28_generated_rabbit_host_runs_with_prepared_output() throws Exception {
        generatedBinderHost("rabbit");
    }

    private void generatedBinderHost(String binder) throws Exception {
        try (org.testcontainers.containers.GenericContainer<?> broker = binder.equals("kafka")
                ? new KafkaContainer("apache/kafka:3.9.1") : new RabbitMQContainer("rabbitmq:3.12.14-management")) {
            broker.withStartupTimeout(java.time.Duration.ofSeconds(60));
            broker.start();
            generatedBinderHost(binder, broker);
        }
    }

    private void generatedBinderHost(String binder, org.testcontainers.containers.GenericContainer<?> broker)
            throws Exception {
        Path descriptor = temp.resolve("META-INF/topolith/modules/payment.properties");
        Files.createDirectories(descriptor.getParent());
        try (var writer = Files.newBufferedWriter(descriptor)) {
            Descriptors.write(ModuleDescriptor.builder("payment")
                    .packageName("io.github.rey5137.topolith.spring.cloud.fixture.payment")
                    .apiPackages(List.of(OrderPlaced.class.getPackageName())).apiVersion("1.0.0")
                    .publishes(Set.of(OrderPlaced.class.getName())).build(), writer);
        }
        var settings = new java.util.HashMap<String, Object>();
        settings.put("topolith.modules.payment.mode", "internal");
        settings.put("topolith.refresh.enabled", "false");
        settings.put("spring.cloud.refresh.enabled", "false");
        settings.put("spring.cloud.stream.default-binder", binder);
        if (broker instanceof KafkaContainer kafka) {
            settings.put("spring.cloud.stream.kafka.binder.brokers", kafka.getBootstrapServers());
            settings.put("spring.kafka.bootstrap-servers", kafka.getBootstrapServers());
        } else if (broker instanceof RabbitMQContainer rabbit) {
            settings.put("spring.rabbitmq.host", rabbit.getHost());
            settings.put("spring.rabbitmq.port", rabbit.getAmqpPort());
            settings.put("spring.rabbitmq.username", rabbit.getAdminUsername());
            settings.put("spring.rabbitmq.password", rabbit.getAdminPassword());
            settings.put("spring.rabbitmq.publisher-confirm-type", "correlated");
        }
        settings.put("topolith.events.transport", "topolithStreamEventTransport");
        settings.put("spring.application.name", "host");
        generatedHost(CloudStreamHost.AotHost.class, settings, context -> {
            assertThat(context).hasNotFailed().hasBean("topolithStreamEventTransport");
            var transport = context.getBean("topolithStreamEventTransport", EventTransport.class);
            String destination = OrderPlaced.class.getName();
            var binding = context.getBean(BindingService.class).getProducerBinding(
                    TopolithStreamAutoConfiguration.StreamTransport.outputBinding(destination));
            assertThat(binding).isNotNull();
            assertThat(binding.isRunning()).isTrue();
            var transaction = new org.springframework.transaction.support.TransactionTemplate(
                    context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
            transaction.executeWithoutResult(status -> context.publishEvent(new OrderPlaced("aot")));
            var repository = context.getBean(org.springframework.modulith.events.core.EventPublicationRepository.class);
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos();
            while (!repository.findIncompletePublications().isEmpty() && System.nanoTime() < deadline) {
                try { Thread.sleep(25); }
                catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
            }
            assertThat(context.getBean(CloudStreamHost.Outbound.class).messages).hasSize(1);
            assertThat(repository.findIncompletePublications()).isEmpty();
            assertThat(transport.send(destination, new EventTransport.Envelope(destination, "payment", "{}", Map.of()))
                    .toCompletableFuture()).isCompleted();
        });
    }

    @Test void ac_evt_27_composed_host_transport_survives_generated_context_without_topolith_publishers()
            throws Exception {
        generatedHost(ComposedHost.class, Map.of("topolith.refresh.enabled", "false",
                "spring.cloud.refresh.enabled", "false",
                "topolith.events.transport", "topolithStreamEventTransport"), context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(
                            org.springframework.modulith.events.support.EventExternalizerModuleListener.class);
                    var notice = new HostNotice("ready");
                    assertThat(context.getBean(org.springframework.modulith.events.support
                            .EventExternalizerModuleListener.class).externalize(notice))
                            .succeedsWithin(java.time.Duration.ofSeconds(10));
                    assertThat(context.getBean(HostDeliveries.class).events).containsExactly(notice);
                });
    }

    public record HostNotice(String text) { }
    static class HostDeliveries { final java.util.List<Object> events = new java.util.ArrayList<>(); }

    @Configuration(proxyBeanMethods = false)
    @Import(CloudStreamHost.AotHost.class)
    static class ComposedHost {
        @Bean HostDeliveries hostDeliveries() { return new HostDeliveries(); }
        @Bean org.springframework.modulith.events.EventExternalizationConfiguration hostExternalization(
                io.github.rey5137.topolith.events.TopolithEventExternalization topolith) {
            return topolith.compose(org.springframework.modulith.events.EventExternalizationConfiguration
                    .externalizing()
                    .selectByType(HostNotice.class).routeAll(event -> org.springframework.modulith.events.RoutingTarget
                            .forTarget("host-notices").withoutKey()).build());
        }
        @Bean org.springframework.modulith.events.support.EventExternalizationTransport hostTransport(
                HostDeliveries deliveries) {
            return (event, target) -> {
                deliveries.events.add(event);
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            };
        }
    }

    private void generatedHost(Class<?> host, Map<String, Object> settings,
            java.util.function.Consumer<org.springframework.boot.test.context.assertj.AssertableApplicationContext>
                    check)
            throws Exception {
        try (var loader = new URLClassLoader(new URL[] {temp.toUri().toURL()}, getClass().getClassLoader());
                var build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("aot", settings));
            build.register(host);
            var generation = new TestGenerationContext(getClass());
            var initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            TestCompiler.forSystem().with(generation).compile(compiled ->
                    new ApplicationContextRunner(GenericApplicationContext::new).withClassLoader(loader)
                            .withInitializer(context -> {
                                context.getEnvironment().getPropertySources()
                                        .addFirst(new MapPropertySource("runtime", settings));
                                ApplicationContextInitializer<GenericApplicationContext> generated =
                                        compiled.getInstance(
                                        ApplicationContextInitializer.class, initializer);
                                generated.initialize((GenericApplicationContext) context);
                            }).run(check::accept));
        }
    }
}
