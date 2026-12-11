package io.github.rey5137.topolith.spring.test;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import fixture.ownershipclaims.orders.OrderEntities;
import fixture.ownershipclaims.payment.PaymentOrder;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.internal.MigrationTableNames;
import io.github.rey5137.topolith.core.internal.TableOwnership;
import io.github.rey5137.topolith.core.internal.TableOwnership.Claim;
import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import io.github.rey5137.topolith.core.internal.TableOwnership.Naming;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import static org.assertj.core.api.Assertions.assertThat;

class TableOwnershipTest {
    private static final String DATA_SOURCE = "dataSource";
    private static final String ORDERS_SCRIPT = "db/modules/orders/V1__orders.sql";
    private static final String PAYMENT_SCRIPT = "db/modules/payment/V1__orders.sql";
    private static final Topology ACTIVE = topology("loopback");

    @Test
    void ac_arch_49_unlogged_table_ddl_creates_a_claim() {
        assertThat(ddl(ACTIVE, DATA_SOURCE, PAYMENT_SCRIPT, "CREATE UNLOGGED TABLE IF NOT EXISTS public.payments ("
                + "id bigint)")).extracting(Claim::name).containsExactly(new Name("", "public", "payments"));
    }

    @Test
    void ac_arch_49_public_internal_records_are_incubating() {
        assertThat(List.of(Claim.class, Name.class, Naming.class, TableOwnership.Identity.class,
                MigrationTableNames.Table.class, MigrationTableNames.Reference.class))
                .allSatisfy(type -> assertThat(type).hasAnnotation(Incubating.class));
    }

    @Test
    void ac_arch_49_entity_names_use_table_then_entity_then_class() throws Exception {
        assertThat(entity(OrderEntities.Order.class).name()).isEqualTo(new Name("", "", "orders"));
        assertThat(entity(OrderEntities.ImportedOrder.class).name())
                .isEqualTo(new Name("inventory", "public", "\"Orders\""));
        assertThat(entity(OrderEntities.NamedOrder.class).name()).isEqualTo(new Name("", "", "named_order"));
        assertThat(entity(OrderEntities.Draft.class).name()).isEqualTo(new Name("", "", "Draft"));
        assertThat(TableClaims.fromEntity(ACTIVE, DATA_SOURCE, OrderEntities.class)).isEmpty();
    }

    @Test
    void ac_arch_49_default_schema_and_quoted_names_resolve_on_a_lower_folding_database() throws Exception {
        var claims = new ArrayList<>(ddl(ACTIVE, DATA_SOURCE, ORDERS_SCRIPT, """
                -- CREATE TABLE public.comment_only (id int);
                create table if not exists public.orders (id int);
                create table public."Orders" (id int);
                create table inventory.public."Orders" (id int);
                create table public."Order.Item" (id int);
                alter table public.unowned add column id int;
                """));
        assertThat(claims).hasSize(4);
        claims.add(entity(OrderEntities.Order.class));
        claims.add(entity(OrderEntities.ImportedOrder.class));
        Naming naming = naming("ownership_lower;DATABASE_TO_LOWER=TRUE");
        assertThat(naming.lowerCase()).isTrue();
        assertThat(naming.defaultSchema()).isEqualTo("public");
        var ownership = ownership(ACTIVE, claims, naming);
        var order = naming.identify(DATA_SOURCE, new Name(null, null, "ORDERS"));
        assertThat(order).isEqualTo(naming.identify(DATA_SOURCE, new Name(null, "public", "orders")))
                .isEqualTo(naming.identify(DATA_SOURCE, entity(OrderEntities.Order.class).name()));
        assertThat(order.resolvedName()).isEqualTo("public.orders");
        var quoted = naming.identify(DATA_SOURCE, new Name(null, "public", "\"Orders\""));
        assertThat(quoted).isNotEqualTo(order);
        assertThat(quoted.resolvedName()).isEqualTo("public.Orders");
        var explicitCatalog = naming.identify(DATA_SOURCE, entity(OrderEntities.ImportedOrder.class).name());
        assertThat(explicitCatalog).isNotEqualTo(quoted);
        assertThat(explicitCatalog.resolvedName()).isEqualTo("inventory.public.Orders");
        assertThat(List.of(order, quoted, explicitCatalog)).allSatisfy(table ->
                assertThat(ownership.owner(table)).contains("orders"));
        var dotted = naming.identify(DATA_SOURCE, new Name(null, null, "\"Order.Item\""));
        assertThat(dotted.resolvedName()).isEqualTo("public.\"Order.Item\"");
        assertThat(ownership.owner(dotted)).contains("orders");
        var delimited = naming.identify(DATA_SOURCE, new Name("inventory", null, "\"Order: Line\""));
        assertThat(delimited.resolvedName()).isEqualTo("inventory.public.\"Order: Line\"");
        for (String unowned : List.of("unowned", "comment_only")) {
            assertThat(owner(ownership, naming, DATA_SOURCE, unowned)).isEmpty();
        }
    }

    @Test
    void ac_arch_49_connection_catalog_is_ignored_and_unquoted_folding_uses_metadata() throws Exception {
        var table = new Name(null, null, "OrDeRs");
        try (var first = DriverManager.getConnection("jdbc:h2:mem:ownership_one");
                var second = DriverManager.getConnection("jdbc:h2:mem:ownership_two")) {
            assertThat(first.getCatalog()).isNotEqualTo(second.getCatalog());
            var firstNaming = Naming.from(first);
            assertThat(firstNaming.upperCase()).isTrue();
            assertThat(firstNaming.identify(DATA_SOURCE, table)).isEqualTo(Naming.from(second)
                    .identify(DATA_SOURCE, table));
            assertThat(firstNaming.identify(DATA_SOURCE, table).resolvedName()).isEqualTo("PUBLIC.ORDERS");
        }
        var preserve = naming("ownership_preserve;DATABASE_TO_UPPER=FALSE");
        assertThat(preserve.upperCase() || preserve.lowerCase()).isFalse();
        assertThat(preserve.identify(DATA_SOURCE, table).table()).isEqualTo("OrDeRs");
    }

    @ParameterizedTest
    @ValueSource(strings = {"xml", "yaml", "json"})
    void ac_arch_49_structured_migrations_claim_create_table_and_inline_ddl(String format) throws Exception {
        String text = switch (format) {
            case "xml" -> """
                    <databaseChangeLog><changeSet id="1" author="test">
                      <createTable schemaName="public" tableName="&quot;Orders&quot;"/>
                      <sql>create table public.inline_ddl (id int)</sql>
                      <addColumn tableName="unowned"/>
                      <rollback><createTable tableName="rollback_only"/></rollback>
                    </changeSet></databaseChangeLog>
                    """;
            case "yaml" -> """
                    databaseChangeLog:
                      - changeSet:
                          changes:
                            - createTable: {schemaName: public, tableName: '"Orders"'}
                            - sql: {sql: 'create table public.inline_ddl (id int)'}
                            - addColumn: {tableName: unowned}
                          rollback:
                            - createTable: {tableName: rollback_only}
                    """;
            default -> """
                    {"databaseChangeLog":[{"changeSet":{"changes":[
                      {"createTable":{"schemaName":"public","tableName":"\\\"Orders\\\""}},
                      {"sql":{"sql":"create table public.inline_ddl (id int)"}},
                      {"addColumn":{"tableName":"unowned"}}
                    ],"rollback":[{"createTable":{"tableName":"rollback_only"}}]}}]}
                    """;
        };
        var claims = ddl(ACTIVE, DATA_SOURCE, "db/modules/orders/db.changelog-master." + format, text);
        assertThat(claims).extracting(Claim::name).containsExactlyInAnyOrder(
                new Name(null, "public", "\"Orders\""), new Name(null, "public", "inline_ddl"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"entity/entity", "entity/migration", "migration/migration"})
    void ac_arch_54_duplicate_claims_fail_at_startup_with_both_modules_and_sources(String pair) throws Exception {
        Claim orders = pair.startsWith("entity") ? entity(OrderEntities.Order.class)
                : ddl(ACTIVE, DATA_SOURCE, ORDERS_SCRIPT, "create table if not exists orders (id int)").getFirst();
        Claim payment = pair.endsWith("entity") ? entity(PaymentOrder.class)
                : ddl(ACTIVE, DATA_SOURCE, PAYMENT_SCRIPT, "create table if not exists public.orders (id int)")
                        .getFirst();
        Naming naming = naming("ownership_conflict");
        new ApplicationContextRunner().withBean(TableOwnership.class,
                () -> ownership(ACTIVE, List.of(orders, payment), naming)).run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .isInstanceOfSatisfying(TopolithException.class, failure -> {
                                assertThat(failure.code()).isEqualTo(TopolithCode.TL0102);
                                assertThat(failure).hasMessageContainingAll("PUBLIC.ORDERS", DATA_SOURCE,
                                        "module 'orders'", "module 'payment'", orders.source(), payment.source());
                            });
                });
    }

    @Test
    void ac_arch_54_claims_are_independent_by_data_source_and_take_precedence_over_host_ddl() throws Exception {
        String ddl = "create table if not exists orders (id int)";
        var hostClaims = ddl(ACTIVE, DATA_SOURCE, "db/migration/V1__orders.sql", ddl);
        assertThat(hostClaims).isEmpty();
        var claims = new ArrayList<>(hostClaims);
        claims.addAll(ddl(ACTIVE, DATA_SOURCE, ORDERS_SCRIPT, ddl));
        claims.addAll(ddl(ACTIVE, "paymentDataSource", PAYMENT_SCRIPT, ddl));
        Naming naming = naming("ownership_scoped");
        var ownership = new TableOwnership(ACTIVE, claims, Map.of(DATA_SOURCE, naming, "paymentDataSource", naming));
        assertThat(owner(ownership, naming, DATA_SOURCE, "orders")).contains("orders");
        assertThat(owner(ownership, naming, "paymentDataSource", "orders")).contains("payment");
        assertThat(owner(ownership, naming, "otherDataSource", "orders")).isEmpty();
    }

    @Test
    void ac_arch_48_none_module_contributes_no_entity_or_migration_claims() throws Exception {
        Topology disabled = topology("none");
        assertThat(TableClaims.fromEntity(disabled, DATA_SOURCE, PaymentOrder.class)).isEmpty();
        assertThat(ddl(disabled, DATA_SOURCE, PAYMENT_SCRIPT, "create table orders (id int)")).isEmpty();
        Claim orders = entity(OrderEntities.Order.class);
        Claim inactive = entity(PaymentOrder.class);
        Naming naming = naming("ownership_none");
        var ownership = ownership(disabled, List.of(orders, inactive), naming);
        assertThat(owner(ownership, naming, DATA_SOURCE, "orders")).contains("orders");
    }

    private static Topology topology(String paymentMode) {
        return Topology.resolve(List.of(module("orders"), module("payment")), List.of(),
                Map.of("orders", "internal", "payment", paymentMode), null);
    }

    private static ModuleDescriptor module(String id) {
        return ModuleDescriptor.builder(id).packageName("fixture.ownershipclaims." + id)
                .apiPackages(List.of("fixture.ownershipclaims." + id + ".api"))
                .apiVersion("1.0.0").source(id + ".properties").build();
    }

    private static Claim entity(Class<?> type) throws Exception {
        return TableClaims.fromEntity(ACTIVE, DATA_SOURCE, type).orElseThrow();
    }

    private static List<Claim> ddl(Topology topology, String dataSource, String path, String text) {
        String module = MigrationTableNames.moduleOf(path);
        if (module == null || !topology.internal().contains(module)) return List.of();
        return MigrationTableNames.read(path, text, new ArrayList<>(), true,
                input -> new Yaml(new SafeConstructor(new LoaderOptions())).loadAll(input))
                .orElse(Set.of()).stream()
                .map(table -> TableClaims.create(dataSource, module, path, table.catalog(), table.schema(),
                        table.name(), null))
                .toList();
    }

    private static Naming naming(String database) throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:" + database)) {
            return Naming.from(connection);
        }
    }

    private static TableOwnership ownership(Topology topology, List<Claim> claims, Naming naming) {
        return new TableOwnership(topology, claims, Map.of(DATA_SOURCE, naming));
    }

    private static Optional<String> owner(TableOwnership ownership, Naming naming, String source, String table) {
        return ownership.owner(naming.identify(source, new Name(null, null, table)));
    }
}
