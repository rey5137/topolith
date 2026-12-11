package io.github.rey5137.topolith.samples.inventory.service;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Runs inventory as a standalone service. */
@SpringBootApplication
public class InventoryServiceApplication {
    public static void main(String[] args) {
        run(args);
    }

    static ConfigurableApplicationContext run(String... args) {
        return new SpringApplicationBuilder(InventoryServiceApplication.class)
                .properties("spring.config.location=classpath:/config/inventory-service/")
                .run(args);
    }
}
