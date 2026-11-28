package io.github.rey5137.topolith.spring.cloud.gateway;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildSmokeTest {
    @Test
    void ac_build_18_spring_cloud_gateway_builds() throws ClassNotFoundException {
        assertNotNull(Class.forName("io.github.rey5137.topolith.spring.cloud.gateway.package-info").getPackage());
    }

    @Test
    void ac_build_18_the_bom_supplies_the_gateway_module_version() throws Exception {
        String bom = Files.readString(Path.of("../topolith-bom/pom.xml")).replaceAll("\\s+", "");
        assertTrue(bom.contains("<artifactId>topolith-spring-cloud-gateway</artifactId><version>${project.version}"
                + "</version>"), "the BOM entry");
        String reactor = Files.readString(Path.of("../pom.xml"));
        assertTrue(reactor.contains("<module>topolith-spring-cloud-gateway</module>"), "the reactor module");
    }
}
