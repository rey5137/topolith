package io.github.rey5137.topolith.samples.inventory.service;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;

import io.github.rey5137.topolith.samples.inventory.api.Item;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryHistoryUpgradeTest {
    @Test
    @Tag("AC-ADOPT-24")
    void ac_adopt_24_copies_legacy_history_and_serves_existing_inventory_without_rerunning_migrations()
            throws Exception {
        Path legacyScripts = Path.of("..", "..", "inventory-service", "src", "main", "resources", "db", "migration")
                .toAbsolutePath().normalize();
        String url = "jdbc:h2:mem:inventory-upgrade-" + UUID.randomUUID();
        var source = new DriverManagerDataSource(url, "sa", "");
        var jdbc = JdbcClient.create(source);
        Item existing = new Item("legacy-item", "Legacy cable", 8);

        try (var connection = source.getConnection()) {
            Flyway legacy = Flyway.configure().dataSource(source).locations("filesystem:" + legacyScripts).load();
            assertThat(legacy.migrate().migrationsExecuted).isEqualTo(2);
            assertThat(Arrays.stream(legacy.info().applied()).map(MigrationInfo::getScript))
                    .containsExactly("V1__create_items.sql", "V2__add_quantity.sql");
            jdbc.sql("INSERT INTO items (id, name, quantity) VALUES (?, ?, ?)")
                    .params(existing.id(), existing.name(), existing.quantity()).update();

            ScriptUtils.executeSqlScript(connection, new FileSystemResource(Path.of("..", "inventory-history.sql")));
            var legacyHistory = jdbc.sql("""
                    SELECT * FROM "flyway_schema_history" ORDER BY "installed_rank"
                    """).query().listOfRows();
            var moduleHistory = jdbc.sql("""
                    SELECT * FROM "flyway_schema_history_inventory" ORDER BY "installed_rank"
                    """);
            assertThat(moduleHistory.query().listOfRows()).isEqualTo(legacyHistory);

            try (var runner = InventoryServiceApplication.run("--server.port=0", "--spring.datasource.url=" + url)) {
                assertThat(moduleHistory.query().listOfRows()).isEqualTo(legacyHistory);
                String port = runner.getEnvironment().getRequiredProperty("local.server.port");
                var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
                var requests = new JdkClientHttpRequestFactory(http);
                requests.setReadTimeout(Duration.ofSeconds(5));
                var client = RestClient.builder().baseUrl("http://localhost:" + port + "/inventory")
                        .requestFactory(requests).build();
                assertThat(client.get().uri("/items").retrieve().body(Item[].class)).containsExactly(existing);
            }
        }
    }
}
