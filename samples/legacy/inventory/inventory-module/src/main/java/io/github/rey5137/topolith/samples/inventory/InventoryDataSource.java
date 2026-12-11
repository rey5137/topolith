package io.github.rey5137.topolith.samples.inventory;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
class InventoryDataSource {
    @Bean(defaultCandidate = false)
    DataSource inventoryDataSource(@Value("${inventory.datasource.url}") String url,
            @Value("${inventory.datasource.username}") String username,
            @Value("${inventory.datasource.password:}") String password) {
        return DataSourceBuilder.create().url(url).username(username).password(password).build();
    }
}
