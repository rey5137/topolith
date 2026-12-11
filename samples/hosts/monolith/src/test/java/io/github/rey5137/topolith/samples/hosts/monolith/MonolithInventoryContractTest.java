package io.github.rey5137.topolith.samples.hosts.monolith;

import io.github.rey5137.topolith.samples.inventory.contract.AbstractInventoryContractTest;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:monolith-inventory-contract-host",
        "inventory.datasource.url=jdbc:h2:mem:monolith-inventory-contract",
        "inventory.default-quantity=3",
        "inventory.maximum-quantity=25"
})
class MonolithInventoryContractTest extends AbstractInventoryContractTest {
}
