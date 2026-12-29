package io.github.rey5137.topolith.spring.cloud.gateway.fixture.order;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.contract.Audience;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The order module's audience handlers, served at {@code /mobile/order/...}. */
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

    /** The request as the handler sees it, parameters read before the body. */
    @RequestMapping("/inspect")
    public ResponseEntity<String> inspect(HttpServletRequest request) throws IOException {
        CALLS.incrementAndGet();
        request.setAttribute("topolith.test.target", "set by the target");
        Map<String, List<String>> parameters = new TreeMap<>();
        request.getParameterMap().forEach((name, values) -> parameters.put(name, List.of(values)));
        String body = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        List<String> seen = new ArrayList<>();
        for (String name : List.of("X-Forwarded-For", "X-Forwarded-Proto", "X-Forwarded-Host", "X-Forwarded-Port",
                "X-Forwarded-Prefix", "Forwarded", "Keep-Alive", "TE")) {
            seen.add(name + "=" + Collections.list(request.getHeaders(name)));
        }
        return ResponseEntity.ok().header("X-Seen-Trace", request.getHeader("X-Trace"))
                .header("X-Seen-Headers", String.join("; ", seen))
                .header("Set-Cookie", "seen=yes; Path=/")
                .body(request.getMethod() + " " + request.getRequestURI() + "?" + request.getQueryString()
                        + " trace=" + request.getHeader("X-Trace") + " params=" + parameters + " body=" + body);
    }

    /** The request body back, streamed. */
    @PostMapping("/bytes")
    public void bytes(HttpServletRequest request, HttpServletResponse response) throws IOException {
        CALLS.incrementAndGet();
        response.setContentType("application/octet-stream");
        request.getInputStream().transferTo(response.getOutputStream());
    }

    /** {@code size} bytes of a repeating pattern, with a Content-Length when {@code fixed}. */
    @GetMapping("/large")
    public void large(@RequestParam("size") int size, @RequestParam("fixed") boolean fixed,
            HttpServletResponse response) throws IOException {
        CALLS.incrementAndGet();
        response.setContentType("text/plain");
        if (fixed) {
            response.setContentLength(size);
        }
        var out = response.getOutputStream();
        for (int i = 0; i < size; i++) {
            out.write('a' + i % 26);
        }
    }

    /** Headers only: Spring flushes them and commits the response with no body. */
    @GetMapping("/empty")
    public ResponseEntity<Void> empty() {
        CALLS.incrementAndGet();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).build();
    }

    @GetMapping("/partial")
    public void partial(HttpServletResponse response) throws IOException {
        response.setContentType("text/plain");
        response.getWriter().write("unfinished answer");
        throw new IllegalStateException("the handler failed");
    }

    @GetMapping("/challenge")
    public void challenge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        response.sendError(401);
        String scenario = request.getHeader("X-Scenario");
        if ("buffer".equals(scenario) || "writer".equals(scenario)) {
            response.getWriter().write("discard");
            if ("buffer".equals(scenario)) {
                response.flushBuffer();
            } else {
                response.getWriter().flush();
            }
        } else if ("stream".equals(scenario)) {
            response.getOutputStream().flush();
        }
    }

    @GetMapping("/fail")
    public String fail() {
        CALLS.incrementAndGet();
        throw new IllegalStateException("the handler failed");
    }

    /** Starts asynchronous processing no gateway check can see and never completes it. */
    @GetMapping("/async")
    public void async(HttpServletRequest request, HttpServletResponse response) {
        CALLS.incrementAndGet();
        request.startAsync();
    }

    @PostMapping("/echo")
    public ResponseEntity<String> echo(@RequestBody String body, @RequestHeader("X-Trace") String trace) {
        CALLS.incrementAndGet();
        return ResponseEntity.status(201).header("X-Echo", trace).body(body.toUpperCase());
    }
}
