package io.github.rey5137.topolith.spring.test;

import java.sql.DriverManager;

import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import io.github.rey5137.topolith.core.internal.TableOwnership.Naming;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

class PostgresTableOwnershipTest {
    @Test
    void ac_arch_49_postgres_preserves_quoted_case_and_ignores_the_default_catalog() throws Exception {
        try (var postgres = new PostgreSQLContainer("postgres:16").withDatabaseName("ownership")) {
            postgres.start();
            try (var connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    var statement = connection.createStatement()) {
                statement.execute("create database alternative");
                statement.execute("create table orders (id integer)");
                statement.execute("create table \"Orders\" (id integer)");
                statement.execute("insert into \"Orders\" values (1)");
                try (var rows = statement.executeQuery("select (select count(*) from orders), "
                        + "(select count(*) from \"Orders\")")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isZero();
                    assertThat(rows.getInt(2)).isEqualTo(1);
                }

                var naming = Naming.from(connection);
                assertThat(naming.lowerCase()).isTrue();
                assertThat(naming.upperCase()).isFalse();
                assertThat(naming.defaultSchema()).isEqualTo("public");
                Name parsed = SqlTables.read("select * from orders", naming).iterator().next();
                Name qualified = SqlTables.read("select * from public.orders", naming).iterator().next();
                Name quoted = SqlTables.read("select * from \"Orders\"", naming).iterator().next();
                Name explicit = SqlTables.read("select * from ownership.public.orders", naming).iterator().next();
                var plain = naming.identify("dataSource", parsed);
                assertThat(naming.identify("dataSource", qualified)).isEqualTo(plain);
                assertThat(naming.identify("dataSource", quoted)).isNotEqualTo(plain);
                assertThat(naming.identify("dataSource", quoted).resolvedName()).isEqualTo("public.Orders");
                assertThat(naming.identify("dataSource", explicit).resolvedName()).isEqualTo("ownership.public.orders");

                String alternative = postgres.getJdbcUrl().replace("/ownership", "/alternative");
                try (var other = DriverManager.getConnection(
                        alternative, postgres.getUsername(), postgres.getPassword())) {
                    assertThat(other.getCatalog()).isNotEqualTo(connection.getCatalog());
                    var otherNaming = Naming.from(other);
                    for (Name name : new Name[]{parsed, qualified, quoted, explicit}) {
                        assertThat(otherNaming.identify("dataSource", name))
                                .isEqualTo(naming.identify("dataSource", name));
                    }
                }
            }
        }
    }
}
