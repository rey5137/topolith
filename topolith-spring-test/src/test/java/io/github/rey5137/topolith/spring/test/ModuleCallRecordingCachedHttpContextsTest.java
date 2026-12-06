package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.net.URI;
import java.util.List;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.http.server.LocalTestWebServer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.TestContextManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModuleCallRecordingCachedHttpContextsTest {
    @Test
    void ac_test_40_cached_random_port_contexts_keep_each_clients_origin_and_invocation() throws Exception {
        var first = new TestContextManager(First.class);
        var second = new TestContextManager(Second.class);
        try {
            var firstContext = first.getTestContext().getApplicationContext();
            var secondContext = second.getTestContext().getApplicationContext();
            assertNotEquals(origin(firstContext).getPort(), origin(secondContext).getPort());
            var firstClient = firstContext.getBean(TestRestTemplate.class);
            var secondClient = secondContext.getBean(TestRestTemplate.class);
            for (int invocation = 0; invocation < 2; invocation++) {
                request(firstContext, firstClient, "first", invocation);
                request(secondContext, secondClient, "second", invocation);
                assertSame(firstContext, new TestContextManager(First.class).getTestContext().getApplicationContext());
                assertSame(secondContext,
                        new TestContextManager(Second.class).getTestContext().getApplicationContext());
                assertSame(firstClient, firstContext.getBean(TestRestTemplate.class));
                assertSame(secondClient, secondContext.getBean(TestRestTemplate.class));
            }
        } finally {
            second.getTestContext().markApplicationContextDirty(HierarchyMode.CURRENT_LEVEL);
            first.getTestContext().markApplicationContextDirty(HierarchyMode.CURRENT_LEVEL);
        }
    }

    private static URI origin(ApplicationContext context) {
        return URI.create(LocalTestWebServer.obtain(context).uri());
    }

    private static void request(ApplicationContext context, TestRestTemplate client, String host, int invocation) {
        var recorder = context.getBean(ModuleCallRecorder.class);
        var run = new ModuleCallRecorder.Run("example.CachedHttp");
        String method = host + invocation;
        recorder.begin(run, method);
        try {
            assertEquals(origin(context).toString(), client.getRootUri());
            for (TestRestTemplate requestClient : List.of(client,
                    client.withBasicAuth("user", "password"))) {
                var response = requestClient.postForEntity("/" + host + "/orders", "request", String.class);
                assertEquals(HttpStatus.OK, response.getStatusCode());
                assertEquals(host, response.getBody());
            }
        } finally {
            recorder.end();
        }
        assertEquals(2, run.count());
        assertEquals(2, run.audit.snapshot().attributed());
        assertEquals(0, run.audit.snapshot().unattributed());
        assertTrue(run.jsonl().lines().allMatch(row -> row.contains("example.CachedHttp#" + method)), run.jsonl());
    }

    @SpringBootTest(classes = Host.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {"topolith.test.record-calls=true", "topolith.test.record-calls.redirect-guard=true",
                    "spring.main.banner-mode=off", "logging.level.root=ERROR"})
    @AutoConfigureTestRestTemplate
    static abstract class Recorded { }

    @org.springframework.test.context.TestPropertySource(properties = {
            "fixture.host=first", "server.servlet.context-path=/one"})
    static class First extends Recorded { }

    @org.springframework.test.context.TestPropertySource(properties = {
            "fixture.host=second", "server.servlet.context-path=/two"})
    static class Second extends Recorded { }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = "io.github.rey5137.topolith.spring.boot.TopolithAutoConfiguration")
    static class Host {
        @Bean("topolithTopology") Topology topology() {
            var topology = mock(Topology.class);
            when(topology.mode(anyString())).thenReturn(Mode.INTERNAL);
            return topology;
        }
        @Bean ObservationRegistry observations() { return ObservationRegistry.create(); }
        @Bean ServletRegistrationBean<HttpServlet> orders(Environment environment, ObservationRegistry registry) {
            String host = environment.getRequiredProperty("fixture.host");
            return new ServletRegistrationBean<>(new HttpServlet() {
                @Override protected void doPost(HttpServletRequest request, HttpServletResponse response)
                        throws IOException {
                    assertNull(request.getHeader("X-Topolith-Test-Recording"));
                    ModuleCallRecordingHttpClientsTest.call(registry, "charge");
                    response.getWriter().write(host);
                }
            }, "/" + host + "/orders");
        }
    }
}
