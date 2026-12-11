package io.github.rey5137.topolith.samples.inventory;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import io.github.rey5137.topolith.samples.inventory.api.Item;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ItemRepository {
    private final JdbcClient jdbc;

    ItemRepository(@Qualifier("inventoryDataSource") DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    List<Item> findAll() {
        return jdbc.sql("SELECT id, name, quantity FROM items ORDER BY id").query(Item.class).list();
    }

    Optional<Item> findById(String id) {
        return jdbc.sql("SELECT id, name, quantity FROM items WHERE id = :id")
                .param("id", id).query(Item.class).optional();
    }

    Item insert(String name, int quantity) {
        String id = UUID.randomUUID().toString();
        jdbc.sql("INSERT INTO items (id, name, quantity) VALUES (:id, :name, :quantity)")
                .param("id", id).param("name", name).param("quantity", quantity).update();
        return new Item(id, name, quantity);
    }
}
