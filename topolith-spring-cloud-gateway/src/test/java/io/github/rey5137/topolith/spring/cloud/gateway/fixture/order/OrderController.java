package io.github.rey5137.topolith.spring.cloud.gateway.fixture.order;

import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.contract.Audience;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The loopback module's audience handlers, served at {@code /mobile/order/...}. */
@RestController
@Audience("mobile")
public class OrderController {
    /** How many requests reached a handler. */
    public static final AtomicInteger CALLS = new AtomicInteger();

    @GetMapping("/items/{id}")
    public String item(@PathVariable("id") String id, @RequestParam(name = "q", defaultValue = "") String q,
            HttpServletRequest request) {
        CALLS.incrementAndGet();
        return "order " + id + " q=" + q + " at " + request.getRequestURI();
    }

    @PostMapping("/echo")
    public ResponseEntity<String> echo(@RequestBody String body, @RequestHeader("X-Trace") String trace) {
        CALLS.incrementAndGet();
        return ResponseEntity.status(201).header("X-Echo", trace).body(body.toUpperCase());
    }
}
