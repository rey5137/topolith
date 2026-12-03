package io.github.rey5137.topolith.samples.hosts.gateway;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import io.github.rey5137.topolith.samples.paymenttests.StubPaymentEvents;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = GatewayApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "topolith.events.transport=mockedPaymentEvents")
@Import(StubPaymentEvents.class)
class GatewaySampleTest {
    @Autowired
    ServletWebServerApplicationContext context;

    @Test
    void d201_http_only_context_selects_stub_transport() {
        var transport = context.getBean("mockedPaymentEvents", EventTransport.class);
        assertEquals("stub", transport.broker("payment"));
        assertEquals("mockedPaymentEvents", context.getEnvironment().getProperty("topolith.events.transport"));
        assertTrue(context.isActive());
    }

    @Test
    void ac_aud_25_both_gateways_pass_tokens_and_publish_their_table() throws Exception {
        String token = "Bearer sample-client-token";
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            for (String audience : List.of("mobile", "partner")) {
                var response = send(client, "/api/" + audience + "/user/token", token);
                assertEquals(200, response.statusCode());
                assertEquals(token, response.body());
                assertEquals(audience, response.headers().firstValue("X-Audience").orElseThrow());
                assertEquals(404, send(client, "/source/" + audience + "/user/token", token).statusCode());
            }
            var response = send(client, "/actuator/topolith", token);
            assertEquals(200, response.statusCode());
            var audiences = new JsonMapper().readTree(response.body()).path("audiences");
            assertEquals(2, audiences.size());
            for (String audience : List.of("mobile", "partner")) {
                var entry = audiences.path(audience);
                assertEquals("/source/" + audience, entry.path("path").asText());
                var module = entry.path("modules").path("user");
                assertTrue(module.path("served").asBoolean());
                assertEquals("/api/" + audience + "/user", module.path("clientPrefix").asText());
                assertEquals("/source/" + audience + "/user", module.path("sourcePrefix").asText());
                String mode = context.getEnvironment().getProperty("topolith.modules.user.mode");
                assertEquals(mode.equals("internal") ? "in-process" : "loopback", module.path("target").asText());
                assertEquals("[\"addResponseHeader\"]", module.path("filters").toString());
            }
        }
    }

    private HttpResponse<String> send(HttpClient client, String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + context.getWebServer().getPort()
                + path)).timeout(Duration.ofSeconds(10)).header("Authorization", token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
