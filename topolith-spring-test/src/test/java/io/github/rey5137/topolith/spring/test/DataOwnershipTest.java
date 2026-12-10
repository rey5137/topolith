package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import fixture.dataownership.orders.OrderMapping;
import fixture.dataownership.orders.StartupUpdate;
import fixture.dataownership.orders.OrderQueries;
import fixture.dataownership.payment.PaymentMigrations;
import fixture.dataownership.payment.PaymentQueries;
import fixture.dataownership.payment.api.PaymentQuery;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.ModuleMigrationDataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.event.AfterTestClassEvent;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ExtendWith(OutputCaptureExtension.class)
class DataOwnershipTest {
    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_arch_39_jdbc_template_cross_owner_checks_provider(String mode) throws Exception {
        contract(mode, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_arch_40_native_query_cross_owner_checks_provider(String mode) throws Exception {
        contract(mode, true);
    }

    private static void contract(String mode, boolean nativeQuery) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-contracts/")) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(fixtures).withUserConfiguration(WebHost.class)
                    .withInitializer(DataOwnership::install)
                    .withPropertyValues("server.port=0", "spring.flyway.enabled=false",
                            "spring.liquibase.enabled=false",
                            "topolith.modules.orders.mode=internal", "topolith.modules.payment.mode=" + mode,
                            "spring.http.clients.connect-timeout=2s", "spring.http.clients.read-timeout=2s")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var consumer = context.getBean(PaymentConsumer.class).query();
                        var provider = context.getBeansOfType(PaymentQueries.class).values().iterator().next();
                        assertThrows(RuntimeException.class, () -> {
                            if (nativeQuery) consumer.nativeQuery();
                            else consumer.jdbc();
                        });
                        assertViolation(provider.rejected(), "payment", "public.orders", "orders", "dataSource",
                                PaymentQueries.SQL, "PaymentQueries." + (nativeQuery ? "nativeQuery" : "jdbc"));
                    });
        }
    }

    @Test
    void ac_arch_44_warn_logs_and_passes(CapturedOutput output) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).withPropertyValues("topolith.test.data-ownership=warn").run(context -> {
                assertThat(context).hasNotFailed();
                var source = context.getBean(DataSource.class);
                new JdbcTemplate(source).execute(
                        "create table if not exists payments (id bigint primary key)");
                OrderQueries.execute(source, "insert into payments values (1)");
                assertThat(PaymentQueries.count(source, "payments")).isEqualTo(1);
                assertThat(output.getAll()).contains("TL0100", "orders", "public.payments", "payment",
                        "OrderQueries.execute", "insert into payments values (1)");
            });
        }
    }

    @Test
    void ac_arch_45_off_installs_neither_wrapper_nor_listener() {
        runner().withPropertyValues("topolith.test.data-ownership=off").run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(DataOwnership.class);
            assertThat(context.getBean(DataSource.class)).isExactlyInstanceOf(JdbcDataSource.class);
        });
    }

    @Test
    void ac_arch_46_vendor_sql_passes_by_default_and_fails_only_under_strict_fail(CapturedOutput output) {
        for (String mode : List.of("fail", "warn")) {
            for (String unparsed : List.of("pass", "fail")) {
                int logStart = output.getAll().length();
                runner().withPropertyValues("topolith.test.data-ownership=" + mode,
                        "topolith.test.data-ownership.unparsed=" + unparsed).run(context -> {
                            assertThat(context).hasNotFailed();
                            var source = context.getBean(DataSource.class);
                            if (mode.equals("fail") && unparsed.equals("fail")) {
                                var failure = assertThrows(TopolithException.class,
                                        () -> OrderQueries.execute(source, "CHECKPOINT SYNC"));
                                assertThat(failure.code()).isEqualTo(TopolithCode.TL0101);
                            } else {
                                OrderQueries.execute(source, "CHECKPOINT SYNC");
                            }
                            summary(context.getBean(DataOwnership.class));
                            assertThat(output.getAll().substring(logStart)).contains("Unparsed SQL statements (1)",
                                    "DataSource 'dataSource': CHECKPOINT SYNC=1");
                        });
            }
        }
    }

    @Test
    void ac_arch_39_rejected_batch_executes_no_entries_and_can_retry() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).run(context -> {
                assertThat(context).hasNotFailed();
                var source = context.getBean(DataSource.class);
                sql(source, "create table payments (id bigint)", "create table host_batch (id bigint)");
                try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                    var failure = assertThrows(TopolithException.class, () -> OrderQueries.largeBatch(statement,
                            "insert into host_batch values (1)", "insert into payments values (1)"));
                    assertViolation(failure, "orders", "public.payments", "payment", "dataSource",
                            "insert into payments values (1)", "OrderQueries.largeBatch");
                    assertThat(count(source, "host_batch")).isZero();
                    assertThat(count(source, "payments")).isZero();
                    assertThat(OrderQueries.largeBatch(statement, "insert into host_batch values (2)"))
                            .containsExactly(1);
                    assertThat(count(source, "host_batch")).isEqualTo(1);
                }
            });
        }
    }

    @Test
    void ac_arch_49_parsed_sql_uses_live_default_schema_and_keeps_quoted_names() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).run(context -> {
                assertThat(context).hasNotFailed();
                var source = context.getBean(DataSource.class);
                sql(source, "create table payments (id bigint)", "create table \"Payments\" (id bigint)",
                        "create schema alternate", "create table alternate.payments (id bigint)");
                try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                    OrderQueries.execute(statement, "insert into \"Payments\" values (1)");
                    OrderQueries.execute(statement, "set schema alternate");
                    OrderQueries.execute(statement, "insert into payments values (1)");
                    String crossOwner = "with q as (select id from public.payments) select * from q";
                    var failure = assertThrows(TopolithException.class,
                            () -> OrderQueries.execute(statement, crossOwner));
                    assertViolation(failure, "orders", "public.payments", "payment", "dataSource",
                            crossOwner, "OrderQueries.execute");
                }
            });
        }
    }

    @Test
    void ac_arch_47_production_context_does_not_wrap() {
        new ApplicationContextRunner().withUserConfiguration(ProductionHost.class)
                .withPropertyValues("topolith.test.data-ownership=fail").run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(Topology.class)
                            .doesNotHaveBean(DataOwnership.class);
                    var source = context.getBean(DataSource.class);
                    assertThat(source).isExactlyInstanceOf(JdbcDataSource.class);
                    try (var connection = source.getConnection()) {
                        assertThat(connection.getClass().getPackageName()).isEqualTo("org.h2.jdbc");
                    }
                });
    }

    @Test
    void ac_arch_47_spring_test_context_wraps_and_publishes_summary(CapturedOutput output) throws Exception {
        var manager = new TestContextManager(TestHost.class);
        manager.beforeTestClass();
        try {
            var context = manager.getTestContext().getApplicationContext();
            var source = context.getBean(DataSource.class);
            assertThat(source).isInstanceOf(OwnershipDataSource.class);
            try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                statement.addBatch("CHECKPOINT SYNC");
                statement.addBatch("CHECKPOINT SYNC");
                assertThat(statement.executeBatch()).hasSize(2);
                try (var prepared = connection.prepareStatement("create table if not exists host_batch (id int)")) {
                    prepared.addBatch();
                    prepared.addBatch();
                    assertThat(prepared.executeLargeBatch()).hasSize(2);
                }
            }
        } finally {
            manager.afterTestClass();
        }
        assertThat(output.getAll()).contains("Unparsed SQL statements (2)", "CHECKPOINT SYNC=2",
                "Unattributed SQL statements (4)", "create table if not exists host_batch (id int)=2");
    }

    @Test
    void ac_arch_48_none_module_does_not_contribute_claims_or_attribution(CapturedOutput output) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(Mappings.class)
                    .withPropertyValues("payment.mode=none").run(context -> {
                        assertThat(context).hasNotFailed();
                        var source = context.getBean(DataSource.class);
                        OrderQueries.execute(source, "create table payments (id bigint primary key)");
                        OrderQueries.execute(source, "insert into payments values (1)");
                        assertThat(PaymentQueries.count(source, "payments")).isEqualTo(1);
                        assertThat(PaymentQueries.count(source, "orders")).isZero();
                        summary(context.getBean(DataOwnership.class));
                        assertThat(output).contains("Unattributed SQL statements (2)",
                                "select count(*) from payments=1", "select count(*) from orders=1");
                    });
        }
    }

    @Test
    void ac_arch_54_same_data_source_conflict_fails_startup_naming_both_claims() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-multi/")) {
            runner().withUserConfiguration(Mappings.class).withClassLoader(fixtures).run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).isInstanceOf(TopolithException.class);
                var failure = (TopolithException) context.getStartupFailure();
                assertThat(failure.code()).isEqualTo(TopolithCode.TL0102);
                assertThat(failure.getMessage()).contains("public.orders", "dataSource", "'orders'", "'payment'",
                        OrderMapping.class.getName(), "V1__orders.sql");
            });
        }
    }

    @Test
    void ac_arch_54_same_table_in_two_data_sources_resolves_only_against_its_bean() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-multi/")) {
            runner().withUserConfiguration(Mappings.class, SeparatePayments.class).withClassLoader(fixtures)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var orders = context.getBean("dataSource", DataSource.class);
                        var payment = context.getBean("second", DataSource.class);
                        assertThat(PaymentQueries.count(payment, "orders")).isZero();
                        var violation = assertThrows(TopolithException.class,
                                () -> PaymentQueries.count(orders, "orders"));
                        assertViolation(violation, "payment", "public.orders", "orders", "dataSource",
                                "select count(*) from orders", "PaymentQueries.count");
                        var opposite = assertThrows(TopolithException.class,
                                () -> OrderQueries.execute(payment, "insert into orders values (1)"));
                        assertViolation(opposite, "orders", "public.orders", "payment", "second",
                                "insert into orders values (1)", "OrderQueries.execute");
                        assertThat(PaymentQueries.count(payment, "orders")).isZero();
                    });
        }
    }

    @Test
    void ac_arch_39_concrete_pool_injection_still_intercepts_sql() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            new ApplicationContextRunner().withUserConfiguration(PoolHost.class)
                    .withClassLoader(fixtures).withInitializer(DataOwnership::install).run(context -> {
                        assertThat(context).hasNotFailed();
                        var pool = context.getBean(PoolConsumer.class).pool();
                        assertThat(pool).isSameAs(context.getBean(HikariDataSource.class));
                        sql(pool, "create table if not exists payments (id bigint)");
                        var violation = assertThrows(TopolithException.class,
                                () -> OrderQueries.execute(pool, "select id from payments"));
                        assertViolation(violation, "orders", "public.payments", "payment", "pool",
                                "select id from payments", "OrderQueries.execute");
                    });
        }
    }

    @Test
    void ac_arch_56_sql_from_initialization_callbacks_is_counted_and_named(CapturedOutput output) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.SharedFlyway.class)
                    .withUserConfiguration(StartupHost.class).run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(count(context.getBean(DataSource.class), "payments")).isEqualTo(1);
                        summary(context.getBean(DataOwnership.class));
                        assertThat(output.getAll()).contains("Pre-activation SQL statements",
                                "DataSource 'dataSource': insert into payments values (7)=1");
                    });
        }
    }

    @Test
    void ac_arch_54_own_flyway_uses_the_pool_it_selected_from_two_module_pools() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.OwnFlyway.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var second = context.getBean("secondPayment", DataSource.class);
                        var first = context.getBean("firstPayment", DataSource.class);
                        sql(first, "create table payments (id bigint)");
                        OrderQueries.execute(first, "select id from payments");
                        var violation = assertThrows(TopolithException.class,
                                () -> OrderQueries.execute(second, "select id from payments"));
                        assertViolation(violation, "orders", "public.payments", "payment", "secondPayment",
                                "select id from payments", "OrderQueries.execute");
                    });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "none"})
    void ac_arch_48_ac_arch_54_initializer_owned_flyway_uses_the_second_pool(String mode) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).withPropertyValues("payment.mode=" + mode)
                    .withUserConfiguration(PaymentMigrations.InitializerFlyway.class).run(context -> {
                        assertThat(context).hasNotFailed();
                        var first = context.getBean("firstPayment", DataSource.class);
                        var second = context.getBean("secondPayment", DataSource.class);
                        sql(first, "create table payments (id bigint)");
                        OrderQueries.execute(first, "select id from payments");
                        if ("none".equals(mode)) {
                            OrderQueries.execute(second, "select id from payments");
                        } else {
                            var violation = assertThrows(TopolithException.class,
                                    () -> OrderQueries.execute(second, "select id from payments"));
                            assertViolation(violation, "orders", "public.payments", "payment", "secondPayment",
                                    "select id from payments", "OrderQueries.execute");
                        }
                    });
        }
    }

    @Test
    void ac_arch_54_discovery_leaves_an_unreferenced_lazy_initializer_unmigrated() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.LazyInitializerFlyway.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context.getBeanFactory().containsSingleton("paymentInitializer")).isFalse();
                        var second = context.getBean("secondPayment", DataSource.class);
                        try (var connection = second.getConnection();
                                var tables = connection.getMetaData().getTables(null, null, "payments", null)) {
                            assertThat(tables.next()).isFalse();
                        }
                    });
        }
    }

    @Test
    void ac_arch_54_unreadable_initializer_is_counted_and_named_without_failing_startup(CapturedOutput output)
            throws Exception {
        withoutRunnerField(FlywayMigrationInitializer.class, () -> {
            try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
                runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.InitializerFlyway.class)
                        .run(context -> {
                            assertThat(context).hasNotFailed();
                            sql(context.getBean("secondPayment", DataSource.class), "select id from payments");
                            summary(context.getBean(DataOwnership.class));
                            assertThat(output.getAll()).contains("Unreadable migration runners (1)",
                                    "Runner 'paymentInitializer'", "FlywayMigrationInitializer.flyway");
                        });
            }
        });
    }

    @Test
    void ac_arch_49_unreadable_liquibase_parameters_use_defaults_without_failing_startup(CapturedOutput output)
            throws Exception {
        withoutRunnerField(SpringLiquibase.class, () -> {
            try (var fixtures = FixtureLoader.create("ownership-liquibase/")) {
                runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.Liquibase.class)
                        .withPropertyValues("payment.changelog=classpath:db/modules/payment/parameters.xml")
                        .run(context -> {
                            assertThat(context).hasNotFailed();
                            summary(context.getBean(DataOwnership.class));
                            assertThat(output.getAll()).contains("Unreadable migration runners (1)",
                                    "Runner 'paymentLiquibase'", "SpringLiquibase.parameters",
                                    "Unresolved migration table names (1)", "${paymentsTable}");
                        });
            }
        });
    }

    private static void withoutRunnerField(Class<?> runner, ThrowingRunnable test) throws Exception {
        var original = MigrationOwnership.fields;
        MigrationOwnership.fields = (type, name) -> type == runner ? null : original.apply(type, name);
        try {
            test.run();
        } finally {
            MigrationOwnership.fields = original;
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    void ac_arch_54_named_delegating_data_source_uses_only_its_own_identity() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures)
                    .withUserConfiguration(PaymentMigrations.SharedFlyway.class, ReportingSource.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var reporting = context.getBean("reportingDataSource", DataSource.class);
                        OrderQueries.execute(reporting, "select id from payments");
                        var violation = assertThrows(TopolithException.class,
                                () -> OrderQueries.execute(context.getBean(DataSource.class),
                                        "select id from payments"));
                        assertViolation(violation, "orders", "public.payments", "payment", "dataSource",
                                "select id from payments", "OrderQueries.execute");
                    });
        }
    }

    @Test
    void ac_arch_54_transaction_aware_proxy_uses_only_its_own_identity() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures)
                    .withUserConfiguration(PaymentMigrations.SharedFlyway.class, TransactionAwareReporting.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var reporting = context.getBean("reportingDataSource", DataSource.class);
                        OrderQueries.execute(reporting, "select id from payments");
                        try (var connection = reporting.getConnection()) {
                            assertThat(Proxy.isProxyClass(connection.getClass())).isTrue();
                            try (var statement = connection.createStatement()) {
                                assertThat(statement.getConnection()).isSameAs(connection);
                            }
                        }
                    });
        }
    }

    @Test
    void ac_arch_49_flyway_claims_the_schema_in_which_it_created_the_table() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.SharedFlyway.class)
                    .withPropertyValues("payment.schema=billing").run(context -> {
                        assertThat(context).hasNotFailed();
                        var source = context.getBean(DataSource.class);
                        sql(source, "create table public.payments (id bigint)");
                        OrderQueries.execute(source, "select id from public.payments");
                        var violation = assertThrows(TopolithException.class,
                                () -> OrderQueries.execute(source, "select id from billing.payments"));
                        assertViolation(violation, "orders", "billing.payments", "payment", "dataSource",
                                "select id from billing.payments", "OrderQueries.execute");
                    });
        }
    }

    @Test
    void ac_arch_54_liquibase_claims_follow_the_master_and_ignore_unused_changelogs() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-liquibase/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(Mappings.class, PaymentMigrations.Liquibase.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var source = context.getBean(DataSource.class);
                        OrderQueries.execute(source, "select id from orders");
                        var violation = assertThrows(TopolithException.class,
                                () -> OrderQueries.execute(source, "select id from payments"));
                        assertViolation(violation, "orders", "public.payments", "payment", "dataSource",
                                "select id from payments", "OrderQueries.execute");
                    });
        }
    }

    @Test
    void ac_arch_49_liquibase_claims_use_the_included_resource_directory() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-liquibase/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.Liquibase.class)
                    .withPropertyValues("payment.changelog=classpath:db/changelog/payment.xml").run(context -> {
                        assertThat(context).hasNotFailed();
                        var source = context.getBean(DataSource.class);
                        OrderQueries.execute(source, "select id from host_jobs");
                        assertPaymentClaim(source);
                    });
        }
    }

    @Test
    void ac_arch_49_liquibase_uses_the_runners_changelog_parameters() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-liquibase/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.Liquibase.class)
                    .withPropertyValues("payment.changelog=classpath:db/modules/payment/parameters.xml")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertPaymentClaim(context.getBean(DataSource.class));
                    });
        }
    }

    @Test
    void ac_arch_49_flyway_uses_the_runners_placeholder_settings() throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-flyway-parameters/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.PlaceholderFlyway.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertPaymentClaim(context.getBean(DataSource.class));
                    });
        }
    }

    @Test
    void ac_arch_49_unresolved_migration_table_placeholders_are_counted_and_named(CapturedOutput output)
            throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-flyway-literal/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.LiteralFlyway.class)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        OrderQueries.execute(context.getBean(DataSource.class), "select id from \"${missingTable}\"");
                        summary(context.getBean(DataOwnership.class));
                        assertThat(output.getAll()).contains("Unresolved migration table names (1)",
                                "DataSource 'dataSource':", "V1__payments.sql", "${missingTable}");
                    });
        }
    }

    @Test
    void ac_arch_49_unresolved_liquibase_parameters_are_counted_and_named(CapturedOutput output) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-liquibase/")) {
            runner().withClassLoader(fixtures).withUserConfiguration(PaymentMigrations.Liquibase.class)
                    .withPropertyValues("payment.changelog=classpath:db/modules/payment/unresolved.xml")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        OrderQueries.execute(context.getBean(DataSource.class),
                                "select count(*) from \"${MISSINGTABLE}\"");
                        summary(context.getBean(DataOwnership.class));
                        assertThat(output.getAll()).contains("Unresolved migration table names (1)",
                                "DataSource 'dataSource':", "unresolved.xml", "${missingTable}");
                    });
        }
    }

    private static void assertPaymentClaim(DataSource source) {
        var violation = assertThrows(TopolithException.class,
                () -> OrderQueries.execute(source, "select id from payments"));
        assertViolation(violation, "orders", "public.payments", "payment", "dataSource",
                "select id from payments", "OrderQueries.execute");
    }

    @Test
    void ac_arch_49_entity_manager_can_use_a_non_bean_delegating_data_source() {
        runner().withUserConfiguration(DelegatingMappings.class).run(context -> {
            assertThat(context).hasNotFailed();
            var source = context.getBean(DataSource.class);
            var violation = assertThrows(TopolithException.class,
                    () -> PaymentQueries.count(source, "orders"));
            assertViolation(violation, "payment", "public.orders", "orders", "dataSource",
                    "select count(*) from orders", "PaymentQueries.count");
        });
    }

    private static void assertViolation(TopolithException failure, String module, String table, String owner,
            String source, String sql, String frame) {
        assertThat(failure).isNotNull();
        assertThat(failure.code()).isEqualTo(TopolithCode.TL0100);
        assertThat(failure.getMessage()).contains("Module '" + module + "'", "table '" + table + "'",
                "owned by '" + owner + "'", "DataSource '" + source + "'", sql, frame);
    }

    private static void sql(DataSource source, String... statements) {
        var jdbc = new JdbcTemplate(source);
        for (String statement : statements) jdbc.execute(statement);
    }

    private static long count(DataSource source, String table) {
        return new JdbcTemplate(source).queryForObject("select count(*) from " + table, Long.class);
    }

    private static void summary(DataOwnership ownership) {
        ownership.onApplicationEvent(new AfterTestClassEvent(new TestContextManager(TestHost.class).getTestContext()));
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(PlainHost.class)
                .withInitializer(DataOwnership::install);
    }

    private static JdbcDataSource database() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        return source;
    }

    @Configuration(proxyBeanMethods = false)
    static class PlainHost {
        @Bean DataSource dataSource() { return database(); }

        @Bean Topology topology(org.springframework.core.env.Environment environment) {
            var modules = List.of("orders", "payment").stream().map(id -> ModuleDescriptor.builder(id)
                    .packageName("fixture.dataownership." + id)
                    .apiPackages(List.of("fixture.dataownership." + id + ".api"))
                    .apiVersion("1.0.0").source(id + ".properties").build()).toList();
            return Topology.resolve(modules, List.of(),
                    Map.of("orders", "internal", "payment", environment.getProperty("payment.mode", "internal")), null);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Mappings {
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(@Qualifier("dataSource") DataSource source) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setManagedTypes(PersistenceManagedTypes.of(OrderMapping.class.getName()));
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return factory;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class ProductionHost {
        @Bean DataSource dataSource() { return database(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class PoolHost {
        @Bean HikariDataSource pool() {
            var pool = new HikariDataSource();
            pool.setJdbcUrl(database().getURL());
            return pool;
        }

        @Bean PoolConsumer poolConsumer(HikariDataSource pool) { return new PoolConsumer(pool); }

        @Bean Topology topology(org.springframework.core.env.Environment environment) {
            return new PlainHost().topology(environment);
        }
    }

    record PoolConsumer(HikariDataSource pool) { }

    @Configuration(proxyBeanMethods = false)
    static class StartupHost {
        @Bean
        @org.springframework.context.annotation.DependsOn("sharedFlyway")
        StartupUpdate startupUpdate(DataSource source) { return new StartupUpdate(source); }
    }

    @Configuration(proxyBeanMethods = false)
    static class DelegatingMappings {
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            return new Mappings().entityManagerFactory(new LazyConnectionDataSourceProxy(
                    new LazyConnectionDataSourceProxy(source)));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ReportingSource {
        @Bean(defaultCandidate = false)
        DelegatingDataSource reportingDataSource(DataSource source) {
            return new DelegatingDataSource(source);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TransactionAwareReporting {
        @Bean(defaultCandidate = false)
        TransactionAwareDataSourceProxy reportingDataSource(DataSource source) {
            return new TransactionAwareDataSourceProxy(source);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SeparatePayments {
        @Bean DataSource second() throws SQLException {
            var source = database();
            try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                statement.execute("create table orders (id bigint primary key)");
            }
            return source;
        }

        @Bean ModuleMigrationDataSource paymentMigrations(@Qualifier("second") DataSource second) {
            return new ModuleMigrationDataSource() {
                @Override public String moduleId() { return "payment"; }
                @Override public DataSource dataSource() { return second; }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @org.springframework.context.annotation.Import(Mappings.class)
    static class WebHost {
        @Bean DataSource dataSource() { return database(); }
        @Bean PaymentConsumer paymentConsumer(PaymentQuery query) { return new PaymentConsumer(query); }
    }

    record PaymentConsumer(PaymentQuery query) { }

    @SpringJUnitConfig(PlainHost.class)
    @DirtiesContext
    static class TestHost { }
}
