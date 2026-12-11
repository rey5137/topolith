package io.github.rey5137.topolith.samples.inventory.contract;

import java.net.http.HttpClient;
import java.time.Duration;

import javax.sql.DataSource;

import io.github.rey5137.topolith.samples.inventory.api.CreateItem;
import io.github.rey5137.topolith.samples.inventory.api.Item;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** The same HTTP and migration assertions run against both adopted inventory hosts. */
public abstract class AbstractInventoryContractTest {
    @Autowired
    @Qualifier("inventoryDataSource")
    DataSource dataSource;

    @Value("${local.server.port}")
    int port;

    @Test
    void ac_adopt_23_serves_items_after_applying_both_migrations() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        var requestFactory = new JdkClientHttpRequestFactory(http);
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        var client = RestClient.builder().baseUrl("http://localhost:" + port + "/inventory")
                .requestFactory(requestFactory).build();

        assertThat(JdbcClient.create(dataSource).sql("""
                SELECT "script" FROM "flyway_schema_history_inventory"
                WHERE "success" AND "version" IS NOT NULL ORDER BY "installed_rank"
                """).query(String.class).list()).containsExactly("V1__create_items.sql", "V2__add_quantity.sql");
        assertThat(client.get().uri("/items").retrieve().body(Item[].class)).isEmpty();
        var missingStatus = client.get().uri("/items/missing")
                .exchange((request, response) -> response.getStatusCode());
        assertThat(missingStatus).isEqualTo(HttpStatus.NOT_FOUND);

        var created = client.post().uri("/items").body(new CreateItem("Cable", 7)).retrieve().toEntity(Item.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Item item = created.getBody();
        assertThat(item).isNotNull();
        assertThat(item.id()).isNotBlank();
        assertThat(item).isEqualTo(new Item(item.id(), "Cable", 7));
        assertThat(client.get().uri("/items/{id}", item.id()).retrieve().body(Item.class)).isEqualTo(item);
        assertThat(client.get().uri("/items").retrieve().body(Item[].class)).containsExactly(item);

        Item defaulted = client.post().uri("/items").body(new CreateItem("Adapter", null))
                .retrieve().body(Item.class);
        assertThat(defaulted).isNotNull();
        assertThat(defaulted.quantity()).isEqualTo(3);

        for (CreateItem invalid : new CreateItem[] {
                new CreateItem(null, 1), new CreateItem(" ", 1), new CreateItem("a".repeat(101), 1),
                new CreateItem("Cable", -1), new CreateItem("Cable", 26)
        }) {
            var invalidStatus = client.post().uri("/items").body(invalid)
                    .exchange((request, response) -> response.getStatusCode());
            assertThat(invalidStatus).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        var fractionalStatus = client.post().uri("/items").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"name":"Cable","quantity":-0.5}
                        """)
                .exchange((request, response) -> response.getStatusCode());
        assertThat(fractionalStatus).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(client.get().uri("/items").retrieve().body(Item[].class)).containsExactlyInAnyOrder(item, defaulted);
    }
}
