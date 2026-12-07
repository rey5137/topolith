package io.github.rey5137.topolith.spring.boot;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.sun.net.httpserver.HttpServer;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.boot.errorfixture.host.ClientHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The D-200 wire report and listener comparison, including events-only clients. */
@ExtendWith(OutputCaptureExtension.class)
class ModuleHandshakeTest {
    private static final String FIRST = EventTransportTest.EVENT;
    private static final String SECOND = FIRST + "Again";
    private static final AtomicReference<String> AUTH = new AtomicReference<>();

    private static class Transport implements DurableEventTransport {
        @Override public String broker(String destination) { return destination.equals(SECOND) ? "amqp" : "kafka"; }
        @Override public CompletionStage<Void> send(String destination, Envelope envelope) {
            return CompletableFuture.completedFuture(null);
        }
        @Override public boolean supportsInbound() { return true; }
        @Override public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
            return () -> { };
        }
    }

    private static String report(EventTransport transport, List<String> events) {
        return ModuleHandshake.write("publisher", "1.0.0", events, transport, type -> type);
    }

    @Test void ac_val_06_16_report_round_trips_mixed_brokers_and_ignores_unknown_members() {
        String json = report(new Transport(), List.of(FIRST, SECOND));
        var parsed = ModuleHandshake.read(json.replace("\"formatVersion\":1", "\"future\":true,\"formatVersion\":1"),
                "publisher");
        assertTrue(parsed.transport());
        assertEquals(new ModuleHandshake.Externalized(FIRST, "kafka"), parsed.externalized().get(FIRST));
        assertEquals(new ModuleHandshake.Externalized(SECOND, "amqp"), parsed.externalized().get(SECOND));
        assertEquals("1.0.0", parsed.apiVersion());
        assertTrue(new org.springframework.boot.json.BasicJsonParser().parseMap(json).get("events") instanceof Map);
    }

    @Test void ac_val_06_without_transport_the_report_has_no_externalized_events() {
        var parsed = ModuleHandshake.read(report(null, List.of(FIRST)), "publisher");
        assertFalse(parsed.transport());
        assertTrue(parsed.externalized().isEmpty());
    }

    @Test void ac_val_06_provider_enforces_the_handshake_size_limit() {
        assertThrows(IllegalArgumentException.class, () -> report(new Transport(),
                List.of("x".repeat(ModuleHandshake.MAX_BYTES))));
    }

    private static ApplicationContextRunner runner() {
        var original = EventTransportTest.events("external", "internal");
        var events = new EventTopology(original.topology(), Map.of(FIRST, "publisher", SECOND, "publisher"),
                Map.of("listener", Set.of(FIRST, SECOND)));
        return new ApplicationContextRunner().withPropertyValues("spring.application.name=handshake-test")
                .withBean(tools.jackson.databind.json.JsonMapper.class, tools.jackson.databind.json.JsonMapper::new)
                .withBean(org.springframework.transaction.PlatformTransactionManager.class,
                        EventTransportTest.Manager::new)
                .withBean(EventTransport.class, Transport::new)
                .withBean(ExternalErrorsConfiguration.CLIENTS_BEAN, ExternalClientBuilders.class)
                .withBean(TopologyResolver.RESOLUTION_BEAN, TopologyResolver.Resolution.class,
                        () -> new TopologyResolver.Resolution(events.topology(), Map.of(), Map.of(), List.of(),
                                Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                                List.of(), Set.of(), Map.of()))
                .withInitializer(context -> ((GenericApplicationContext) context).registerBean(
                        EventTransportRuntime.class, () -> new EventTransportRuntime(context.getBeanFactory(),
                                context.getEnvironment(), events)));
    }

    private static void client(org.springframework.context.ApplicationContext context, HttpServer server) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(1));
        factory.setReadTimeout(Duration.ofSeconds(2));
        context.getBean(ExternalClientBuilders.class).put("publisher", RestClient.builder().requestFactory(factory)
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/publisher"));
    }

    private static HttpServer server(String body, AtomicInteger hits, CountDownLatch arrived, CountDownLatch gate)
            throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/publisher/.topolith/handshake", exchange -> {
            hits.incrementAndGet();
            AUTH.set(exchange.getRequestHeaders().getFirst("X-Handshake-Test"));
            arrived.countDown();
            try {
                if (!gate.await(3, TimeUnit.SECONDS)) { throw new IllegalStateException("Response gate timed out"); }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        return server;
    }

    private static void checks(String body, Consumer<List<String>> assertions) throws Exception {
        var server = server(body, new AtomicInteger(), new CountDownLatch(0), new CountDownLatch(0));
        try {
            runner().run(context -> {
                assertNull(context.getStartupFailure());
                client(context, server);
                var warnings = new ArrayList<String>();
                var resolution = context.getBean(TopologyResolver.Resolution.class);
                ExternalVersionCheck.check(context.getBeanFactory(), resolution, warnings::add);
                ExternalVersionCheck.check(context.getBeanFactory(), resolution, warnings::add);
                assertions.accept(warnings);
            });
        } finally { server.stop(0); }
    }

    @Test void ac_val_16_equal_broker_tokens_and_destinations_do_not_warn() throws Exception {
        checks(report(new Transport(), List.of(FIRST, SECOND)), warnings -> assertTrue(warnings.isEmpty()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"module", "apiVersion", "formatVersion", "type", "destination", "broker"})
    void ac_val_18_null_required_members_only_warn_tl0015(String member) throws Exception {
        String json = report(new Transport(), List.of(FIRST, SECOND))
                .replaceFirst("\"" + member + "\":(?:\"[^\"]*\"|1)", "\"" + member + "\":null");
        assertThrows(IllegalArgumentException.class,
                () -> ModuleHandshake.read(json, member.equals("module") ? "null" : "publisher"));
        checks(json, warnings -> {
            assertEquals(2, warnings.size());
            assertTrue(warnings.stream().allMatch(line -> line.contains("TL0015")));
        });
    }

    @Test void ac_val_18_quoted_null_is_a_string_and_unknown_null_members_are_ignored() {
        var transport = new Transport() {
            @Override public String broker(String destination) { return "null"; }
        };
        String json = ModuleHandshake.write("null", "null", List.of("null"), transport, type -> "null")
                .replace("\"formatVersion\":1", "\"future\":{\"type\":null},\"formatVersion\":1");
        var parsed = ModuleHandshake.read(json, "null");
        assertEquals("null", parsed.apiVersion());
        assertEquals(new ModuleHandshake.Externalized("null", "null"), parsed.externalized().get("null"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "module|false", "apiVersion|42", "formatVersion|\"1\"", "type|bare",
            "type|true", "destination|false", "broker|42", "broker|\" \"", "transport|\"null\""
    })
    void ac_val_18_required_members_reject_wrong_token_types(String member, String value) throws Exception {
        String json = report(new Transport(), List.of(FIRST))
                .replaceFirst("\"" + member + "\":(?:\"[^\"]*\"|1|\\{\\})", "\"" + member + "\":" + value);
        checks(json, warnings -> {
            assertEquals(2, warnings.size());
            assertTrue(warnings.stream().allMatch(line -> line.contains("TL0015")));
        });
    }

    @Test void ac_val_18_quoted_values_preserve_escapes_and_large_unknown_members() {
        String destination = "orders.\\\"quoted";
        String json = ModuleHandshake.write("publisher", "1.0.0", List.of(FIRST), new Transport(),
                type -> destination).replace("\"formatVersion\":1", "\"future\":\"" + "a".repeat(200_000)
                        + "\",\"formatVersion\":1");
        assertEquals(destination, ModuleHandshake.read(json, "publisher").externalized().get(FIRST).destination());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "null", "broker", "destination"})
    void ac_val_16_each_mismatch_warns_once_per_module_event_across_repeated_checks(String mismatch) throws Exception {
        String json = report(new Transport(), List.of(FIRST, SECOND));
        json = switch (mismatch) {
            case "missing" -> report(new Transport(), List.of(SECOND));
            case "null" -> report(null, List.of());
            case "broker" -> json.replace("\"kafka\"", "\"amqp\"");
            default -> json.replace("\"destination\":\"" + FIRST + "\"", "\"destination\":\"other\"");
        };
        checks(json, warnings -> {
            assertEquals(mismatch.equals("null") ? 2 : 1, warnings.size());
            assertTrue(warnings.stream().allMatch(line -> line.contains("TL0078")));
            assertTrue(warnings.getFirst().contains(FIRST));
            if (!mismatch.equals("null")) { assertFalse(warnings.getFirst().contains(SECOND)); }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"unreadable", "oversized", "unknown", "module"})
    void ac_val_18_failed_reads_only_warn_tl0015(String failure) throws Exception {
        String json = report(new Transport(), List.of(FIRST, SECOND));
        json = switch (failure) {
            case "unreadable" -> "not JSON";
            case "oversized" -> " ".repeat(ModuleHandshake.MAX_BYTES + 1);
            case "unknown" -> json.replace("\"formatVersion\":1", "\"formatVersion\":2");
            default -> json.replace("\"module\":\"publisher\"", "\"module\":\"other\"");
        };
        checks(json, warnings -> {
            assertEquals(2, warnings.size()); // one TL0015 per read, never an event warning
            assertTrue(warnings.stream().allMatch(line -> line.contains("TL0015")));
            if (failure.equals("unknown")) {
                assertTrue(warnings.getFirst().contains("formatVersion 2"));
                assertTrue(warnings.getFirst().contains("reader: 1"));
            }
        });
    }

    @Test void ac_val_16_close_guard_prevents_event_warning(CapturedOutput output) throws Exception {
        var arrived = new CountDownLatch(1);
        var gate = new CountDownLatch(1);
        var server = server(report(null, List.of()), new AtomicInteger(), arrived, gate);
        try {
            runner().withBean(VersionReadiness.class).run(context -> {
                client(context, server);
                var checks = context.getBean(VersionReadiness.class);
                checks.startRemote(context.getBean(TopologyResolver.Resolution.class), Set.of("publisher"));
                assertTrue(arrived.await(2, TimeUnit.SECONDS));
                checks.onApplicationEvent(new ContextClosedEvent(context.getSourceApplicationContext()));
                gate.countDown();
                assertTrue(checks.await(Duration.ofSeconds(4)));
                assertFalse(output.getAll().contains("TL0078"));
            });
        } finally { gate.countDown(); server.stop(0); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"external", "none", "mismatch"})
    void ac_val_17_18_events_only_client_uses_remote_settings_and_auth(String mode, @TempDir Path root,
            CapturedOutput output) throws Exception {
        descriptors(root);
        var hits = new AtomicInteger();
        var server = server(report(new Transport(), mode.equals("mismatch") ? List.of() : List.of(FIRST)), hits,
                new CountDownLatch(0), new CountDownLatch(0));
        try (var loader = new Fixtures.RecordingLoader(root)) {
            var runner = new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ClientHost.class)
                    .withBean(EventTransport.class, Transport::new)
                    .withBean(org.springframework.boot.availability.ApplicationAvailability.class,
                            org.springframework.boot.availability.ApplicationAvailabilityBean::new)
                    .withPropertyValues("spring.application.name=event-listener", "spring.liquibase.enabled=false",
                            "topolith.modules.publisher.mode=" + (mode.equals("none") ? "none" : "external"),
                            "topolith.modules.listener.mode=internal",
                            "topolith.modules.publisher.remote.url=http://127.0.0.1:" + server.getAddress().getPort(),
                            "topolith.modules.publisher.remote.connect-timeout=1s",
                            "topolith.modules.publisher.remote.read-timeout=1s");
            if (!mode.equals("none")) {
                runner = runner.withBean(
                        org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer.class,
                        () -> ModuleClients.authenticate("publisher", (request, body, execution) -> {
                            request.getHeaders().set("X-Handshake-Test", "configured");
                            return execution.execute(request, body);
                        }));
            }
            runner.run(context -> {
                        assertNull(context.getStartupFailure());
                        var source = context.getSourceApplicationContext();
                        org.springframework.boot.availability.AvailabilityChangeEvent.publish(source,
                                org.springframework.boot.availability.ReadinessState.ACCEPTING_TRAFFIC);
                        source.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], source,
                                Duration.ZERO));
                        assertTrue(context.getBean(VersionReadiness.class).await(Duration.ofSeconds(5)));
                        assertEquals(mode.equals("none") ? 0 : 1, hits.get());
                        if (!mode.equals("none")) { assertEquals("configured", AUTH.get()); }
                        assertEquals(org.springframework.boot.availability.ReadinessState.ACCEPTING_TRAFFIC,
                                context.getBean(org.springframework.boot.availability.ApplicationAvailability.class)
                                        .getReadinessState());
                        assertEquals(mode.equals("mismatch") ? 1 : 0,
                                output.getAll().lines().filter(line -> line.contains("TL0078")).count());
                    });
        } finally { server.stop(0); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders.v1", "orders.v2"})
    void ac_val_16_refresh_compares_the_live_subscription_destination(String remoteDestination, @TempDir Path root,
            CapturedOutput output) throws Exception {
        descriptors(root);
        var subscribed = new ArrayList<EventTransport.Subscription>();
        var transport = new Transport() {
            @Override public String broker(String destination) {
                return destination.equals("orders.v2") ? "amqp" : "kafka";
            }
            @Override public AutoCloseable subscribe(Map<Subscription, Consumer<Envelope>> subscriptions) {
                subscribed.addAll(subscriptions.keySet());
                return super.subscribe(subscriptions);
            }
        };
        String original = ModuleHandshake.write("publisher", "1.0.0", List.of(FIRST), transport, type -> "orders.v1");
        String updated = ModuleHandshake.write("publisher", "1.0.0", List.of(FIRST), transport,
                type -> remoteDestination);
        var oldHits = new AtomicInteger();
        var newHits = new AtomicInteger();
        var oldServer = server(original, oldHits, new CountDownLatch(0), new CountDownLatch(0));
        var newServer = server(updated, newHits, new CountDownLatch(0), new CountDownLatch(0));
        String urlKey = "topolith.modules.publisher.remote.url";
        String destinationKey = "topolith.events.destinations." + FIRST;
        try (var loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ClientHost.class)
                    .withBean(EventTransport.class, () -> transport)
                    .withPropertyValues("spring.application.name=event-listener", "spring.liquibase.enabled=false",
                            "topolith.modules.publisher.mode=external", "topolith.modules.listener.mode=internal",
                            "topolith.modules.publisher.remote.connect-timeout=1s",
                            "topolith.modules.publisher.remote.read-timeout=1s", destinationKey + "=orders.v1",
                            urlKey + "=http://127.0.0.1:" + oldServer.getAddress().getPort())
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        var source = context.getSourceApplicationContext();
                        var readiness = context.getBean(VersionReadiness.class);
                        source.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], source,
                                Duration.ZERO));
                        assertTrue(readiness.await(Duration.ofSeconds(5)));
                        assertEquals(1, oldHits.get());
                        assertFalse(output.getAll().contains("TL0078"));
                        org.springframework.boot.test.util.TestPropertyValues.of(destinationKey + "=orders.v2",
                                urlKey + "=http://127.0.0.1:" + newServer.getAddress().getPort())
                                .applyTo(source.getEnvironment());
                        context.getBean(TopolithRefresh.class).apply(Set.of(destinationKey, urlKey));
                        assertTrue(readiness.await(Duration.ofSeconds(5)));
                        assertEquals(1, newHits.get());
                        assertEquals("orders.v1", context.getBean(EventTransportRuntime.class)
                                .subscriptions().getFirst().destination());
                        assertEquals(List.of("orders.v1"),
                                subscribed.stream().map(EventTransport.Subscription::destination).toList());
                        assertEquals(remoteDestination.equals("orders.v2") ? 1 : 0,
                                output.getAll().lines().filter(line -> line.contains("TL0078")).count());
                        var repeated = new ArrayList<String>();
                        ExternalVersionCheck.check(context.getBeanFactory(),
                                context.getBean(TopologyResolver.Resolution.class), repeated::add);
                        assertTrue(repeated.isEmpty());
                        assertEquals(2, newHits.get());
                    });
        } finally {
            oldServer.stop(0);
            newServer.stop(0);
        }
    }

    private static void descriptors(Path root) throws Exception {
        var publisher = ModuleDescriptor.builder("publisher").packageName("fixture.publisher")
                .apiPackages(List.of("fixture.publisher.api")).publishes(Set.of(FIRST)).apiVersion("1.0.0").build();
        var listener = ModuleDescriptor.builder("listener").packageName("fixture.listener")
                .listens(Set.of(FIRST)).apiVersion("1.0.0").build();
        for (var descriptor : List.of(publisher, listener)) {
            var file = root.resolve("META-INF/topolith/modules/" + descriptor.id() + ".properties");
            Files.createDirectories(file.getParent());
            try (var writer = Files.newBufferedWriter(file)) { Descriptors.write(descriptor, writer); }
        }
    }
}
