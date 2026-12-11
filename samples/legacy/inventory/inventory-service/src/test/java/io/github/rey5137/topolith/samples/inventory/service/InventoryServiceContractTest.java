package io.github.rey5137.topolith.samples.inventory.service;

import io.github.rey5137.topolith.samples.inventory.contract.AbstractInventoryContractTest;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.location=classpath:/config/inventory-service/",
        "spring.datasource.url=jdbc:h2:mem:inventory-standalone-contract",
        // The standalone runtime uses the module migration runner alone.
        "spring.flyway.enabled=false",
        "inventory.default-quantity=3",
        "inventory.maximum-quantity=25"
})
class InventoryServiceContractTest extends AbstractInventoryContractTest {
}
