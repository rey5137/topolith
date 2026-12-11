package io.github.rey5137.topolith.spring.test;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import com.tngtech.archunit.ArchConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import fixture.dataownership.orders.OrderMapping;
import fixture.dataownership.orders.StartupUpdate;
import fixture.dataownership.orders.OrderQueries;
import fixture.dataownership.payment.PaymentMigrations;
import fixture.dataownership.payment.PaymentQueries;
import fixture.dataownership.payment.api.PaymentQuery;
import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.BoundaryBaseline.TablePair;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.internal.RecordingFiles;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.core.internal.TableOwnership.Identity;
import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import io.github.rey5137.topolith.core.internal.TableOwnership.Naming;
import io.github.rey5137.topolith.spring.boot.internal.ModuleMigrationDataSource;
import io.micrometer.observation.ObservationRegistry;
import liquibase.integration.spring.SpringLiquibase;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.launcher.core.LauncherFactory;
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
import org.springframework.context.annotation.Import;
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
            contractRunner(fixtures, mode).run(context -> {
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

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_arch_43_ac_arch_49_migration_only_unicode_ownership_matches_in_both_modes(String mode,
            @TempDir Path root) throws Exception {
        migration(root, "orders", "V1__cafe.sql", "create table café (id int);");
        migration(root, "payment", "V1__creme.sql", "create table crème (id int);");
        try (var fixtures = FixtureLoader.create("ownership-contracts/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures)) {
            contractRunner(loader, mode).run(context -> {
                assertThat(context).hasNotFailed();
                sql(context.getBean(DataSource.class), "insert into crème values (1)");
                var consumer = context.getBean(PaymentConsumer.class).query();
                var provider = context.getBeansOfType(PaymentQueries.class).values().iterator().next();
                assertThat(consumer.unicode(true)).isEqualTo(1);
                assertThrows(RuntimeException.class, () -> consumer.unicode(false));
                assertViolation(provider.rejected(), "payment", "public.café", "orders", "dataSource",
                        PaymentQueries.UNICODE_SQL, "PaymentQueries.unicode");
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_arch_57_partial_run_reports_a_stale_pair_and_preserves_it(String mode, @TempDir Path root,
            CapturedOutput output) throws Exception {
        Path baseline = baseline(root, "payment", """
                table payment -> dataSource:public.orders
                table payment -> dataSource:public.unused
                table-frozen
                """);
        String original = Files.readString(baseline);
        try (var fixtures = FixtureLoader.create("ownership-contracts/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures)) {
            contractRunner(loader, mode).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(PaymentConsumer.class).query().jdbc()).isZero();
                summary(context.getBean(DataOwnership.class));
                assertThat(output).contains(
                        "Stale table baseline pairs (1): [table payment -> dataSource:public.unused]");
                assertThat(Files.readString(baseline)).isEqualTo(original);
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_arch_51_a_different_pair_does_not_pass(String mode, @TempDir Path root) throws Exception {
        baseline(root, "payment", """
                table payment -> dataSource:public.unused
                table payment -> other:public.orders
                table-frozen
                """);
        try (var fixtures = FixtureLoader.create("ownership-contracts/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures)) {
            contractRunner(loader, mode).run(context -> {
                assertThat(context).hasNotFailed();
                var provider = context.getBeansOfType(PaymentQueries.class).values().iterator().next();
                assertThrows(RuntimeException.class, () -> context.getBean(PaymentConsumer.class).query().jdbc());
                assertViolation(provider.rejected(), "payment", "public.orders", "orders", "dataSource",
                        PaymentQueries.SQL, "PaymentQueries.jdbc");
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"second", "dataSource"})
    void ac_arch_58_a_multi_source_hit_matches_only_its_own_qualified_pair(String bean, @TempDir Path root)
            throws Exception {
        baseline(root, "payment", "table payment -> " + bean + ":public.orders\ntable-frozen\n");
        try (var fixtures = FixtureLoader.create("ownership-multi/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures)) {
            runner().withUserConfiguration(Mappings.class, SeparatePayments.class).withClassLoader(loader)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var orders = context.getBean("dataSource", DataSource.class);
                        if (bean.equals("dataSource")) {
                            assertThat(PaymentQueries.count(orders, "orders")).isZero();
                        } else {
                            assertViolation(assertThrows(TopolithException.class,
                                            () -> PaymentQueries.count(orders, "orders")),
                                    "payment", "public.orders", "orders", "dataSource",
                                    "select count(*) from orders", "PaymentQueries.count");
                        }
                    });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_arch_58_freeze_matches_the_same_bean_across_contexts(boolean freezeWithSeveral, @TempDir Path root)
            throws Exception {
        Path file = baseline(root, "payment", "");
        migration(root, "orders", "V1__orders.sql", "create table orders (id int);");
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            try (var launcher = LauncherFactory.openSession()) {
                namedDataSourceRunner(loader, "ordersDb", freezeWithSeveral)
                        .withPropertyValues("topolith.test.data-ownership=warn",
                                "topolith.test.data-ownership.freeze=true")
                        .run(context -> {
                            assertThat(context).hasNotFailed();
                            var source = context.getBean("ordersDb", DataSource.class);
                            sql(source, "create table orders (id int)");
                            assertThat(PaymentQueries.count(source, "orders")).isZero();
                        });
            }
            assertThat(Files.readString(file)).contains("table payment -> ordersDb:public.orders\ntable-frozen\n");
            namedDataSourceRunner(loader, "ordersDb", !freezeWithSeveral).run(context -> {
                assertThat(context).hasNotFailed();
                var source = context.getBean("ordersDb", DataSource.class);
                sql(source, "create table orders (id int)");
                assertThat(PaymentQueries.count(source, "orders")).isZero();
            });
            namedDataSourceRunner(loader, "billingDb", false).run(context -> {
                assertThat(context).hasNotFailed();
                var source = context.getBean("billingDb", DataSource.class);
                sql(source, "create table orders (id int)");
                assertViolation(assertThrows(TopolithException.class, () -> PaymentQueries.count(source, "orders")),
                        "payment", "public.orders", "orders", "billingDb",
                        "select count(*) from orders", "PaymentQueries.count");
            });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_arch_53_a_beanless_line_fails_startup_and_correction_keeps_the_marker(boolean several, @TempDir Path root)
            throws Exception {
        String qualified = "table payment -> ordersDb:public.orders\n";
        String beanless = "table payment -> public.other";
        String marker = "table-frozen\n";
        Path file = baseline(root, "payment", qualified + beanless + "\n" + marker);
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            namedDataSourceRunner(loader, "ordersDb", several).run(context -> {
                assertThat(context).hasFailed();
                var failure = context.getStartupFailure();
                assertThat(failure).isInstanceOf(TopolithException.class)
                        .hasMessageContaining(file.getFileName().toString()).hasMessageContaining(beanless);
                assertThat(((TopolithException) failure).code()).isEqualTo(TopolithCode.TL0030);
            });
            assertThat(Files.readString(file)).isEqualTo(qualified + beanless + "\n" + marker);
            Files.writeString(file, qualified + "table payment -> ordersDb:public.other\n" + marker);
            try (var launcher = LauncherFactory.openSession()) {
                namedDataSourceRunner(loader, "ordersDb", several)
                        .withPropertyValues("topolith.test.data-ownership=warn",
                                "topolith.test.data-ownership.freeze=true")
                        .run(context -> assertAlreadyFrozen(context.getStartupFailure(), file));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_arch_51_ac_arch_58_ac_arch_60_freeze_unions_contexts_at_session_close(String mode, @TempDir Path root)
            throws Exception {
        String original = BoundaryBaseline.format(BoundaryBaseline.parse("a.A -> b.B\n"));
        String frozen = original + "table payment -> dataSource:public.orders\ntable-frozen\n";
        Path file = baseline(root, "payment", original);
        try (var fixtures = FixtureLoader.create("ownership-contracts/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures)) {
            var runner = contractRunner(loader, mode);
            var warn = runner.withPropertyValues("topolith.test.data-ownership=warn");
            try (var launcher = LauncherFactory.openSession()) {
                warn.run(context -> assertThat(context.getBean(PaymentConsumer.class).query().jdbc()).isZero());
                runner.withPropertyValues("topolith.test.data-ownership.freeze=true").run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThrows(RuntimeException.class, () -> context.getBean(PaymentConsumer.class).query().jdbc());
                });
            }
            assertThat(Files.readString(file)).isEqualTo(original);
            try (var launcher = LauncherFactory.openSession()) {
                warn.run(context -> assertThat(context.getBean(PaymentConsumer.class).query().jdbc()).isZero());
                warn.withPropertyValues("topolith.test.data-ownership.freeze=true").run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(PaymentQueries.count(context.getBean(DataSource.class), "orders")).isZero();
                });
                assertThat(Files.readString(file)).isEqualTo(original);
            }
            assertThat(Files.readString(file)).isEqualTo(frozen);
            try (var launcher = LauncherFactory.openSession()) {
                warn.withPropertyValues("topolith.test.data-ownership.freeze=true").run(context -> {
                    assertThat(context).hasFailed();
                    assertAlreadyFrozen(context.getStartupFailure(), file);
                });
            }
            assertThat(Files.readString(file)).isEqualTo(frozen);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_arch_52_ac_arch_61_prune_unions_contexts_and_keeps_the_marker(String mode, @TempDir Path root)
            throws Exception {
        String classes = BoundaryBaseline.format(BoundaryBaseline.parse("a.A -> b.B\n"));
        String markerOnly = classes + "table-frozen\n";
        String exercisedOnly = classes + "table payment -> dataSource:public.orders\ntable-frozen\n";
        String original = exercisedOnly.replace("table-frozen",
                "table payment -> dataSource:public.unused\ntable-frozen");
        Path file = baseline(root, "payment", original);
        try (var fixtures = FixtureLoader.create("ownership-contracts/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures)) {
            var runner = contractRunner(loader, mode);
            var warn = runner.withPropertyValues("topolith.test.data-ownership=warn");
            var prune = warn.withPropertyValues("topolith.test.data-ownership.prune=true");
            try (var launcher = LauncherFactory.openSession()) {
                prune.run(context -> assertThat(context).hasNotFailed());
                runner.run(context -> assertThat(context.getBean(PaymentConsumer.class).query().jdbc()).isZero());
                assertThat(Files.readString(file)).isEqualTo(original);
            }
            assertThat(Files.readString(file)).isEqualTo(exercisedOnly);
            try (var launcher = LauncherFactory.openSession()) {
                runner.withPropertyValues("topolith.test.data-ownership.prune=true")
                        .run(context -> assertThat(context).hasNotFailed());
            }
            assertThat(Files.readString(file)).isEqualTo(exercisedOnly);
            try (var launcher = LauncherFactory.openSession()) {
                prune.run(context -> assertThat(context).hasNotFailed());
            }
            assertThat(Files.readString(file)).isEqualTo(markerOnly);
            try (var launcher = LauncherFactory.openSession()) {
                runner.run(context -> {
                    var provider = context.getBeansOfType(PaymentQueries.class).values().iterator().next();
                    assertThrows(RuntimeException.class, () -> context.getBean(PaymentConsumer.class).query().jdbc());
                    assertViolation(provider.rejected(), "payment", "public.orders", "orders", "dataSource",
                            PaymentQueries.SQL, "PaymentQueries.jdbc");
                });
                warn.run(context -> assertThat(context.getBean(PaymentConsumer.class).query().jdbc()).isZero());
                warn.withPropertyValues("topolith.test.data-ownership.freeze=true").run(context -> {
                    assertThat(context).hasFailed();
                    assertAlreadyFrozen(context.getStartupFailure(), file);
                });
            }
            assertThat(Files.readString(file)).isEqualTo(markerOnly);
        }
    }

    @Test
    void ac_arch_58_freeze_writes_resolved_bean_schema_catalog_and_quoted_table(@TempDir Path root) throws Exception {
        Path file = baseline(root, "payment", "");
        try (var fixtures = FixtureLoader.create("ownership-multi/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures)) {
            try (var launcher = LauncherFactory.openSession()) {
                runner().withUserConfiguration(Mappings.class, SeparatePayments.class).withClassLoader(loader)
                        .withPropertyValues("topolith.test.data-ownership=warn",
                                "topolith.test.data-ownership.freeze=true")
                        .run(context -> {
                            var orders = context.getBean("dataSource", DataSource.class);
                            assertThat(PaymentQueries.count(orders, "orders")).isZero();
                            assertThat(PaymentQueries.count(orders, "public.orders")).isZero();
                        });
                var naming = new Naming("public", false, true);
                var baselines = new TableBaselines(loader, Set.of("payment"), false, false);
                baselines.observe("payment", naming.identify("ordersDataSource",
                        new Name("inventory", null, "\"Order: Line\"")));
            }
            var contents = BoundaryBaseline.parseContents(Files.readString(file));
            assertThat(contents.tables()).containsExactlyInAnyOrder(
                    new TablePair("payment", "dataSource", "public.orders"),
                    new TablePair("payment", "ordersDataSource", "inventory.public.\"Order: Line\""));
            assertThat(contents.tableFrozen()).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "main|archive|''|orders|main:archive..orders",
            "main|''|archive|orders|main:archive.orders",
            "main|cat|sch|orders|main:cat.sch.orders",
            "main|''|''|orders|main:orders",
            "read:replica|''|public|orders|\"read:replica\":public.orders",
            "main|''|public|Order.Item|main:public.\"Order.Item\"",
            "main|cat|.sch|orders|main:cat.\".sch\".orders",
            "main|''|sch.|orders|main:\"sch.\".orders",
            "main|archive|''|.orders|main:archive..\".orders\"",
            "main|''|''|orders.|main:\"orders.\"",
            "main|''|''|order..items|main:\"order..items\""
    })
    void ac_arch_58_freeze_round_trips_resolved_table_identities(String bean, String catalog, String schema,
            String table, String expected, @TempDir Path root) throws Exception {
        Path file = baseline(root, "payment", "");
        var identity = new Identity(bean, catalog, schema, table);
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            try (var launcher = LauncherFactory.openSession()) {
                var baselines = new TableBaselines(loader, Set.of("payment"), true, false);
                assertThat(baselines.observe("payment", identity)).isFalse();
            }
            assertThat(Files.readAllLines(file)).contains("table payment -> " + expected, "table-frozen");
            var baselines = new TableBaselines(loader, Set.of("payment"), false, false);
            assertThat(baselines.observe("payment", identity)).isTrue();
        }
    }

    @Test
    void ac_arch_51_creates_the_table_baseline_in_the_descriptor_root(@TempDir Path root) throws Exception {
        Path descriptor = root.resolve("META-INF/topolith/modules/billing.properties");
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "");
        Path file = root.resolve(BoundaryBaseline.resource("billing"));
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader());
                var launcher = LauncherFactory.openSession()) {
            var baselines = new TableBaselines(loader, Set.of("billing"), true, false);
            baselines.observe("billing", new Naming("public", false, true)
                    .identify("dataSource", new Name(null, null, "orders")));
            assertThat(file).doesNotExist();
        }
        var contents = BoundaryBaseline.parseContents(Files.readString(file));
        assertThat(contents.tables()).containsExactly(new TablePair("billing", "dataSource", "public.orders"));
        assertThat(contents.tableFrozen()).isTrue();
    }

    @Test
    void ac_arch_61_second_writer_detects_marker_published_since_loading(@TempDir Path root) throws Exception {
        Path file = baseline(root, "payment", "a.A -> b.B\n");
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            var first = new TableBaselineRun();
            var second = new TableBaselineRun();
            var naming = new Naming("public", false, true);
            new TableBaselines(loader, Set.of("payment"), true, false, () -> first)
                    .observe("payment", naming.identify("dataSource", new Name(null, null, "orders")));
            new TableBaselines(loader, Set.of("payment"), true, false, () -> second)
                    .observe("payment", naming.identify("dataSource", new Name(null, null, "payments")));
            first.finish();
            String published = Files.readString(file);
            assertAlreadyFrozen(assertThrows(TopolithException.class, second::finish), file);
            assertThat(Files.readString(file)).isEqualTo(published);
        }
    }

    @Test
    void ac_arch_52_prune_permission_applies_only_to_resources_loaded_by_the_warn_context(@TempDir Path root)
            throws Exception {
        String original = "table payment -> dataSource:public.orders\ntable-frozen\n";
        Path warnFile = baseline(root.resolve("warn"), "payment", original);
        Path failFile = baseline(root.resolve("fail"), "payment", original);
        try (var warnLoader = new URLClassLoader(new URL[] {root.resolve("warn").toUri().toURL()});
                var failLoader = new URLClassLoader(new URL[] {root.resolve("fail").toUri().toURL()})) {
            var run = new TableBaselineRun();
            new TableBaselines(warnLoader, Set.of("payment"), false, true, () -> run);
            new TableBaselines(failLoader, Set.of("payment"), false, false, () -> run);
            run.finish();
        }

        assertThat(BoundaryBaseline.parseContents(Files.readString(warnFile)).tables()).isEmpty();
        assertThat(Files.readString(failFile)).isEqualTo(original);
    }

    @Test
    void ac_arch_51_freeze_permission_does_not_extend_to_other_context_resources(@TempDir Path root)
            throws Exception {
        String original = "a.A -> b.B\n";
        Path warnFile = baseline(root.resolve("warn"), "payment", original);
        Path failFile = baseline(root.resolve("fail"), "payment", original);
        try (var warnLoader = new URLClassLoader(new URL[] {root.resolve("warn").toUri().toURL()});
                var failLoader = new URLClassLoader(new URL[] {root.resolve("fail").toUri().toURL()})) {
            var run = new TableBaselineRun();
            var table = new Naming("public", false, true).identify("dataSource", new Name(null, null, "orders"));
            new TableBaselines(warnLoader, Set.of("payment"), true, false, () -> run).observe("payment", table);
            new TableBaselines(failLoader, Set.of("payment"), false, false, () -> run).observe("payment", table);
            run.finish();
        }

        assertThat(BoundaryBaseline.parseContents(Files.readString(warnFile)).tableFrozen()).isTrue();
        assertThat(Files.readString(failFile)).isEqualTo(original);
    }

    @Test
    void ac_arch_60_class_reference_writer_waits_for_the_table_writer(@TempDir Path root) throws Exception {
        Path file = baseline(root, "payment", "a.A -> b.B\n");
        var module = ModuleDescriptor.builder("payment").packageName("sample.payment")
                .apiPackages(List.of("sample.payment.api")).apiVersion("1.0.0").build();
        var pair = new TablePair("payment", "dataSource", "public.orders");
        var run = new TableBaselineRun();
        run.collect(new TableBaselineRun.Resource(file.toString(), file,
                BoundaryBaseline.parseContents(Files.readString(file))), true, false, pair);
        var generate = new FutureTask<>(() -> ArchConfiguration.withThreadLocalScope(config -> {
            config.setProperty("freeze.store.default.path", root.resolve("store").toString());
            config.setProperty("freeze.store.default.allowStoreCreation", "true");
            return TopolithBaseline.generate(List.of(module), List.of(), root, "payment");
        }));
        Thread writer = Thread.ofPlatform().daemon().unstarted(generate);
        var threads = ManagementFactory.getThreadMXBean();
        synchronized (TableBaselineRun.class) {
            writer.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            var waiting = threads.getThreadInfo(writer.threadId());
            while (writer.isAlive() && System.nanoTime() < deadline && (waiting == null
                    || waiting.getLockOwnerId() != Thread.currentThread().threadId()
                    || waiting.getThreadState() != Thread.State.BLOCKED)) {
                writer.join(10);
                waiting = threads.getThreadInfo(writer.threadId());
            }
            assertThat(waiting).as("class-reference generator waiting for the table writer").isNotNull();
            assertThat(waiting.getLockOwnerId()).isEqualTo(Thread.currentThread().threadId());
            assertThat(waiting.getThreadState()).isEqualTo(Thread.State.BLOCKED);
            run.finish();
        }

        assertThat(generate.get(10, TimeUnit.SECONDS)).containsExactly(file);
        var contents = BoundaryBaseline.parseContents(Files.readString(file));
        assertThat(contents.tables()).containsExactly(pair);
        assertThat(contents.tableFrozen()).isTrue();
        assertThat(contents.violations()).isEmpty();
    }

    @Test
    void d_292_freeze_and_prune_without_launcher_log_and_write_nothing(@TempDir Path root, CapturedOutput output)
            throws Exception {
        String original = "table payment -> dataSource:public.orders\n";
        Path file = baseline(root, "payment", original);
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            var baselines = new TableBaselines(loader, Set.of("payment"), true, true, () -> null);
            baselines.observe("payment", new Naming("public", false, true)
                    .identify("dataSource", new Name(null, null, "payments")));
        }
        assertThat(output).contains("require a JUnit Platform launcher session. No changes written.");
        assertThat(Files.readString(file)).isEqualTo(original);
    }

    @Test
    void ac_arch_48_none_module_baseline_is_not_loaded_or_written(@TempDir Path root) throws Exception {
        String original = "table payment -> malformed\n";
        Path file = baseline(root, "payment", original);
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader());
                var launcher = LauncherFactory.openSession()) {
            runner().withClassLoader(loader).withPropertyValues("payment.mode=none",
                    "topolith.test.data-ownership=warn",
                    "topolith.test.data-ownership.freeze=true", "topolith.test.data-ownership.prune=true")
                    .run(context -> assertThat(context).hasNotFailed());
        }
        assertThat(Files.readString(file)).isEqualTo(original);
    }

    @ParameterizedTest
    @CsvSource({"internal,true", "loopback,true", "internal,false", "loopback,false"})
    void ac_rep_36_records_provider_sql_without_a_test_class(String mode, boolean frozen, @TempDir Path root)
            throws Exception {
        if (frozen) baseline(root, "payment", "table payment -> dataSource:public.orders\ntable-frozen\n");
        try (var fixtures = FixtureLoader.create("ownership-contracts/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures);
                var launcher = LauncherFactory.openSession()) {
            contractRunner(loader, mode).withInitializer(ModuleCallRecorder::install)
                    .withBean(ObservationRegistry.class, ObservationRegistry::create)
                    .withPropertyValues(recordingProperties(root))
                    .withPropertyValues("topolith.test.data-ownership=" + (frozen ? "fail" : "warn")).run(context -> {
                        assertThat(context).hasNotFailed();
                        PaymentQuery query = context.getBean(PaymentConsumer.class).query();
                        assertThat(query.jdbc()).isZero();
                        assertThat(query.jdbc()).isZero();
                    });
        }

        Path run = root.resolve("calls/runs/sql");
        var manifest = (Map<?, ?>) RecordingFiles.parse(Files.readString(run.resolve("manifest.json")));
        assertThat(manifest.get("status")).isEqualTo("complete");
        assertThat(manifest.get("files")).isEqualTo(List.of());
        assertThat(manifest.get("contexts")).isEqualTo(List.of());
        assertThat(SqlHitEvidence.read(run, "sql", manifest).entrySet()).singleElement().satisfies(hit -> {
            var key = hit.getKey();
            assertThat(key.module()).isEqualTo("payment");
            assertThat(key.owner()).isEqualTo("orders");
            assertThat(key.dataSource()).isEqualTo("dataSource");
            assertThat(key.table()).isEqualTo("public.orders");
            assertThat(key.callSite()).contains("PaymentQueries.jdbc");
            assertThat(key.singleDataSource()).isTrue();
            assertThat(hit.getValue()).isEqualTo(BigInteger.TWO);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ac_rep_36_sql_after_launcher_close_still_checks_ownership(boolean frozen, @TempDir Path root)
            throws Exception {
        if (frozen) baseline(root, "payment", "table payment -> dataSource:public.orders\ntable-frozen\n");
        try (var fixtures = FixtureLoader.create("ownership-contracts/");
                var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, fixtures);
                var launcher = LauncherFactory.openSession()) {
            contractRunner(loader, "internal").withInitializer(ModuleCallRecorder::install)
                    .withBean(ObservationRegistry.class, ObservationRegistry::create)
                    .withPropertyValues(recordingProperties(root)).run(context -> {
                        assertThat(context).hasNotFailed();
                        PaymentQuery query = context.getBean(PaymentConsumer.class).query();
                        assertSqlOwnership(query, frozen);
                        launcher.close();
                        Path run = root.resolve("calls/runs/sql");
                        String manifest = Files.readString(run.resolve("manifest.json"));
                        try (var next = LauncherFactory.openSession()) {
                            var late = new FutureTask<>(() -> {
                                assertSqlOwnership(query, frozen);
                                return null;
                            });
                            Thread.ofVirtual().start(late);
                            late.get(5, TimeUnit.SECONDS);
                        }
                        assertThat(Files.readString(run.resolve("manifest.json"))).isEqualTo(manifest);
                    });
        }
    }

    private static void assertSqlOwnership(PaymentQuery query, boolean frozen) {
        if (frozen) {
            assertThat(query.jdbc()).isZero();
        } else {
            var failure = assertThrows(TopolithException.class, query::jdbc);
            assertThat(failure.code()).isEqualTo(TopolithCode.TL0100);
        }
    }

    @Test
    void inv_2_none_module_leaves_no_sql_sidecar(@TempDir Path root) throws Exception {
        try (var fixtures = FixtureLoader.create("ownership-migrations/");
                var launcher = LauncherFactory.openSession()) {
            runner().withClassLoader(fixtures).withUserConfiguration(Mappings.class)
                    .withInitializer(ModuleCallRecorder::install)
                    .withBean(ObservationRegistry.class, ObservationRegistry::create)
                    .withPropertyValues(recordingProperties(root)).withPropertyValues("payment.mode=none")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(PaymentQueries.count(context.getBean(DataSource.class), "orders")).isZero();
                        var session = RecordingSession.current();
                        session.attach(context.getEnvironment(), null);
                        session.publishUnrecorded("Fixture");
                    });
        }
        Path run = root.resolve("calls/runs/sql");
        var manifest = (Map<?, ?>) RecordingFiles.parse(Files.readString(run.resolve("manifest.json")));
        assertThat(manifest.get("status")).isEqualTo("complete");
        assertThat(manifest.get("sql-files")).isNull();
        assertThat(run.resolve("sql")).doesNotExist();
    }

    private static String[] recordingProperties(Path root) {
        return new String[] {"topolith.test.record-calls=true", "topolith.test.record-calls.run-id=sql",
                "topolith.test.record-calls.directory=" + root.resolve("calls")};
    }

    private static void assertAlreadyFrozen(Throwable failure, Path file) {
        assertThat(failure).isInstanceOf(TopolithException.class).hasMessageContaining(file.getFileName().toString())
                .hasMessageContaining("table-frozen");
        assertThat(((TopolithException) failure).code()).isEqualTo(TopolithCode.TL0030);
    }

    private static WebApplicationContextRunner contractRunner(ClassLoader loader, String mode) {
        return new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                .withClassLoader(loader).withUserConfiguration(WebHost.class)
                .withInitializer(DataOwnership::install)
                .withPropertyValues("server.port=0", "spring.flyway.enabled=false", "spring.liquibase.enabled=false",
                        "topolith.modules.orders.mode=internal", "topolith.modules.payment.mode=" + mode,
                        "spring.http.clients.connect-timeout=2s", "spring.http.clients.read-timeout=2s");
    }

    private static Path baseline(Path root, String module, String text) throws Exception {
        Path file = root.resolve(BoundaryBaseline.resource(module));
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private static void migration(Path root, String module, String file, String ddl) throws Exception {
        Path script = root.resolve("db/modules").resolve(module).resolve(file);
        Files.createDirectories(script.getParent());
        Files.writeString(script, ddl);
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
    void ac_arch_54_same_unicode_table_in_two_module_migrations_fails_startup(@TempDir Path root) throws Exception {
        migration(root, "orders", "V1__cafe.sql", "create table café(id int);");
        migration(root, "payment", "V1__same_table.sql", "create table public.\"café\"(id int);");
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            runner().withClassLoader(loader).run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).isInstanceOf(TopolithException.class);
                var failure = (TopolithException) context.getStartupFailure();
                assertThat(failure.code()).isEqualTo(TopolithCode.TL0102);
                assertThat(failure.getMessage()).contains("public.café", "dataSource", "'orders'", "'payment'",
                        "V1__cafe.sql", "V1__same_table.sql");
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
    void ac_arch_49_unreadable_migration_table_names_are_counted_without_prefix_claims(@TempDir Path root,
            CapturedOutput output) throws Exception {
        migration(root, "orders", "V1__names.sql", """
                create table caf!archive (id int);
                create table caf. (id int);
                create table caf.!archive (id int);
                create table caf'archive' (id int);
                create table café (id int);
                """);
        try (var loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            runner().withClassLoader(loader).run(context -> {
                assertThat(context).hasNotFailed();
                var source = context.getBean(DataSource.class);
                sql(source, "create table caf (id int)", "create table café (id int)");
                assertThat(PaymentQueries.count(source, "caf")).isZero();
                assertViolation(assertThrows(TopolithException.class, () -> PaymentQueries.count(source, "café")),
                        "payment", "public.café", "orders", "dataSource",
                        "select count(*) from café", "PaymentQueries.count");
                summary(context.getBean(DataOwnership.class));
                assertThat(output.getAll()).contains("Unresolved migration table names (4)", "DataSource 'dataSource'",
                        "V1__names.sql", ": unreadable table name=4");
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

    private static ApplicationContextRunner namedDataSourceRunner(ClassLoader loader, String bean, boolean several) {
        var source = database();
        var runner = new ApplicationContextRunner().withUserConfiguration(OwnershipModules.class)
                .withInitializer(DataOwnership::install).withClassLoader(loader)
                .withBean(bean, DataSource.class, () -> source)
                .withBean(ModuleMigrationDataSource.class, () -> new ModuleMigrationDataSource() {
                    @Override public String moduleId() { return "orders"; }
                    @Override public DataSource dataSource() { return source; }
                });
        return several ? runner.withBean("second", DataSource.class, DataOwnershipTest::database) : runner;
    }

    private static JdbcDataSource database() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        return source;
    }

    @Configuration(proxyBeanMethods = false)
    @Import(OwnershipModules.class)
    static class PlainHost {
        @Bean DataSource dataSource() { return database(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnershipModules {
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
            return new OwnershipModules().topology(environment);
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
