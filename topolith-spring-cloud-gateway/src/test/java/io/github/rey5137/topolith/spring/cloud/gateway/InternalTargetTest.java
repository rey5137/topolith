package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLClassLoader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.EnumSet;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.rey5137.topolith.spring.boot.AudienceRequestMatcher;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.host.GatewayHost;
import io.github.rey5137.topolith.spring.cloud.gateway.fixture.order.OrderController;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.cloud.gateway.server.mvc.common.Shortcut;
import org.springframework.cloud.gateway.server.mvc.filter.BodyFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.error.ErrorPage;
import org.springframework.boot.web.error.ErrorPageRegistrar;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.at;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.port;
import static io.github.rey5137.topolith.spring.cloud.gateway.GatewayFixtures.send;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M9.7: the internal target (R-AUD-03, R-AUD-05, D-156 to D-158), each behaviour with module order {@code internal}
 * and again {@code loopback}, so the in-process target is held to the HTTP one. The mobile gateway at
 * {@code /api/mobile} serves order, whose audience routes are at {@code /mobile/order}.
 */
@ExtendWith(OutputCaptureExtension.class)
class InternalTargetTest {
    private static final String ORDER = "topolith.audiences.mobile.gateway.modules.order.filters";
    private static final List<String> MODES = List.of("internal", "loopback");
    private static final int MIB = 1024 * 1024;

    private static byte[] bytes(int size) {
        byte[] bytes = new byte[size];
        new Random(5).nextBytes(bytes);
        return bytes;
    }

    private static HttpResponse<byte[]> sendBytes(HttpRequest.Builder request) throws Exception {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
                .send(request.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @TempDir
    Path root;

    @BeforeEach
    void descriptors() throws Exception {
        GatewayFixtures.descriptors(root);
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_aud_11_a_route_replaces_the_client_prefix_with_the_source_prefix(String mode) throws Exception {
        serve(mode, context -> {
            int port = port(context);
            HttpResponse<String> item = send(port, at(port, "/api/mobile/order/items/7?q=a%20b"));
            assertEquals(200, item.statusCode());
            assertEquals("order 7 q=a b at /mobile/order/items/7", item.body());
            HttpResponse<String> echo = send(port, at(port, "/api/mobile/order/echo").header("X-Trace", "t1")
                    .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("hi")));
            assertEquals(201, echo.statusCode());
            assertEquals("t1", echo.headers().firstValue("X-Echo").orElse(null));
            assertEquals("HI", echo.body());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_aud_17_the_target_sees_the_final_method_uri_query_headers_and_body(String mode) throws Exception {
        serve(mode, context -> {
            int port = port(context);
            HttpResponse<String> response = send(port, at(port, "/api/mobile/order/anything?drop=1&keep=2")
                    .header("X-Trace", "client").header("Content-Type", "text/plain")
                    .POST(HttpRequest.BodyPublishers.ofString("hello")));
            assertEquals(200, response.statusCode());
            assertEquals("<PUT /mobile/order/inspect?keep=2&added=3 trace=filtered params={added=[3], keep=[2]} "
                    + "body=hello wrapped>", response.body());
            assertEquals("filtered", response.headers().firstValue("X-Seen-Trace").orElse(null));
            assertEquals("after", response.headers().firstValue("X-After").orElse(null));
            assertEquals("seen=yes; Path=/", response.headers().firstValue("Set-Cookie").orElse(null));
            assertEquals("none", response.headers().firstValue("X-Leak").orElse(null));
        }, ORDER + "[0]=SetPath=/inspect", ORDER + "[1]=SetRequestHeader=X-Trace, filtered",
                ORDER + "[2]=RemoveRequestParameter=drop", ORDER + "[3]=AddRequestParameter=added, 3",
                ORDER + "[4]=AsPut", ORDER + "[5]=WrapBody", ORDER + "[6]=AddResponseHeader=X-After, after",
                ORDER + "[7]=Angle", ORDER + "[8]=Leak");
    }

    @ParameterizedTest
    @ValueSource(strings = {"problem", "servlet", "problem-servlet", "problem-servlet-context"})
    void ac_aud_31_registered_error_page_matches_loopback(String setup) throws Exception {
        String servlet = setup.contains("servlet") ? "/api" : "";
        String rootPath = setup.contains("context") ? "/host" : "";
        Map<String, List<String>> seen = new LinkedHashMap<>();
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                List<String> answers = new ArrayList<>();
                for (String path : List.of("/fail", "/missing")) {
                    var response = send(port, at(port, rootPath + servlet + "/api/mobile/order" + path)
                            .header("Accept", "application/json"));
                    answers.add(response.statusCode() + " " + response.headers().firstValue("Content-Type")
                            .orElse("") + " " + response.body().replaceAll("\"timestamp\":\"[^\"]*\",", ""));
                }
                seen.put(mode, answers);
            }, "spring.web.error.path=" + (setup.contains("problem") ? "/problem" : "/error"),
                    "spring.mvc.servlet.path=" + (servlet.isEmpty() ? "/" : servlet),
                    "server.servlet.context-path=" + rootPath);
        }
        String prefix = rootPath + servlet + "/mobile/order";
        assertEquals(List.of("500 application/json {\"status\":500,\"error\":\"Internal Server Error\",\"path\":\""
                + prefix + "/fail\"}", "404 application/json {\"status\":404,\"error\":\"Not Found\",\"path\":\""
                + prefix + "/missing\"}"), seen.get("loopback"));
        assertEquals(seen.get("loopback"), seen.get("internal"));
    }

    @RestController
    static class FailurePage {
        private volatile List<String> entityHeaders;

        @Bean
        HttpHeadersFilter.ResponseHttpHeadersFilter recordEntityHeaders() {
            return (headers, response) -> {
                entityHeaders = headers.headerNames().stream()
                        .filter(name -> name.equalsIgnoreCase("Content-Type")
                                || name.equalsIgnoreCase("Content-Length"))
                        .toList();
                return headers;
            };
        }

        @Bean
        ErrorPageRegistrar pages() {
            return registry -> registry.addErrorPages(new ErrorPage("/a"), new ErrorPage("/b"), new ErrorPage("/a"));
        }

        @GetMapping({"/a", "/b"})
        void answer(HttpServletRequest request, HttpServletResponse response) throws IOException {
            String scenario = request.getHeader("X-Scenario");
            if (!"partial".equals(scenario)) {
                response.setStatus(418);
            }
            response.setContentType("text/plain");
            if ("partial".equals(scenario) || "flush".equals(scenario)) {
                if ("partial".equals(scenario)) {
                    response.setHeader("X-Page", "partial");
                    response.setContentLength(100);
                } else {
                    response.setContentLength(7);
                }
                response.getWriter().write("partial");
                if ("flush".equals(scenario)) {
                    response.flushBuffer();
                }
                throw new IllegalStateException("page failed");
            }
            response.getWriter().write(request.getRequestURI() + " " + request.getMethod() + " "
                    + request.getAttribute(RequestDispatcher.ERROR_METHOD));
        }
    }

    static class StatusPage {
        @Bean
        ErrorPageRegistrar statusPage() {
            return registry -> registry.addErrorPages(new ErrorPage(HttpStatus.NOT_FOUND, "/not-found"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "status"})
    void ac_aud_31_no_global_page_discards_the_failed_answer(String setup) throws Exception {
        for (String mode : List.of("loopback", "internal")) {
            serve(mode, setup.equals("none") ? List.of() : List.of(StatusPage.class), context -> {
                int port = port(context);
                var response = send(port, at(port, "/api/mobile/order/partial"));
                assertEquals(500, response.statusCode(), mode);
                assertFalse(response.body().contains("unfinished answer"), mode);
                if ("internal".equals(mode)) {
                    assertEquals("", response.body());
                    assertTrue(response.headers().firstValue("Content-Type").isEmpty());
                }
            }, "spring.autoconfigure.exclude=org.springframework.boot.webmvc.autoconfigure.error."
                    + "ErrorMvcAutoConfiguration");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"buffer", "writer", "stream"})
    void ac_aud_31_flush_after_send_error_preserves_the_page(String scenario) throws Exception {
        Map<String, String> answers = new LinkedHashMap<>();
        for (String mode : List.of("loopback", "internal")) {
            serve(mode, context -> {
                int port = port(context);
                var response = send(port, at(port, "/api/mobile/order/challenge")
                        .header("Accept", "application/json").header("X-Scenario", scenario));
                assertEquals(401, response.statusCode(), mode);
                assertTrue(response.body().contains("Unauthorized"), mode);
                answers.put(mode, response.headers().firstValue("Content-Type")
                        .orElse("") + " " + response.body().replaceAll("\"timestamp\":\"[^\"]*\",", ""));
            });
        }
        assertEquals(answers.get("loopback"), answers.get("internal"));
    }

    @Test
    void ac_aud_31_failed_page_keeps_the_challenge() throws Exception {
        for (String mode : List.of("loopback", "internal")) {
            serve(mode, List.of(FailurePage.class), context -> {
                int port = port(context);
                var response = send(port, at(port, "/api/mobile/order/challenge").header("X-Scenario", "partial"));
                assertEquals(401, response.statusCode(), mode);
                assertEquals(List.of("Bearer"), response.headers().allValues("WWW-Authenticate"), mode);
                if ("internal".equals(mode)) {
                    assertTrue(response.headers().firstValue("X-Page").isEmpty());
                } else {
                    assertEquals(List.of("partial"), response.headers().allValues("X-Page"));
                }
            });
        }
    }

    @Test
    void ac_aud_31_failed_uncommitted_page_preserves_the_original_status() throws Exception {
        for (String mode : List.of("loopback", "internal")) {
            serve(mode, List.of(FailurePage.class), context -> {
                int port = port(context);
                var response = send(port, at(port, "/api/mobile/order/fail").header("X-Scenario", "partial"));
                assertEquals(500, response.statusCode(), mode);
                if ("internal".equals(mode)) {
                    assertEquals("", response.body());
                    assertTrue(response.headers().firstValue("Content-Type").isEmpty());
                    assertEquals(List.of(), context.getBean(FailurePage.class).entityHeaders);
                    // Tomcat frames the empty gateway response with its own zero length.
                    assertEquals("0", response.headers().firstValue("Content-Length").orElseThrow());
                }
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"flush", "duplicate", "put"})
    void ac_aud_31_error_page_outcome_matches_tomcat(String scenario) throws Exception {
        Map<String, String> answers = new LinkedHashMap<>();
        for (String mode : List.of("loopback", "internal")) {
            serve(mode, List.of(FailurePage.class), context -> {
                int port = port(context);
                var request = at(port, "/api/mobile/order/fail").header("X-Scenario", scenario);
                if ("put".equals(scenario)) {
                    request.PUT(HttpRequest.BodyPublishers.noBody());
                }
                var response = send(port, request);
                answers.put(mode, response.statusCode() + " " + response.headers().firstValue("Content-Type")
                        .orElse("") + " " + response.body());
            });
        }
        String body = switch (scenario) {
            case "flush" -> "partial";
            case "put" -> "/b GET PUT";
            default -> "/b GET GET";
        };
        assertEquals("418 text/plain;charset=ISO-8859-1 " + body, answers.get("loopback"), scenario);
        assertEquals(answers.get("loopback"), answers.get("internal"), scenario);
    }

    static class MissingPage {
        @Bean
        ErrorPageRegistrar missingPage() {
            return registry -> registry.addErrorPages(new ErrorPage("/unhandled"));
        }
    }

    @Test
    void ac_aud_31_unhandled_error_page_preserves_status() throws Exception {
        serve("internal", List.of(MissingPage.class), context -> {
            int port = port(context);
            var response = send(port, at(port, "/api/mobile/order/fail").header("Accept", "application/json"));
            assertEquals(500, response.statusCode());
            assertEquals("", response.body());
        });
    }

    @Test
    void ac_aud_17_a_failure_or_an_error_gets_the_error_page_with_the_same_status_and_body() throws Exception {
        Map<String, List<String>> seen = new LinkedHashMap<>();
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                List<String> answers = new ArrayList<>();
                for (String path : List.of("/fail", "/missing", "/items/x?q=a")) {
                    HttpResponse<String> response = send(port, at(port, "/api/mobile/order" + path)
                            .header("Accept", "application/json"));
                    answers.add(response.statusCode() + " " + response.headers().firstValue("Content-Type")
                            .orElse("") + " " + response.body().replaceAll("\"timestamp\":\"[^\"]*\",", ""));
                }
                seen.put(mode, answers);
            });
        }
        assertEquals(seen.get("loopback"), seen.get("internal"));
        assertEquals("500 application/json {\"status\":500,\"error\":\"Internal Server Error\","
                + "\"path\":\"/mobile/order/fail\"}", seen.get("internal").getFirst());
        assertTrue(seen.get("internal").get(1).startsWith("404 application/json"), seen.toString());
    }

    @Test
    void ac_aud_18_without_a_body_filter_a_large_request_streams_unchanged_fixed_and_chunked() throws Exception {
        byte[] bytes = bytes(MIB);
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                for (boolean chunked : List.of(false, true)) {
                    HttpResponse<byte[]> response = sendBytes(at(port, "/api/mobile/order/bytes")
                            .header("Content-Type", "application/octet-stream").POST(chunked
                                    ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
                                    : HttpRequest.BodyPublishers.ofByteArray(bytes)));
                    assertEquals(200, response.statusCode(), mode + " chunked=" + chunked);
                    assertArrayEquals(bytes, response.body(), mode + " chunked=" + chunked);
                }
            });
        }
    }

    @Test
    void ac_aud_18_a_request_body_filter_past_the_limit_answers_413_before_the_handler() throws Exception {
        String body = "x".repeat(MIB);
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                OrderController.CALLS.set(0);
                for (boolean chunked : List.of(false, true)) {
                    HttpResponse<byte[]> response = sendBytes(at(port, "/api/mobile/order/echo").header("X-Trace", "t")
                            .header("Content-Type", "text/plain").POST(chunked
                                    ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(
                                            body.getBytes(StandardCharsets.UTF_8)))
                                    : HttpRequest.BodyPublishers.ofString(body)));
                    assertEquals(413, response.statusCode(), mode + " chunked=" + chunked);
                }
                assertEquals(0, OrderController.CALLS.get());
            }, ORDER + "[0]=WrapBody");
            serve(mode, context -> {
                int port = port(context);
                HttpResponse<String> response = send(port, at(port, "/api/mobile/order/echo").header("X-Trace", "t")
                        .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString(body)));
                assertEquals(201, response.statusCode(), mode);
                assertEquals(MIB + " WRAPPED".length(), response.body().length());
            }, ORDER + "[0]=WrapBody", "topolith.audiences.mobile.gateway.max-body-size=2MB");
        }
    }

    @Test
    void ac_aud_18_without_a_body_filter_a_large_response_streams_whole_and_a_body_filter_answers_502()
            throws Exception {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                for (boolean fixed : List.of(true, false)) {
                    HttpResponse<String> response = send(port, at(port, "/api/mobile/order/large?size=" + MIB
                            + "&fixed=" + fixed));
                    assertEquals(200, response.statusCode(), mode + " fixed=" + fixed);
                    assertEquals(MIB, response.body().length(), mode + " fixed=" + fixed);
                    assertEquals("after", response.headers().firstValue("X-After").orElse(null));
                    if (fixed) {
                        headers.put(mode, List.of(response.headers().firstValue("Content-Type").orElse(""),
                                response.headers().firstValue("Content-Length").orElse("")));
                    }
                }
            }, ORDER + "[0]=AddResponseHeader=X-After, after");
            serve(mode, context -> {
                int port = port(context);
                for (boolean fixed : List.of(true, false)) {
                    assertEquals(502, send(port, at(port, "/api/mobile/order/large?size=" + MIB + "&fixed=" + fixed))
                            .statusCode(), mode + " fixed=" + fixed);
                }
                assertEquals("<order 1 q= at /mobile/order/items/1>",
                        send(port, at(port, "/api/mobile/order/items/1")).body());
            }, ORDER + "[0]=Angle");
        }
        assertEquals(headers.get("loopback"), headers.get("internal"));
    }

    /**
     * As the HTTP target hop: with SCG's form filter (its default) the fields stay in the body, and without it the
     * container parses them into parameters. With the form filter, SCG 5.1.0 loses the last value of a body a filter
     * rewrote, in both placements, so only the parameters are pinned there.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "true|POST /mobile/order/inspect?q=a trace=null params={q=[a]} body=&f=",
        "false|POST /mobile/order/inspect?q=a trace=null params={f=[9], q=[a]} body="})
    void ac_aud_28_urlencoded_fields_rewritten_by_a_filter_reach_the_handler(String formFilter, String expected)
            throws Exception {
        List<String> seen = new ArrayList<>();
        for (String mode : List.of("internal", "loopback")) {
            serve(mode, context -> {
                int port = port(context);
                HttpResponse<String> response = send(port, at(port, "/api/mobile/order/inspect?q=a")
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("f=1")));
                assertEquals(200, response.statusCode());
                seen.add(response.body());
            }, ORDER + "[0]=RewriteForm", "spring.cloud.gateway.server.webmvc.form-filter.enabled=" + formFilter);
        }
        assertEquals(seen.get(1), seen.get(0));
        assertTrue(seen.get(0).startsWith(expected), seen.get(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback"})
    void ac_aud_28_unfiltered_fields_reach_the_handler_without_a_form_filter(String mode) throws Exception {
        serve(mode, context -> {
            int port = port(context);
            HttpResponse<String> response = send(port, at(port, "/api/mobile/order/inspect?q=a")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("f=1&g=%C3%A9")));
            assertEquals("POST /mobile/order/inspect?q=a&f=1&g=%C3%A9 trace=null params={f=[1], g=[\u00e9], q=[a]} "
                    + "body=", response.body());
        }, "spring.cloud.gateway.server.webmvc.form-filter.enabled=false");
    }

    @Test
    void ac_aud_28_a_multipart_request_to_an_internal_target_answers_415(CapturedOutput output) throws Exception {
        serve("internal", context -> {
            int port = port(context);
            OrderController.CALLS.set(0);
            HttpResponse<String> response = send(port, at(port, "/api/mobile/order/inspect")
                    .header("Content-Type", "multipart/form-data; boundary=b")
                    .POST(HttpRequest.BodyPublishers.ofString("--b\r\n\r\nx\r\n--b--\r\n")));
            assertEquals(415, response.statusCode());
            assertEquals(0, OrderController.CALLS.get());
            assertTrue(output.getOut().contains("answered 415 to a multipart request for internal module 'order'"));
        });
    }

    @Test
    void ac_aud_17_an_internal_target_that_starts_async_processing_answers_502(CapturedOutput output)
            throws Exception {
        serve("internal", context -> {
            int port = port(context);
            assertEquals(502, send(port, at(port, "/api/mobile/order/async")).statusCode());
            assertTrue(output.getOut().contains("started asynchronous processing on gateway audience 'mobile'"));
            assertEquals(200, send(port, at(port, "/api/mobile/order/items/1")).statusCode());
        });
    }

    @Test
    void ac_aud_17_the_target_hop_records_one_server_observation_as_over_http() throws Exception {
        Map<String, List<String>> seen = new LinkedHashMap<>();
        for (String mode : MODES) {
            Observed.SEEN.clear();
            serve(mode, List.of(Observed.class), context -> {
                int port = port(context);
                assertEquals(200, send(port, at(port, "/api/mobile/order/items/7")).statusCode());
                long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                while (Observed.SEEN.size() < 2 && System.nanoTime() < until) {
                    Thread.onSpinWait();
                }
                seen.put(mode, Observed.SEEN.stream().filter(entry -> entry.contains("/mobile/order/items/{id}"))
                        .toList());
                assertEquals(2, Observed.SEEN.size(), mode + " " + Observed.SEEN);
            });
        }
        assertEquals(1, seen.get("internal").size(), seen.toString());
        assertEquals(seen.get("loopback"), seen.get("internal"));
        assertTrue(seen.get("internal").getFirst().startsWith("http.server.requests "), seen.toString());
    }

    @Test
    void ac_aud_17_without_an_observation_registry_the_internal_target_still_answers() throws Exception {
        serve("internal", context -> {
            assertTrue(context.getBeanProvider(ObservationRegistry.class).getIfAvailable() == null);
            int port = port(context);
            assertEquals(200, send(port, at(port, "/api/mobile/order/items/7")).statusCode());
        }, "spring.autoconfigure.exclude=org.springframework.boot.micrometer.observation.autoconfigure."
                + "ObservationAutoConfiguration");
    }

    @Test
    void ac_aud_17_the_audience_security_chain_decides_once_on_the_target_hop() throws Exception {
        for (String mode : MODES) {
            serve(mode, List.of(Secured.class), context -> {
                int port = port(context);
                Secured.DECISIONS.set(0);
                assertEquals(200, send(port, at(port, "/api/mobile/order/items/7")).statusCode(), mode);
                assertEquals(1, Secured.DECISIONS.get(), mode);
                assertEquals(403, send(port, at(port, "/api/mobile/order/items/7").header("X-Token", "no"))
                        .statusCode(), mode);
                assertEquals(2, Secured.DECISIONS.get(), mode);
            });
        }
    }

    /**
     * Review round 1, finding 1: a filter reading a form body with {@code body(...)} gets it rebuilt from the
     * parameters Tomcat parsed from its own stream; that body still counts against the limit.
     */
    @Test
    void ac_aud_18_a_form_body_a_filter_reads_through_parameters_respects_the_limit() throws Exception {
        String body = "f=" + "x".repeat(100 * 1024);
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                OrderController.CALLS.set(0);
                for (boolean chunked : List.of(false, true)) {
                    HttpResponse<byte[]> response = sendBytes(at(port, "/api/mobile/order/inspect")
                            .header("Content-Type", "application/x-www-form-urlencoded").POST(chunked
                                    ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(
                                            body.getBytes(StandardCharsets.UTF_8)))
                                    : HttpRequest.BodyPublishers.ofString(body)));
                    assertEquals(413, response.statusCode(), mode + " chunked=" + chunked);
                }
                assertEquals(0, OrderController.CALLS.get(), mode);
            }, ORDER + "[0]=ReadBody", "spring.cloud.gateway.server.webmvc.form-filter.enabled=false",
                    "topolith.audiences.mobile.gateway.max-body-size=1KB");
        }
    }

    /** Review round 1, finding 2: SCG's request header filters run for the internal target as for the HTTP one. */
    @Test
    void ac_aud_17_scg_request_header_filters_shape_the_headers_the_target_sees() throws Exception {
        Map<String, String> seen = new LinkedHashMap<>();
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                seen.put(mode, send(port, at(port, "/api/mobile/order/inspect").header("Keep-Alive", "timeout=5")
                        .header("TE", "trailers")).headers().firstValue("X-Seen-Headers").orElse(null));
            }, "spring.cloud.gateway.server.webmvc.trusted-proxies=.*");
        }
        assertTrue(seen.get("internal").contains("X-Forwarded-Proto=[http]"), seen.toString());
        assertTrue(seen.get("internal").contains("Keep-Alive=[]"), seen.toString());
        // each placement runs its own server, on its own port
        assertEquals(seen.get("loopback").replaceAll("\\d{4,5}", "N"),
                seen.get("internal").replaceAll("\\d{4,5}", "N"));
    }

    /** Review round 1, finding 3: Tomcat's close after the forward adds no charset to a committed response. */
    @Test
    void ac_aud_17_a_committed_response_without_a_body_keeps_its_content_type() throws Exception {
        Map<String, String> seen = new LinkedHashMap<>();
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                HttpResponse<String> response = send(port, at(port, "/api/mobile/order/empty"));
                assertEquals(200, response.statusCode(), mode);
                seen.put(mode, response.headers().firstValue("Content-Type").orElse(null));
            });
        }
        assertEquals("application/json", seen.get("internal"));
        assertEquals(seen.get("loopback"), seen.get("internal"));
    }

    /** Review round 1, finding 4: without Boot's error page the container's status stands, as over HTTP. */
    @Test
    void ac_aud_17_without_an_error_page_a_failure_keeps_its_500() throws Exception {
        for (String mode : MODES) {
            serve(mode, context -> {
                int port = port(context);
                assertEquals(500, send(port, at(port, "/api/mobile/order/fail")).statusCode(), mode);
                assertEquals(404, send(port, at(port, "/api/mobile/order/missing")).statusCode(), mode);
            }, "spring.autoconfigure.exclude=org.springframework.boot.webmvc.autoconfigure.error."
                    + "ErrorMvcAutoConfiguration");
        }
    }

    /** Each server request observation as it stops: its name and low-cardinality keys. */
    @Configuration(proxyBeanMethods = false)
    static class Observed {
        static final List<String> SEEN = new CopyOnWriteArrayList<>();

        @Bean
        ObservationHandler<ServerRequestObservationContext> serverRequests() {
            return new ObservationHandler<>() {
                @Override
                public boolean supportsContext(Observation.Context context) {
                    return context instanceof ServerRequestObservationContext;
                }

                @Override
                public void onStop(ServerRequestObservationContext context) {
                    SEEN.add(context.getName() + " " + context.getLowCardinalityKeyValues());
                }
            };
        }
    }

    /** The audience chain counting its decisions, registered for every dispatcher type as Boot 4.2 does. */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class Secured {
        static final AtomicInteger DECISIONS = new AtomicInteger();

        @Bean
        SecurityFilterChain audienceChain(HttpSecurity http,
                @Qualifier("topolithAudienceRequestMatcher.mobile") AudienceRequestMatcher matcher) throws Exception {
            return http.securityMatcher(matcher).csrf(csrf -> csrf.disable())
                    .authorizeHttpRequests(auth -> auth.anyRequest().access((authentication, request) -> {
                        DECISIONS.incrementAndGet();
                        return new AuthorizationDecision(!"no".equals(request.getRequest().getHeader("X-Token")));
                    })).build();
        }

        /** Boot registers a filter bean once, for this registration's dispatcher types. */
        @Bean
        FilterRegistrationBean<Filter> securityFilter(@Qualifier("springSecurityFilterChain") Filter chain) {
            var registration = new FilterRegistrationBean<>(chain);
            registration.setDispatcherTypes(EnumSet.allOf(DispatcherType.class));
            registration.setOrder(-100);
            return registration;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FilterConfiguration {
        @Bean
        SimpleFilterSupplier internalTargetFilters() {
            return new SimpleFilterSupplier(Filters.class);
        }
    }

    public static class Filters {
        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> asPut() {
            return (request, next) -> next.handle(ServerRequest.from(request).method(HttpMethod.PUT).build());
        }

        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> wrapBody() {
            var before = BodyFilterFunctions.modifyRequestBody(String.class, String.class, null,
                    (request, body) -> body + " wrapped");
            return (request, next) -> next.handle(before.apply(request));
        }

        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> rewriteForm() {
            var before = BodyFilterFunctions.modifyRequestBody(String.class, String.class, null,
                    (request, body) -> body.replace("f=1", "f=9"));
            return (request, next) -> next.handle(before.apply(request));
        }

        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> angle() {
            var after = BodyFilterFunctions.modifyResponseBody(String.class, String.class, null,
                    (request, response, body) -> "<" + body + ">");
            return (request, next) -> after.apply(request, next.handle(request));
        }

        /** Reads the body as a String through {@code ServerRequest.body}, as an adopter filter may. */
        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> readBody() {
            return (request, next) -> {
                String body = request.body(String.class);
                ServerResponse response = next.handle(request);
                response.headers().add("X-Body-Length", Integer.toString(body.length()));
                return response;
            };
        }

        /** Shows whether an attribute the target hop set reached the gateway hop. */
        @Shortcut
        public static HandlerFilterFunction<ServerResponse, ServerResponse> leak() {
            return (request, next) -> {
                ServerResponse response = next.handle(request);
                Object leaked = request.servletRequest().getAttribute("topolith.test.target");
                response.headers().add("X-Leak", leaked == null ? "none" : leaked.toString());
                return response;
            };
        }
    }

    private void serve(String mode, ContextConsumer<AssertableWebApplicationContext> check, String... properties)
            throws Exception {
        serve(mode, List.of(), check, properties);
    }

    private void serve(String mode, List<Class<?>> configurations,
            ContextConsumer<AssertableWebApplicationContext> check, String... properties) throws Exception {
        try (URLClassLoader loader = GatewayFixtures.loader(root, getClass().getClassLoader())) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(GatewayHost.class, FilterConfiguration.class)
                    .withUserConfiguration(configurations.toArray(Class<?>[]::new))
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.order.mode=" + mode, "topolith.modules.user.mode=none",
                            "topolith.modules.stock.mode=none", "topolith.modules.ledger.mode=none",
                            "topolith.audiences.mobile.path=/mobile", "topolith.audiences.mobile.gateway.enabled=true",
                            "topolith.audiences.mobile.gateway.path=/api/mobile")
                    .withPropertyValues(properties).run(context -> {
                        assertNull(context.getStartupFailure());
                        check.accept(context);
                    });
        }
    }
}
