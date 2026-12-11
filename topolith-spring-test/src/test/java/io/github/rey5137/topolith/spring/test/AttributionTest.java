package io.github.rey5137.topolith.spring.test;

import fixture.ownershipattribution.host.CommitWork;
import fixture.ownershipattribution.ledger.LedgerCommand;
import fixture.ownershipattribution.ledger.api.LedgerWrite;
import fixture.ownershipattribution.orders.OrderCommit;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import jakarta.persistence.EntityManagerFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.event.AfterTestClassEvent;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.ServerHttpObservationFilter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ExtendWith(OutputCaptureExtension.class)
class AttributionTest {
    @Test
    void ac_arch_43_own_table_and_cross_owner_outcomes_match_in_both_modes() throws Exception {
        for (String mode : new String[] {"internal", "loopback"}) {
            run(mode, context -> {
                var ledger = context.getBean(LedgerConsumer.class).writes();
                assertThat(OrderCommit.call(ledger, 1, false)).isEqualTo(1);
                assertThrows(RuntimeException.class, () -> OrderCommit.call(ledger, 2, true));
                violation(context.getBean(CommitWork.class).failure(), "ledger", "orders", "orders");
            });
        }
    }

    @Test
    void ac_arch_41_commit_failure_and_rollback_match_in_both_modes() throws Exception {
        for (String mode : new String[] {"internal", "loopback"}) {
            run(mode, context -> {
                var work = context.getBean(CommitWork.class);
                var ledger = context.getBean(LedgerConsumer.class).writes();
                assertThat(OrderCommit.call(ledger, 1, false)).isEqualTo(1);
                assertThat(count(work, "ledger_entries")).isEqualTo(1);

                assertThrows(RuntimeException.class, () -> OrderCommit.call(ledger, 2, true));
                var message = violation(work.failure(), "ledger", "orders", "orders");
                assertThat(message).contains("insert into orders", "CommitHandler.");
                assertThat(work.atCommit().staged()).isTrue();
                assertThat(work.atCommit().observation())
                        .isEqualTo(mode.equals("internal") ? "topolith.module.call" : "http.server.requests");
                assertThat(count(work, "orders")).isZero();
                assertThat(count(work, "ledger_entries")).isEqualTo(1);
            });
        }
    }

    @Test
    void ac_arch_42_ac_arch_50_route_beats_transaction_at_commit_under_context_and_servlet_paths() throws Exception {
        run("loopback", context -> {
            var work = context.getBean(CommitWork.class);
            assertThrows(RuntimeException.class, () -> context.getBean(LedgerConsumer.class).writes().routed(3));
            violation(work.failure(), "ledger", "orders", "orders");
            assertThat(work.atCommit()).isEqualTo(new CommitWork.AtCommit("http.server.requests",
                    OrderCommit.class.getName() + ".store", "/app", "/api", false, false));
            assertThat(count(work, "orders")).isZero();
        });
    }

    @Test
    void ac_arch_50_observation_beats_route_and_opener_beats_frame() throws Exception {
        run("loopback", context -> {
            var work = context.getBean(CommitWork.class);
            var ledger = context.getBean(CommitWork.LedgerTransaction.class);
            assertThrows(RuntimeException.class, () -> context.getBean(LedgerConsumer.class).writes().observed(4));
            violation(work.failure(), "orders", "ledger_entries", "ledger");
            assertThat(work.atCommit()).isEqualTo(new CommitWork.AtCommit("topolith.module.call",
                    LedgerCommand.class.getName() + ".store", "/app", "/api", false, false));
            assertThat(count(work, "ledger_entries")).isZero();

            var rejected = assertThrows(TopolithException.class, ledger::readThroughOrders);
            assertThat(violation(rejected, "ledger", "orders", "orders")).contains("LedgerCommand.readThroughOrders");
            rejected = assertThrows(TopolithException.class, ledger::readLedgerThroughOrders);
            assertThat(violation(rejected, "orders", "ledger_entries", "ledger")).contains("OrderCommit.read");
        });
    }

    @Test
    void ac_arch_55_host_executor_uses_the_jdk_proxied_transaction_opener_at_commit() throws Exception {
        run("internal", context -> {
            var work = context.getBean(CommitWork.class);
            var ledger = context.getBean(CommitWork.LedgerTransaction.class);
            assertThat(AopUtils.isJdkDynamicProxy(ledger)).isTrue();
            try (var executor = Executors.newSingleThreadExecutor()) {
                var result = executor.submit(() -> ledger.store(5, true));
                var rejected = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
                violation(rejected, "ledger", "orders", "orders");
            }
            assertThat(work.atCommit()).isEqualTo(new CommitWork.AtCommit(null,
                    LedgerCommand.class.getName() + ".store", null, null, false, true));
            assertThat(count(work, "orders")).isZero();
            assertThat(count(work, "ledger_entries")).isZero();
        });
    }

    @Test
    void ac_arch_56_ac_arch_59_host_handler_under_module_prefix_is_counted_as_unattributed(CapturedOutput output)
            throws Exception {
        run("loopback", context -> {
            int port = ((AnnotationConfigServletWebServerApplicationContext) context.getSourceApplicationContext())
                    .getWebServer().getPort();
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
                var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/app/api/ledger/host"))
                        .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody()).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.body()).isEqualTo("1");
            }

            var work = context.getBean(CommitWork.class);
            assertThrows(RuntimeException.class, () -> context.getBean(LedgerConsumer.class).writes().routed(7));
            violation(work.failure(), "ledger", "orders", "orders");
            assertThat(count(work, "orders")).isEqualTo(1);

            var testContext = new TestContextManager(AttributionTest.class).getTestContext();
            context.publishEvent(new AfterTestClassEvent(testContext));
            assertThat(output).contains("Unattributed", "insert into orders values (6)");
        });
    }

    @Test
    void ac_arch_59_plain_module_handler_leaves_attribution_to_the_transaction_opener() throws Exception {
        run("loopback", context -> {
            int port = ((AnnotationConfigServletWebServerApplicationContext) context.getSourceApplicationContext())
                    .getWebServer().getPort();
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
                var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/app/api/ledger/plain"))
                        .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody()).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.body()).isEqualTo("1");
            }
            assertThat(count(context.getBean(CommitWork.class), "orders")).isEqualTo(1);
        });
    }

    private static void run(String mode, ContextConsumer<AssertableWebApplicationContext> check) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-attribution/")) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(fixtures).withUserConfiguration(WebHost.class)
                    .withInitializer(DataOwnership::install)
                    .withPropertyValues("server.port=0", "server.servlet.context-path=/app",
                            "spring.mvc.servlet.path=/api", "spring.flyway.enabled=false",
                            "spring.liquibase.enabled=false", "spring.aop.proxy-target-class=false",
                            "topolith.modules.orders.mode=internal",
                            "topolith.modules.ledger.mode=" + mode, "spring.http.clients.connect-timeout=2s",
                            "spring.http.clients.read-timeout=5s")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        check.accept(context);
                    });
        }
    }

    private static String violation(Throwable failure, String module, String table, String owner) {
        assertThat(failure).isNotNull();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TopolithException violation) {
                assertThat(violation.code()).isEqualTo(TopolithCode.TL0100);
                assertThat(violation).hasMessageContaining("Module '" + module + "'")
                        .hasMessageContaining("table 'public." + table + "'")
                        .hasMessageContaining("owned by '" + owner + "'");
                return violation.getMessage();
            }
        }
        throw new AssertionError("Expected a TL0100 in the failure chain", failure);
    }

    private static long count(CommitWork work, String table) {
        return new JdbcTemplate(work.source()).queryForObject("select count(*) from " + table, Long.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    static class WebHost {
        @Bean(destroyMethod = "shutdown")
        EmbeddedDatabase dataSource() {
            return new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2)
                    .setName(UUID.randomUUID() + ";DATABASE_TO_LOWER=TRUE").build();
        }

        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setManagedTypes(PersistenceManagedTypes.of(
                    OrderCommit.PendingOrder.class.getName(), LedgerCommand.Entry.class.getName()));
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return factory;
        }

        @Bean JpaTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }

        @Bean ObservationRegistry observationRegistry() {
            var registry = ObservationRegistry.create();
            registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
                @Override public boolean supportsContext(Observation.Context context) { return true; }
            });
            return registry;
        }

        @Bean FilterRegistrationBean<ServerHttpObservationFilter> httpObservations(ObservationRegistry registry) {
            return new FilterRegistrationBean<>(new ServerHttpObservationFilter(registry));
        }

        @Bean CommitWork commitWork(EntityManagerFactory factory, DataSource source, ObservationRegistry registry) {
            return new CommitWork(factory, source, registry);
        }

        @Bean LedgerConsumer ledgerConsumer(LedgerWrite writes) { return new LedgerConsumer(writes); }
        @Bean HostEndpoint hostEndpoint(DataSource source) { return new HostEndpoint(source); }
    }

    record LedgerConsumer(LedgerWrite writes) { }

    @RestController
    static class HostEndpoint {
        private final JdbcTemplate jdbc;

        HostEndpoint(DataSource source) {
            jdbc = new JdbcTemplate(source);
        }

        @PostMapping("/ledger/host")
        int host() {
            return jdbc.update("insert into orders values (6)");
        }
    }
}
