package io.github.rey5137.topolith.samples.hosts.gateway;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import io.github.rey5137.topolith.samples.user.UserAudienceController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = GatewayApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"topolith.modules.user.mode=none", "topolith.modules.payment.mode=none"})
class GatewayNoneSampleTest {
    @Autowired
    ServletWebServerApplicationContext context;

    @Test
    void ac_aud_25_none_has_no_audience_handler_or_gateway_route() throws Exception {
        assertTrue(context.getBeansOfType(UserAudienceController.class).isEmpty());
        String base = "http://localhost:" + context.getWebServer().getPort();
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            for (String audience : List.of("mobile", "partner")) {
                for (String prefix : List.of("/api/", "/source/")) {
                    var response = client.send(HttpRequest.newBuilder(URI.create(base + prefix + audience
                            + "/user/token")).timeout(Duration.ofSeconds(10)).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(404, response.statusCode());
                }
            }
            var response = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/topolith"))
                    .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            var audiences = new JsonMapper().readTree(response.body()).path("audiences");
            for (String audience : List.of("mobile", "partner")) {
                var module = audiences.path(audience).path("modules").path("user");
                assertFalse(module.path("served").asBoolean());
                assertEquals("not served", module.path("target").asText());
                assertEquals(0, module.path("filters").size());
            }
        }
    }
}
