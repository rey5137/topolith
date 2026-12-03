package io.github.rey5137.topolith.events;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import io.github.rey5137.topolith.spring.boot.internal.EventDeliveryDurability;
import io.github.rey5137.topolith.spring.boot.internal.EventExternalizationSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.modulith.events.EventExternalizationConfiguration;
import org.springframework.modulith.events.config.EventExternalizationAutoConfiguration;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.support.EventExternalizerModuleListener;
import org.springframework.modulith.events.support.EventExternalizationTransport;
import org.springframework.modulith.events.RoutingTarget;

import static org.assertj.core.api.Assertions.assertThat;

class ModulithAdapterTest {
    static final String TYPE = "payment.api.OrderPlaced";
    static final EventTransport.Envelope ENVELOPE = new EventTransport.Envelope(TYPE, "payment", "{\"id\":7}",
            Map.of("topolith-tenant", "user", "topolith-trace", "captured"));

    static class Source implements EventExternalizationSource, EventTransport {
        boolean enabled = true;
        String destination = TYPE;
        EventTransport.Envelope sent;
        String target;
        CompletableFuture<Void> result = new CompletableFuture<>() {
            @Override public CompletableFuture<Void> toCompletableFuture() {
                throw new UnsupportedOperationException("Only CompletionStage is promised");
            }
        };
        @Override public boolean enabled() { return enabled; }
        @Override public java.util.Set<String> publishingModules() { return java.util.Set.of("payment"); }
        @Override public java.util.Set<String> listeningModules() { return java.util.Set.of("user"); }
        @Override public boolean publishes(String module, String type) {
            return enabled && "payment".equals(module) && TYPE.equals(type);
        }
        @Override public EventTransport transport() { return this; }
        @Override public String destination(String type) { return destination; }
        @Override public CompletionStage<Void> send(String destination, Envelope envelope) {
            target = destination;
            sent = envelope;
            return result;
        }
        @Override public String broker(String destination) { return "in-memory"; }
        @Override public boolean supportsInbound() { return true; }
        @Override public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
            throw new UnsupportedOperationException();
        }
    }

    static ApplicationContextRunner runner(Source source) {
        return new ApplicationContextRunner().withConfiguration(
                AutoConfigurations.of(TopolithModulithAutoConfiguration.class,
                        EventExternalizationAutoConfiguration.class))
                .withBean(EventExternalizationSource.class, () -> source);
    }

    @SuppressWarnings("unchecked")
    static <T> T standIn(Class<T> type) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> null);
    }

    static ApplicationContextRunner persistent(Source source) {
        return runner(source).withBean(EventPublicationRegistry.class, () -> standIn(EventPublicationRegistry.class))
                .withBean(EventPublicationRepository.class, () -> standIn(EventPublicationRepository.class));
    }

    @Test void ac_evt_24_internal_and_loopback_envelopes_selected_without_local_listener() {
        var source = new Source();
        persistent(source).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EventExternalizerModuleListener.class);
            var configuration = context.getBean(EventExternalizationConfiguration.class);
            assertThat(configuration.supports(ENVELOPE)).isTrue();
            assertThat(configuration.map(ENVELOPE)).isSameAs(ENVELOPE);
            assertThat(configuration.supports(new EventTransport.Envelope(TYPE, "other", "{}", Map.of()))).isFalse();
        });
    }

    @Test void ac_evt_25_default_and_override_routing_preserve_captured_context() {
        var source = new Source();
        persistent(source).run(context -> {
            var configuration = context.getBean(EventExternalizationConfiguration.class);
            assertThat(configuration.determineTarget(ENVELOPE).getTarget()).isEqualTo(TYPE);
            source.destination = "orders";
            assertThat(configuration.determineTarget(ENVELOPE).getTarget()).isEqualTo("orders");
            assertThat(configuration.getHeadersFor(ENVELOPE)).containsAllEntriesOf(ENVELOPE.headers());
            var result = context.getBean(EventExternalizerModuleListener.class).externalize(ENVELOPE);
            assertThat(result).isNotDone();
            assertThat(source.sent).isSameAs(ENVELOPE);
            assertThat(source.target).isEqualTo("orders");
            source.result.complete(null);
            assertThat(result).isCompleted();
        });
    }

    /** D-203: the seam topolith-spring-boot checks reports persistence and the registry-backed externalizer. */
    @Test void ac_evt_26_durability_seam_reports_persistent_registry_and_externalizer() {
        persistent(new Source()).run(context -> {
            var durability = context.getBean(EventDeliveryDurability.class);
            assertThat(durability.durableInbound()).isTrue();
            assertThat(durability.durableOutbound()).isTrue();
        });
        var listenerOnly = new Source();
        listenerOnly.enabled = false;
        persistent(listenerOnly).run(context -> {
            var durability = context.getBean(EventDeliveryDurability.class);
            assertThat(durability.durableInbound()).isTrue();
            assertThat(durability.durableOutbound()).isFalse();
        });
        runner(listenerOnly).withBean(EventPublicationRegistry.class, () -> standIn(EventPublicationRegistry.class))
                .run(context -> {
                    var durability = context.getBean(EventDeliveryDurability.class);
                    assertThat(durability.durableInbound()).isFalse();
                    assertThat(durability.durableOutbound()).isFalse();
                });
    }

    @Test void ac_evt_26_missing_or_memory_only_registry_raises_tl0074() {
        runner(new Source()).run(context -> {
            assertDiagnostic(context.getStartupFailure(), "TL0074");
            assertThat(context.getStartupFailure()).hasStackTraceContaining("payment")
                    .hasStackTraceContaining("user").hasStackTraceContaining("persistent Event Publication Registry");
        });
        runner(new Source()).withBean(EventPublicationRegistry.class, () -> standIn(EventPublicationRegistry.class))
                .run(context -> assertDiagnostic(context.getStartupFailure(), "TL0074"));
    }

    @Test void ac_evt_27_replacing_configuration_raises_tl0075_naming_host() {
        persistent(new Source()).withBean("hostConfiguration", EventExternalizationConfiguration.class,
                EventExternalizationConfiguration::disabled).run(context -> {
                    assertDiagnostic(context.getStartupFailure(), "TL0075");
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("hostConfiguration");
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class ComposingHost {
        @Bean EventExternalizationConfiguration hostConfiguration(TopolithEventExternalization topolith) {
            return topolith.compose(EventExternalizationConfiguration.disabled());
        }
    }

    @Test void ac_evt_27_documented_composition_preserves_selection() {
        persistent(new Source()).withUserConfiguration(ComposingHost.class).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EventExternalizationConfiguration.class);
            assertThat(context.getBean(EventExternalizationConfiguration.class).supports(ENVELOPE)).isTrue();
        });
    }

    record HostNotice(String text) { }

    @Configuration(proxyBeanMethods = false)
    static class SelectingHost {
        @Bean EventExternalizationConfiguration hostConfiguration(TopolithEventExternalization topolith) {
            return topolith.compose(EventExternalizationConfiguration.externalizing().selectByType(HostNotice.class)
                    .routeAll(event -> RoutingTarget.forTarget("host-notices").withoutKey()).build());
        }
    }

    @Test void ac_evt_27_composition_preserves_host_transport_and_failed_delivery_can_retry() {
        var source = new Source();
        var calls = new java.util.ArrayList<Object>();
        var pending = new java.util.concurrent.atomic.AtomicReference<>(new CompletableFuture<Void>());
        persistent(source).withUserConfiguration(SelectingHost.class)
                .withBean(EventExternalizationTransport.class, () -> (event, target) -> {
                    calls.add(event);
                    assertThat(target.getTarget()).isEqualTo("host-notices");
                    return pending.get();
                }).run(context -> {
                    assertThat(context).hasNotFailed();
                    var externalizer = context.getBean(EventExternalizerModuleListener.class);
                    var notice = new HostNotice("ready");
                    var failed = externalizer.externalize(notice);
                    assertThat(failed).isNotDone();
                    pending.get().completeExceptionally(new IllegalStateException("host broker unavailable"));
                    assertThat(failed).isCompletedExceptionally();
                    pending.set(new CompletableFuture<>());
                    var retry = externalizer.externalize(notice);
                    pending.get().complete(null);
                    assertThat(retry).isCompleted();
                    assertThat(calls).containsExactly(notice, notice);
                    assertThat(source.sent).isNull();
                    var envelope = externalizer.externalize(ENVELOPE);
                    source.result.complete(null);
                    assertThat(envelope).isCompleted();
                    assertThat(source.sent).isEqualTo(ENVELOPE);
                    assertThat(calls).hasSize(2);
                });
    }

    @Test void ac_evt_27_composed_host_events_externalize_without_active_topolith_publishers() {
        var source = new Source();
        source.enabled = false;
        var calls = new java.util.ArrayList<Object>();
        persistent(source).withUserConfiguration(SelectingHost.class)
                .withBean(EventExternalizationTransport.class, () -> (event, target) -> {
                    calls.add(event);
                    assertThat(target.getTarget()).isEqualTo("host-notices");
                    return CompletableFuture.completedFuture(null);
                }).run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(EventExternalizerModuleListener.class);
                    var configuration = context.getBean(EventExternalizationConfiguration.class);
                    var notice = new HostNotice("ready");
                    assertThat(configuration.supports(notice)).isTrue();
                    assertThat(configuration.supports(ENVELOPE)).isFalse();
                    var result = context.getBean(EventExternalizerModuleListener.class).externalize(notice);
                    assertThat(result).isCompleted();
                    assertThat(calls).containsExactly(notice);
                    assertThat(source.sent).isNull();
                });
    }

    @Test void ac_evt_30_none_contributes_no_listener_or_destination_without_registry() {
        var source = new Source();
        source.enabled = false;
        runner(source).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(EventExternalizerModuleListener.class);
            assertThat(context.getBean(EventExternalizationConfiguration.class).supports(ENVELOPE)).isFalse();
            assertThat(source.target).isNull();
        });
    }

    @Test void ac_evt_25_failed_stage_leaves_externalization_failed() {
        var source = new Source();
        persistent(source).run(context -> {
            var result = context.getBean(EventExternalizerModuleListener.class).externalize(ENVELOPE);
            source.result.completeExceptionally(new IllegalStateException("broker unavailable"));
            assertThat(result).isCompletedExceptionally();
        });
    }

    private static void assertDiagnostic(Throwable failure, String code) {
        assertThat(failure).hasRootCauseInstanceOf(TopolithException.class).hasStackTraceContaining(code + ":");
    }
}
