package io.github.rey5137.topolith.tooling;

import io.github.rey5137.topolith.tooling.AdoptionPom.Dependency;
import io.github.rey5137.topolith.tooling.AdoptionReport.Status;
import io.github.rey5137.topolith.tooling.AdoptionReport.Step;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdoptionHistoryTest {
    private static final String ID = "payment-test";
    private static final String ROOT = "example/payment/";
    private static final String MAIN = ROOT + "PaymentApplication";
    private static final String API = ROOT + "api/PaymentService";
    private static final String MVC = "Lorg/springframework/web/bind/annotation/";
    private static final String HTTP = "Lorg/springframework/web/service/annotation/";
    @TempDir Path temp;

    @ParameterizedTest
    @ValueSource(strings = {"V-1__init.sql", "V0__.sql", "V1__.sql", "R__.sql", "R.sql",
            "U1__.sql", "V1.sql"})
    void ac_adopt_10_includes_flyway_scripts_in_history(String name) throws IOException {
        var fixture = fixture("history-default");
        Path directory = fixture.library().resolve("db/migration");
        Files.move(directory.resolve("V1__payment.sql"), directory.resolve(name));
        evidence(step(fixture.analyze(), 5, Status.TODO), "tool", "flyway", "path", "db/migration/" + name,
                "history-table", "flyway_schema_history");
    }

    @Test
    void ac_adopt_10_names_default_history_and_distinguishes_moved_and_absent_migrations() throws IOException {
        var legacy = fixture("history-default").analyze();
        assertFalse(legacy.hasMovedScripts());
        var step = step(legacy, 5, Status.TODO);
        evidence(step, "tool", "flyway", "path", "db/migration/V1__payment.sql",
                "history-table", "flyway_schema_history");
        evidence(step, "tool", "liquibase", "path", "db/changelog/db.changelog-master.yaml",
                "history-table", "databasechangelog");
        evidence(step, "tool", "liquibase", "path", "db/changelog/db.changelog-master.yaml",
                "history-table", "databasechangeloglock");
        var fix = step.findings().getFirst().fix();
        assertTrue(fix.contains("once per existing database"));
        assertTrue(fix.contains("before starting the module runner"));
        assertTrue(fix.contains("rerun fails"));

        var moved = fixture("history-moved").analyze();
        assertTrue(moved.hasMovedScripts());
        evidence(step(moved, 5, Status.DONE), "tool", "flyway", "path", "db/modules/payment-test/V1__payment.sql",
                "history-table", "flyway_schema_history");
        assertRewrite(moved.historySql(), "db/changelog/db.changelog-master.yaml", "db.changelog-master.yaml");
        assertRewrite(moved.historySql(), "db/changelog/payment.sql", "payment.sql");
        assertTrue(moved.historySql().contains("INSERT INTO \"DATABASECHANGELOGLOCK_PAYMENT_TEST\""));
        assertFalse(moved.historySql().contains("IF NOT EXISTS"));

        var empty = fixture("handlers-empty").analyze();
        assertFalse(empty.hasMovedScripts());
        assertEquals(List.of(), step(empty, 5, Status.NOT_APPLICABLE).findings());
        assertNull(empty.historySql());
    }

    @Test
    void ac_adopt_18_reads_runner_application_settings_and_rewrites_configured_history() throws IOException {
        var fixture = fixture("history-configured");
        var report = fixture.analyze();
        var step = step(report, 5, Status.TODO);
        evidence(step, "tool", "flyway", "path", "legacy/payments/V1__payment.sql", "history-table", "payment_flyway");
        evidence(step, "tool", "flyway", "path", "legacy/shared/R__payments.sql", "history-table", "payment_flyway");
        evidence(step, "tool", "liquibase", "path", "legacy/liquibase/payment.yaml",
                "history-table", "payment_changelog");
        evidence(step, "tool", "liquibase", "path", "legacy/liquibase/payment.yaml",
                "history-table", "payment_changelog_lock");
        assertEquals(4, step.findings().size());

        String sql = report.historySql();
        assertTrue(sql.contains("INSERT INTO \"flyway_schema_history_payment_test\" SELECT * FROM \"payment_flyway\""));
        assertTrue(sql.contains("FROM \"PAYMENT_CHANGELOG\""));
        assertTrue(sql.contains("FROM \"PAYMENT_CHANGELOG_LOCK\""));
        assertTrue(sql.contains("'classpath:legacy/liquibase/payment.yaml'"));
        assertTrue(sql.contains("'legacy/liquibase/payment.yaml'"));
        assertFalse(sql.contains("'classpath:db/modules/payment-test/db.changelog-master.yaml'"));
        assertTrue(sql.contains("'db/modules/payment-test/db.changelog-master.yaml'"));
        assertRewrite(sql, "legacy/liquibase/payment.sql", "payment.sql");
        assertEquals(sql, fixture.analyze().historySql());
        assertFalse(Files.exists(fixture.library.resolve(ID + "-history.sql")));

        Files.writeString(fixture.runner.resolve("application-prod.properties"), "spring.flyway.table=other_history\n");
        var conflict = fixture.analyze();
        assertNull(conflict.historySql());
        var table = step(conflict, 5, Status.TODO).findings().stream()
                .filter(finding -> finding.kind().equals("migration-history-table")).findFirst().orElseThrow();
        assertEquals(List.of("tool", "path", "history-table"), List.copyOf(table.evidence().keySet()));
        assertEquals(List.of("flyway", "legacy/payments/V1__payment.sql", "other_history, payment_flyway"),
                List.copyOf(table.evidence().values()));
    }

    @Test
    void ac_adopt_19_detects_each_driver_and_generates_dialect_specific_history_sql() throws IOException {
        var fixture = fixture("history-moved");
        dialect(fixture, "com.h2database:h2", "\"", "\"", "INT", "VARCHAR(1000)", "CURRENT_TIMESTAMP", "BOOLEAN");
        dialect(fixture, "org.postgresql:postgresql", "\"", "\"", "INTEGER", "VARCHAR(1000)", "now()", "BOOLEAN");
        dialect(fixture, "com.mysql:mysql-connector-j", "`", "`", "INT", "VARCHAR(1000)",
                "CURRENT_TIMESTAMP", "BOOL");
        dialect(fixture, "org.mariadb.jdbc:mariadb-java-client", "`", "`", "INT", "VARCHAR(1000)",
                "CURRENT_TIMESTAMP", "BOOL");
        dialect(fixture, "com.microsoft.sqlserver:mssql-jdbc", "[", "]", "INT", "NVARCHAR(1000)", "GETDATE()", "BIT");
        dialect(fixture, "com.oracle.database.jdbc:ojdbc11", "\"", "\"", "NUMBER(10)", "VARCHAR2(1000)",
                "CURRENT_TIMESTAMP", "NUMBER(1)");

        assertTrue(fixture.analyze(" POSTGRESQL ", "com.h2database:h2", "com.mysql:mysql-connector-j")
                .historySql().contains("now()"));
        assertTrue(fixture.analyze("oracle").historySql().contains("UPDATE "));
        assertTrue(fixture.analyze("sqlserver").historySql().contains("[description] NVARCHAR(200) NULL,"));
        step(fixture.analyze(null, "com.h2database:h2", "com.h2database:h2"), 5, Status.DONE);
    }

    @Test
    void ac_adopt_19_names_override_when_driver_is_missing_unknown_or_ambiguous() throws IOException {
        var fixture = fixture("history-moved");
        for (var drivers : List.of(new String[0], new String[] { "org.xerial:sqlite-jdbc" },
                new String[] { "com.h2database:h2", "org.postgresql:postgresql" },
                new String[] { "com.h2database:h2", "org.xerial:sqlite-jdbc" })) {
            assertUndetermined(fixture.analyze(null, drivers));
        }
        assertUndetermined(fixture.analyze("invalid", "com.h2database:h2"));
    }

    @Test
    void ac_adopt_18_preserves_postgresql_mixed_case_history_table_names() throws IOException {
        var fixture = fixture("history-configured");
        Files.writeString(fixture.runner.resolve("application.yaml"), """
                spring:
                  liquibase:
                    change-log: classpath:legacy/liquibase/payment.yaml
                    database-change-log-table: PaymentHistory
                    database-change-log-lock-table: PaymentHistoryLock
                """);
        String sql = fixture.analyze("postgresql").historySql();
        assertTrue(sql.contains("FROM \"PaymentHistory\";"), sql);
        assertTrue(sql.contains("FROM \"PaymentHistoryLock\";"), sql);
        assertTrue(sql.contains("\"filename\""), sql);
    }

    @ParameterizedTest
    @CsvSource({
        "postgresql, default-schema=billing, schemas=other, liquibase-schema=ledger, default-schema=other, ledger",
        "h2, 'schemas=billing,other', , default-schema=ledger, , LEDGER",
        "postgresql, schemas[0]=billing, schemas[1]=other, default-schema=ledger, , ledger"
    })
    void ac_adopt_18_qualifies_history_tables_with_the_runner_schemas(String dialect, String flyway,
            String additionalFlyway, String liquibase, String additionalLiquibase, String changelogSchema)
            throws IOException {
        var fixture = fixture("history-moved");
        Files.writeString(fixture.library.resolve("application.properties"), "spring.flyway." + flyway + "\n"
                + (additionalFlyway == null ? "" : "spring.flyway." + additionalFlyway + "\n")
                + "spring.liquibase." + liquibase + "\n"
                + (additionalLiquibase == null ? "" : "spring.liquibase." + additionalLiquibase + "\n"));
        var report = fixture.analyze(dialect);
        step(report, 5, Status.DONE);
        String sql = report.historySql();
        String history = "\"billing\".\"flyway_schema_history";
        String changelog = "\"" + changelogSchema + "\".\""
                + ("h2".equals(dialect) ? "DATABASECHANGELOG" : "databasechangelog");
        String lock = changelog + ("h2".equals(dialect) ? "LOCK" : "lock");
        String changelogSuffix = "h2".equals(dialect) ? "_PAYMENT_TEST" : "_payment_test";
        assertQualifiedHistory(sql, history, "_payment_test");
        assertQualifiedHistory(sql, changelog, changelogSuffix);
        assertQualifiedHistory(sql, lock, changelogSuffix);
        assertTrue(sql.contains("UPDATE " + changelog + changelogSuffix + "\" SET "), sql);
    }

    private static void assertQualifiedHistory(String sql, String table, String suffix) {
        assertTrue(sql.contains("CREATE TABLE " + table + suffix + "\""), sql);
        assertTrue(sql.contains("FROM " + table + "\";"), sql);
    }

    @ParameterizedTest
    @CsvSource({
        "flyway, default-schema, billing, default-schema, other",
        "flyway, schemas, billing, schemas[0], other",
        "flyway, schemas, , schemas[1], billing",
        "liquibase, liquibase-schema, , liquibase-schema, ${CHANGELOG_SCHEMA:ledger}"
    })
    void ac_adopt_18_reports_an_ambiguous_history_schema(String tool, String key, String value,
            String profileKey, String profileValue) throws IOException {
        var fixture = fixture("history-moved");
        if (value != null) {
            Files.writeString(fixture.library.resolve("application.properties"),
                    "spring." + tool + "." + key + "=" + value + "\n");
        }
        Files.writeString(fixture.library.resolve("application-prod.properties"),
                "spring." + tool + "." + profileKey + "=" + profileValue + "\n");
        var report = fixture.analyze("postgresql");
        var finding = evidence(step(report, 5, Status.TODO), "tool", tool, "property", "spring." + tool + "." + key);
        assertEquals("migration-history-schema", finding.kind());
        assertTrue(report.hasMovedScripts());
        assertNull(report.historySql());
    }

    @Test
    void ac_adopt_18_refuses_history_when_a_profile_overrides_the_base_schema() throws IOException {
        var fixture = fixture("history-moved");
        Files.writeString(fixture.library.resolve("application.properties"), "spring.flyway.schemas=billing\n");
        Files.writeString(fixture.library.resolve("application-prod.properties"),
                "spring.flyway.default-schema=ledger\n");

        var report = fixture.analyze("postgresql");

        var finding = evidence(step(report, 5, Status.TODO),
                "tool", "flyway", "property", "spring.flyway.default-schema");
        assertEquals("migration-history-schema", finding.kind());
        assertTrue(report.hasMovedScripts());
        assertNull(report.historySql());
        assertNull(report.historySqlForReport(false));
    }

    @Test
    void ac_adopt_18_publishes_history_when_the_base_and_profiles_resolve_the_same_schema() throws IOException {
        var fixture = fixture("history-moved");
        Files.writeString(fixture.library.resolve("application.properties"), "spring.flyway.schemas=billing\n");
        Files.writeString(fixture.library.resolve("application-prod.properties"),
                "spring.flyway.default-schema=billing\n");
        Files.writeString(fixture.library.resolve("application-test.properties"),
                "spring.flyway.schemas[0]=billing\n");

        var report = fixture.analyze("postgresql");

        step(report, 5, Status.DONE);
        String sql = report.historySqlForReport(false);
        assertNotNull(sql);
        assertQualifiedHistory(sql, "\"billing\".\"flyway_schema_history", "_payment_test");
    }

    @ParameterizedTest
    @CsvSource({"handlers-empty", "history-moved"})
    void ac_adopt_10_reports_an_unresolved_location_with_no_legacy_scripts(String fixtureName) throws IOException {
        var fixture = fixture(fixtureName);
        String location = "${CHANGELOG:classpath:db/changelog/db.changelog-master.yaml}";
        String key = "spring.liquibase.change-log";
        Files.writeString(fixture.library.resolve("application.properties"), key + "=" + location + "\n");
        var report = fixture.analyze("h2");
        var finding = evidence(step(report, 5, Status.TODO), "tool", "liquibase", "property", key,
                "location", location);
        assertEquals("migration-location", finding.kind());
        assertTrue(finding.message().contains(location));
        assertNull(report.historySql());
    }

    @Test
    void ac_adopt_18_rewrites_classpath_root_changelog_and_nested_includes_before_and_after_move() throws IOException {
        var fixture = fixture("handlers-empty");
        Files.writeString(fixture.library.resolve("application.properties"),
                "spring.liquibase.change-log=classpath:payment.yaml\n");
        Files.writeString(fixture.library.resolve("payment.yaml"), """
                databaseChangeLog:
                  - include:
                      file: changes/payment.yaml
                      relativeToChangelogFile: true
                """);
        Path changes = Files.createDirectories(fixture.library.resolve("changes"));
        Files.writeString(changes.resolve("payment.yaml"), """
                databaseChangeLog:
                  - include:
                      file: payment.sql
                      relativeToChangelogFile: true
                """);
        Files.writeString(changes.resolve("payment.sql"), "--liquibase formatted sql\n");
        var before = fixture.analyze("h2");
        Path destination = Files.createDirectories(fixture.library.resolve("db/modules/" + ID));
        Files.move(fixture.library.resolve("payment.yaml"), destination.resolve("db.changelog-master.yaml"));
        Files.move(changes, destination.resolve("changes"));
        var after = fixture.analyze("h2");
        for (String sql : List.of(before.historySql(), after.historySql())) {
            assertRewrite(sql, "payment.yaml", "db.changelog-master.yaml");
            assertRewrite(sql, "changes/payment.yaml", "changes/payment.yaml");
            assertRewrite(sql, "changes/payment.sql", "changes/payment.sql");
        }
    }

    private static void assertRewrite(String sql, String oldPath, String movedPath) {
        for (String prefix : List.of("", "classpath:")) {
            assertTrue(sql.contains("= 'db/modules/" + ID + "/" + movedPath + "' WHERE \"FILENAME\" = '"
                    + prefix + oldPath + "';"), sql);
        }
    }

    @Test
    void ac_adopt_18_counts_and_validates_configured_migrations_outside_db() throws IOException {
        var fixture = fixture("history-configured");
        Files.writeString(fixture.library.resolve("legacy/liquibase/payment.yaml"), "databaseChangeLog: [");
        var report = fixture.analyze();
        assertEquals(5, report.inputs().migrations());
        assertEquals(List.of("legacy/liquibase/payment.yaml"), report.inputs().unreadable());
    }

    @Test
    void ac_adopt_19_counts_marked_drivers_alongside_known_coordinates() throws IOException {
        var fixture = fixture("history-moved");
        var unknown = new Dependency("example.jdbc", "payment-driver", "1", "runtime", true);
        var h2 = new Dependency("com.h2database", "h2", "1", "runtime");
        assertUndetermined(fixture.analyze(null, List.of(unknown)));
        assertUndetermined(fixture.analyze(null, List.of(h2, unknown)));
        assertNotNull(fixture.analyze("h2", List.of(h2, unknown)).historySql());
    }

    @Test
    void ac_adopt_19_attaches_ordered_evidence_to_migration_diagnostics() throws IOException {
        var fixture = fixture("history-moved");
        var findings = step(fixture.analyze((String) null), 5, Status.TODO).findings();
        var dialect = findings.stream().filter(finding -> finding.kind().equals("migration-dialect"))
                .filter(finding -> "flyway".equals(finding.evidence().get("tool"))).findFirst().orElseThrow();
        assertEquals(List.of("tool", "path", "history-table"), List.copyOf(dialect.evidence().keySet()));
        assertEquals(List.of("flyway", "db/modules/" + ID + "/V1__payment.sql", "flyway_schema_history"),
                List.copyOf(dialect.evidence().values()));
    }

    @Test
    void ac_adopt_11_combines_class_wildcards_and_suffixes_with_method_mappings() throws IOException {
        var fixture = fixture("handlers-empty");
        for (String prefix : List.of("/api/*", "/api/**", "/api/*.json")) {
            String name = ROOT + "PatternController";
            write(fixture.library, name, 0, null, writer -> {
                writer.visitAnnotation(MVC + "RestController;", true).visitEnd();
                var annotation = writer.visitAnnotation(MVC + "RequestMapping;", true);
                var paths = annotation.visitArray("value");
                paths.visit(null, prefix);
                paths.visitEnd();
                annotation.visitEnd();
                mapping(writer, false, "orders", MVC + "GetMapping;", "path",
                        prefix.endsWith(".json") ? "/api/orders" : "/orders");
                mapping(writer, false, "root", MVC + "GetMapping;", "path");
            });
            var paths = step(fixture.analyze(), 6, Status.TODO);
            String path = prefix.endsWith(".json") ? "/api/orders.json" : "/api/orders";
            evidence(paths, "class", name.replace('/', '.'), "member", "orders()",
                    "path", path, "adopted-path", "/" + ID + path);
            evidence(paths, "class", name.replace('/', '.'), "member", "root()",
                    "path", prefix, "adopted-path", "/" + ID + prefix);
        }
    }

    @Test
    void ac_adopt_11_follows_composed_path_aliases_and_falls_back_on_cycles() throws IOException {
        var fixture = fixture("handlers-empty");
        String get = MVC + "GetMapping;";
        String custom = "L" + ROOT + "CustomGet;";
        String admin = "L" + ROOT + "AdminGet;";
        String cycleStart = "L" + ROOT + "CycleStart;";
        String cycleEnd = "L" + ROOT + "CycleEnd;";
        writeRoute(fixture.library, custom, get, "path", null, null);
        writeRoute(fixture.library, admin, custom, "route", null, null);
        writeRoute(fixture.library, cycleStart, cycleEnd, "route", null, null);
        writeRoute(fixture.library, cycleEnd, cycleStart, "route", get, "/fallback");
        String controller = ROOT + "OrderController";
        write(fixture.library, controller, 0, null, writer -> {
            writer.visitAnnotation(MVC + "RestController;", true).visitEnd();
            mapping(writer, false, "orders", admin, "route", "/orders");
            mapping(writer, false, "cycle", cycleStart, "route", "/ignored");
        });

        var paths = step(fixture.analyze(), 6, Status.TODO);
        assertEquals(2, paths.findings().size());
        evidence(paths, "class", "example.payment.OrderController", "member", "orders()",
                "path", "/orders", "adopted-path", "/" + ID + "/orders");
        evidence(paths, "class", "example.payment.OrderController", "member", "cycle()",
                "path", "/fallback", "adopted-path", "/" + ID + "/fallback");
    }

    @Test
    void ac_adopt_11_prefers_an_explicit_path_to_the_shared_default_of_two_hop_aliases() throws IOException {
        var fixture = fixture("handlers-empty");
        String custom = "L" + ROOT + "CustomGet;";
        String orders = "L" + ROOT + "OrdersGet;";
        writeRoute(fixture.library, custom, MVC + "GetMapping;", "path", null, null);
        write(fixture.library, Type.getType(orders).getInternalName(),
                Opcodes.ACC_ANNOTATION | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                "java/lang/annotation/Annotation", writer -> {
                    writer.visitAnnotation(custom, true).visitEnd();
                    routeAlias(writer, "path", custom, "route", "/default");
                    routeAlias(writer, "value", custom, "route", "/default");
                });
        write(fixture.library, ROOT + "OrderController", 0, null, writer -> {
            writer.visitAnnotation(MVC + "RestController;", true).visitEnd();
            mapping(writer, false, "orders", orders, "path", "/orders");
        });

        var paths = step(fixture.analyze(), 6, Status.TODO);
        assertEquals(1, paths.findings().size());
        evidence(paths, "class", "example.payment.OrderController", "member", "orders()",
                "path", "/orders", "adopted-path", "/" + ID + "/orders");
    }

    private static void writeRoute(Path output, String annotation, String owner, String attribute,
                                   String fallbackMapping, String fallbackPath) throws IOException {
        write(output, Type.getType(annotation).getInternalName(),
                Opcodes.ACC_ANNOTATION | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                "java/lang/annotation/Annotation", writer -> {
                    if (fallbackMapping != null) {
                        var mapping = writer.visitAnnotation(fallbackMapping, true);
                        var paths = mapping.visitArray("path");
                        paths.visit(null, fallbackPath);
                        paths.visitEnd();
                        mapping.visitEnd();
                    }
                    writer.visitAnnotation(owner, true).visitEnd();
                    routeAlias(writer, "route", owner, attribute, null);
                });
    }

    private static void routeAlias(ClassWriter writer, String name, String owner, String attribute, String fallback) {
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
                name, "()[Ljava/lang/String;", null, null);
        var alias = method.visitAnnotation("Lorg/springframework/core/annotation/AliasFor;", true);
        alias.visit("annotation", Type.getType(owner));
        alias.visit("attribute", attribute);
        alias.visitEnd();
        if (fallback != null) {
            var defaultValue = method.visitAnnotationDefault();
            var paths = defaultValue.visitArray(null);
            paths.visit(null, fallback);
            paths.visitEnd();
            defaultValue.visitEnd();
        }
        method.visitEnd();
    }

    @Test
    void ac_adopt_11_reports_handler_paths_and_only_flags_class_prefix_or_missing_contract() throws IOException {
        var legacy = step(fixture("handlers-legacy").analyze(), 6, Status.TODO);
        assertEquals(6, legacy.findings().size());
        var duplicatePrefix = evidence(legacy, "class", "example.payment.PaymentController", "member", "pay()",
                "path", "/payment-test/orders", "adopted-path", "/payment-test/payment-test/orders");
        assertTrue(duplicatePrefix.fix().contains("class-level"));
        var missingContract = evidence(legacy, "class", "example.payment.StatusController", "member", "status()",
                "path", "/status", "adopted-path", "/payment-test/status");
        assertTrue(missingContract.fix().contains("Implement a contract"));
        var clean = step(fixture("handlers-clean").analyze(), 6, Status.DONE);
        var ordinary = evidence(clean, "class", "example.payment.PaymentController", "member", "pay()",
                "path", "/payment-test-extra/orders", "adopted-path", "/payment-test/payment-test-extra/orders");
        assertTrue(ordinary.fix().isEmpty());
        evidence(clean, "class", "example.payment.PaymentController", "member", "pay()",
                "path", "/payment-test-extra/other", "adopted-path", "/payment-test/payment-test-extra/other");
        evidence(clean, "class", "example.payment.PaymentController", "member", "index()",
                "path", "/payment-test-extra", "adopted-path", "/payment-test/payment-test-extra");
        evidence(clean, "class", "example.payment.PaymentController", "member", "exchange()",
                "path", "/payment-test-extra/exchange", "adopted-path", "/payment-test/payment-test-extra/exchange");
        evidence(clean, "class", "example.payment.PaymentController", "member", "composed()",
                "path", "/payment-test-extra/composed", "adopted-path", "/payment-test/payment-test-extra/composed");
        assertEquals(List.of(), step(fixture("handlers-empty").analyze(), 6, Status.NOT_APPLICABLE).findings());
    }

    @Test
    void ac_adopt_12_lists_boot_major_mismatch_and_bom_overrides() throws IOException {
        var legacy = step(fixture("handlers-legacy").analyze(), 7, Status.TODO);
        evidence(legacy, "boot", "3.5.1", "bom-boot", "4.0.1");
        evidence(legacy, "artifact", "com.fasterxml.jackson.core:jackson-databind",
                "resolved", "2.18.3", "managed", "2.20.1");
        assertEquals(2, legacy.findings().size());
        assertEquals(List.of(), step(fixture("handlers-clean").analyze(), 7, Status.DONE).findings());
        assertEquals(List.of(), step(fixture("handlers-empty").analyze(), 7, Status.NOT_APPLICABLE).findings());
    }

    private static void dialect(Fixture fixture, String driver, String left, String right, String rank,
                                String script, String now, String success) throws IOException {
        var report = fixture.analyze(null, driver);
        step(report, 5, Status.DONE);
        var sql = report.historySql();
        assertNotNull(sql);
        assertTrue(sql.contains(left + "installed_rank" + right + " " + rank + " NOT NULL PRIMARY KEY"));
        assertTrue(sql.contains(left + "script" + right + " " + script));
        assertTrue(sql.contains("DEFAULT " + now));
        assertTrue(sql.contains(left + "success" + right + " " + success + " NOT NULL"));
        assertTrue(sql.contains("SELECT * FROM " + left + "flyway_schema_history" + right));
    }

    private static void assertUndetermined(AdoptionReport report) {
        assertTrue(step(report, 5, Status.TODO).findings().stream().anyMatch(finding ->
                finding.kind().equals("migration-dialect") && finding.fix().contains("-Dtopolith.adopt.dialect")));
        assertNull(report.historySql());
    }

    private static Step step(AdoptionReport report, int number, Status status) {
        assertTrue(report.diagnostics().isEmpty(), () -> report.diagnostics().toString());
        var step = report.steps().get(number - 1);
        assertEquals(status, step.status(), () -> step.findings().toString());
        return step;
    }

    private static AdoptionReport.Finding evidence(Step step, String... pairs) {
        return step.findings().stream().filter(finding -> {
            var values = new ArrayList<String>();
            finding.evidence().forEach((key, value) -> {
                values.add(key);
                values.add(value);
            });
            return values.equals(List.of(pairs));
        }).findFirst().orElseThrow(() -> new AssertionError(List.of(pairs) + " missing from " + step.findings()));
    }

    private Fixture fixture(String name) throws IOException {
        Path source = Path.of("src/test/resources/adopt-" + name);
        Path output = temp.resolve(name);
        var properties = new Properties();
        try (var in = Files.newInputStream(source.resolve("effective.properties"))) {
            properties.load(in);
        }
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).filter(path -> !path.getFileName().toString()
                    .equals("effective.properties")).toList()) {
                var target = output.resolve(source.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }
        var library = output.resolve("library");
        var runner = output.resolve("runner");
        boolean split = Boolean.parseBoolean(properties.getProperty("split"));
        write(library, API, Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, null, writer -> {
            mapping(writer, true, "pay", MVC + "GetMapping;", "path", "orders", "other");
            mapping(writer, true, "exchange", HTTP + "GetExchange;", "url", "exchange");
        });
        write(split ? runner : library, MAIN, 0, null, writer -> {
            var method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                    "main", "([Ljava/lang/String;)V", null, null);
            method.visitCode();
            method.visitInsn(Opcodes.RETURN);
            method.visitMaxs(0, 1);
            method.visitEnd();
        });
        String routes = properties.getProperty("routes");
        if (routes != null) {
            boolean legacy = routes.equals("legacy");
            String composed = ROOT + "PaymentRoute";
            write(library, composed, Opcodes.ACC_ANNOTATION | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                    "java/lang/annotation/Annotation", writer -> {
                        writer.visitAnnotation(MVC + "GetMapping;", true).visitEnd();
                        var attribute = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
                                "route", "()[Ljava/lang/String;", null, null);
                        var alias = attribute.visitAnnotation("Lorg/springframework/core/annotation/AliasFor;", true);
                        alias.visit("annotation", Type.getType(MVC + "GetMapping;"));
                        alias.visit("attribute", "path");
                        alias.visitEnd();
                        attribute.visitEnd();
                    });
            write(library, ROOT + "PaymentController", 0, API, writer -> {
                writer.visitAnnotation(MVC + "RestController;", true).visitEnd();
                var mapping = writer.visitAnnotation(MVC + "RequestMapping;", true);
                var paths = mapping.visitArray("value");
                paths.visit(null, legacy ? ID : "/" + ID + "-extra");
                paths.visitEnd();
                mapping.visitEnd();
                mapping(writer, false, "index", MVC + "GetMapping;", "path");
                mapping(writer, false, "composed", "L" + composed + ";", "route", "/composed");
            });
            if (legacy) {
                write(library, ROOT + "StatusController", 0, null, writer -> {
                    writer.visitAnnotation("Lorg/springframework/stereotype/Controller;", true).visitEnd();
                    mapping(writer, false, "status", MVC + "GetMapping;", "value", "/status");
                });
            }
        }
        return new Fixture(library, runner, split, properties);
    }

    private static void mapping(ClassWriter writer, boolean contract, String member, String type, String key,
                                String... paths) {
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC | (contract ? Opcodes.ACC_ABSTRACT : 0),
                member, "()V", null, null);
        var annotation = method.visitAnnotation(type, true);
        if (key.equals("url")) {
            annotation.visit(key, paths[0]);
        } else if (paths.length > 0) {
            var array = annotation.visitArray(key);
            for (String path : paths) array.visit(null, path);
            array.visitEnd();
        }
        annotation.visitEnd();
        if (!contract) {
            method.visitCode();
            method.visitInsn(Opcodes.RETURN);
            method.visitMaxs(0, 1);
        }
        method.visitEnd();
    }

    private static void write(Path output, String name, int access, String contract,
                              Consumer<ClassWriter> body) throws IOException {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | access, name, null, "java/lang/Object",
                contract == null ? null : new String[] { contract });
        body.accept(writer);
        writer.visitEnd();
        var file = output.resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }

    private record Fixture(Path library, Path runner, boolean split, Properties properties) {
        AdoptionReport analyze() throws IOException {
            String driver = properties.getProperty("driver");
            return analyze(null, driver == null ? new String[0] : new String[] { driver });
        }

        AdoptionReport analyze(String override, String... drivers) throws IOException {
            var dependencies = new ArrayList<Dependency>();
            for (String driver : drivers) {
                String[] parts = driver.split(":");
                dependencies.add(new Dependency(parts[0], parts[1], "1", "runtime"));
            }
            return analyze(override, dependencies);
        }

        AdoptionReport analyze(String override, List<Dependency> drivers) throws IOException {
            var dependencies = new ArrayList<>(drivers);
            var overrides = new ArrayList<Dependency>();
            if (properties.containsKey("resolved")) {
                dependencies.add(jackson(properties.getProperty("resolved")));
                overrides.add(jackson(properties.getProperty("managed")));
            }
            var pom = new AdoptionPom(split ? List.of(project(ID + "-module", library, false, List.of()),
                    project(ID + "-service", runner, true, dependencies))
                    : List.of(project(ID, library, true, dependencies)), properties.getProperty("bom.boot"), overrides);
            return AdoptionReport.analyze(split ? List.of(library, runner) : List.of(library), pom, ID,
                    new AdoptionReport.Options(null, override));
        }

        private AdoptionPom.Project project(String artifact, Path output, boolean runner, List<Dependency> deps) {
            return new AdoptionPom.Project(artifact, "jar", runner, runner ? MAIN.replace('/', '.') : null,
                    properties.getProperty("boot"), List.of(), Map.of(), deps, output);
        }

        private static Dependency jackson(String version) {
            return new Dependency("com.fasterxml.jackson.core", "jackson-databind", version, "compile");
        }
    }
}
