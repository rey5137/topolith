package io.github.rey5137.topolith.samples.inventoryhost;

import io.github.rey5137.topolith.samples.inventory.api.InventoryApi;
import io.github.rey5137.topolith.spring.boot.internal.ModuleMigrationDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = InventoryNoneTest.NoneHost.class, properties = {
        "topolith.modules.inventory.mode=none",
        "spring.datasource.url=jdbc:h2:mem:inventory-none"
})
class InventoryNoneTest {
    private static final String ITEM_REPOSITORY = "io.github.rey5137.topolith.samples.inventory.ItemRepository";

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class NoneHost {
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void inv_2_inventory_none_contributes_no_beans_migrations_routes_or_config() throws ClassNotFoundException {
        assertThat(context.getBeansOfType(InventoryApi.class)).isEmpty();
        assertThat(context.containsBean("inventoryDataSource")).isFalse();
        assertThat(context.containsBean("itemRepository")).isFalse();
        assertThat(context.getBeanNamesForType(Class.forName(ITEM_REPOSITORY))).isEmpty();
        assertThat(context.containsBean(ITEM_REPOSITORY)).isFalse();
        assertThat(context.getBeansOfType(ModuleMigrationDataSource.class).values())
                .noneMatch(runner -> runner.moduleId().equals("inventory"));
        assertThat(context.getBeansOfType(RequestMappingHandlerMapping.class).values())
                .flatExtracting(mapping -> mapping.getHandlerMethods().keySet())
                .noneMatch(mapping -> mapping.getPatternValues().stream().anyMatch(path -> path.contains("/items")));
        assertThat(context.getEnvironment().containsProperty("inventory.default-quantity")).isFalse();
    }

    @Test
    void inv_2_inventory_none_leaves_no_tables_in_the_host_database() {
        assertThat(context.getBeansOfType(Flyway.class)).hasSize(1);
        assertThat(jdbc.queryForList("SELECT LOWER(TABLE_NAME) FROM INFORMATION_SCHEMA.TABLES", String.class))
                .doesNotContain("items", "flyway_schema_history_inventory");
    }
}
