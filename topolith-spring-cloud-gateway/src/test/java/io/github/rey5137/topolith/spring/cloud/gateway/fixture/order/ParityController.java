package io.github.rey5137.topolith.spring.cloud.gateway.fixture.order;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.contract.Audience;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Audience("mobile")
public class ParityController {
    private final AtomicInteger calls = new AtomicInteger();

    @RequestMapping("/parity/**")
    public ResponseEntity<String> inspect(HttpServletRequest request) throws IOException {
        int attempt = calls.incrementAndGet();
        String path = request.getRequestURI();
        String body = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (body.isEmpty()) { body = "payload"; }
        if (path.endsWith("/host")) { body = request.getHeader("Host"); }
        if (path.endsWith("/count") || path.endsWith("/retry")) { body = Integer.toString(attempt); }
        if (path.endsWith("/json")) { body = "{\"visible\":true,\"secret\":\"hidden\"}"; }
        var response = ResponseEntity.status(path.endsWith("/retry") && attempt < 3 ? 503 : 200)
                .contentType(path.endsWith("/json") ? MediaType.APPLICATION_JSON : MediaType.TEXT_PLAIN)
                .header("X-Path", path).header("X-Query", String.valueOf(request.getQueryString()))
                .header("X-Remove", "remove").header("X-Rewrite", "original").header("X-Duplicate", "a", "a")
                .header("Location", "http://origin.example/v1/resource");
        for (String header : new String[] {"X-Trace", "X-Added", "X-Optional", "X-Mapped", "X-Drop"}) {
            response.header("X-Seen-" + header.substring(2),
                    String.join(",", Collections.list(request.getHeaders(header))));
        }
        return response.body(body);
    }
}
