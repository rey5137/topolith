package io.github.rey5137.topolith.spring.boot;

import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.boot.errorfixture.host.ErrorHost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Qualifier;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.config.annotation.ApiVersionConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.condition.HeadersRequestCondition;
import org.springframework.web.servlet.mvc.condition.RequestCondition;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.junit.jupiter.api.Assertions.*;

class AudienceRoutesTest {
    private static final String ROOT = "io.github.rey5137.topolith.spring.boot.audiencefixture.serving";
    @TempDir Path root;

    @Configuration(proxyBeanMethods = false)
    static class HostSettings implements WebMvcConfigurer {
        @Override
        public void configureApiVersioning(ApiVersionConfigurer configurer) {
            configurer.useRequestHeader("X-API-Version").setVersionRequired(false).addSupportedVersions("1.0");
        }

        @Bean
        WebMvcRegistrations customMapping() {
            return new WebMvcRegistrations() {
                @Override
                public RequestMappingHandlerMapping getRequestMappingHandlerMapping() {
                    return new RequestMappingHandlerMapping() {
                        @Override
                        protected RequestCondition<?> getCustomMethodCondition(java.lang.reflect.Method method) {
                            return method.getName().equals("shared")
                                    ? new HeadersRequestCondition("X-Custom=ok") : null;
                        }
                    };
                }
            };
        }

        @Bean
        CallObservationTest.Recorder recorder() { return new CallObservationTest.Recorder(); }

        @Bean
        ObservationRegistry observationRegistry(CallObservationTest.Recorder recorder) { return recorder.registry(); }

        @Bean
        @Profile("clash")
        Clash clash() { return new Clash(); }

        @Bean
        Advice hostAudienceAdvice() { return new Advice(); }
    }

    @RestController
    static class Clash {
        @GetMapping("/mobile/sample/fail")
        String fail() { return "clash"; }
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("security")
    @org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
    static class SecuritySettings {
        @Bean
        SecurityFilterChain audienceSecurity(HttpSecurity http,
                @Qualifier("topolithAudienceRequestMatcher.mobile") AudienceRequestMatcher matcher) throws Exception {
            return http.securityMatcher(matcher).authorizeHttpRequests(auth -> auth.anyRequest().denyAll()).build();
        }
    }

    @RestControllerAdvice
    static class Advice {
        @ExceptionHandler(IllegalArgumentException.class)
        @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CONFLICT)
        String handle() { return "host advice"; }
    }

    @BeforeEach
    void setup() throws Exception {
        Path file = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName(ROOT).apiPackages(List.of(ROOT + ".api"))
                    .apiVersion("1.0.0").provides(Set.of(ROOT + ".api.ServingContract"))
                    .audiences(Set.of("mobile", "partner")).build(), out);
        }
        Path source = Path.of(AudienceRoutesTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path relative = Path.of(ROOT.replace('.', '/'));
        try (var files = Files.walk(source.resolve(relative))) {
            for (Path entry : files.filter(Files::isRegularFile).toList()) {
                Path target = root.resolve(source.relativize(entry));
                Files.createDirectories(target.getParent());
                Files.copy(entry, target);
            }
        }
    }

    private void run(String mode, ContextConsumer<AssertableWebApplicationContext> check, String... extra)
            throws Exception {
        run(mode, true, check, extra);
    }

    private void run(String mode, boolean listed, ContextConsumer<AssertableWebApplicationContext> check,
            String... extra) throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            WebApplicationContextRunner runner = new WebApplicationContextRunner(
                    AnnotationConfigServletWebServerApplicationContext::new).withClassLoader(loader)
                    .withUserConfiguration(ErrorHost.class, HostSettings.class, SecuritySettings.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.sample.mode=" + mode);
            if (listed) {
                runner = runner.withPropertyValues("topolith.audiences.mobile.path=/mobile",
                        "topolith.audiences.partner.path=/partner");
            }
            if (mode.equals("external")) {
                runner = runner.withPropertyValues("topolith.modules.sample.remote.url=http://localhost:1");
            }
            runner.withPropertyValues(extra).run(check);
        }
    }

    private HttpResponse<String> get(AssertableWebApplicationContext context, String path, boolean headers)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ProviderErrorsTest.port(context) + path))
                .timeout(Duration.ofSeconds(10));
        if (headers) {
            request.header("X-Route", "yes").header("X-Custom", "ok").header("X-API-Version", "1.0")
                    .header("Origin", "https://example.test");
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void ac_aud_06_and_07_shared_routes_keep_conditions_cors_and_contract_exposure() throws Exception {
        for (String mode : List.of("internal", "loopback")) {
            run(mode, context -> {
                assertNull(context.getStartupFailure());
                HttpResponse<String> mobile = get(context, "/mobile/sample/shared", true);
                assertEquals(200, mobile.statusCode());
                assertEquals("mobile", mobile.body());
                assertEquals("https://example.test",
                        mobile.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
                assertEquals("partner", get(context, "/partner/sample/shared", true).body());
                assertTrue(get(context, "/mobile/sample/shared", false).statusCode() >= 400);
                assertEquals(mode.equals("loopback") ? 200 : 404, get(context, "/sample/contract", false).statusCode());
                assertEquals(404, get(context, "/sample/shared", true).statusCode());
                var mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
                var info = mapping.getHandlerMethods().keySet().stream()
                        .filter(key -> key.getPatternValues().contains("/mobile/sample/shared"))
                        .findFirst().orElseThrow();
                assertTrue(info.getCustomCondition().toString().contains("X-Custom"));
                assertTrue(info.getHeadersCondition().toString().contains("X-Route"));
                assertTrue(info.getVersionCondition().toString().contains("1.0"));
                assertNotNull(mapping.getApiVersionStrategy());
            });
        }
    }

    @Test
    void ac_aud_06_trailing_slashes_select_the_audience() throws Exception {
        run("internal", context -> {
            assertNull(context.getStartupFailure());
            assertEquals("mobile", get(context, "/mobile/sample/shared", true).body());
            var matcher = context.getBean("topolithAudienceRequestMatcher.mobile", AudienceRequestMatcher.class);
            assertEquals("mobile", matcher.audience());
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/mobile/sample/shared");
            assertTrue(matcher.matches(request));
        }, "topolith.audiences.mobile.path=/mobile///");
    }

    @Test
    void ac_aud_07_exposed_internal_contract_keeps_its_route() throws Exception {
        run("internal", context -> {
            assertNull(context.getStartupFailure());
            assertEquals(200, get(context, "/sample/contract", false).statusCode());
            assertEquals("mobile", get(context, "/mobile/sample/shared", true).body());
            assertEquals(404, get(context, "/sample/shared", true).statusCode());
        }, "topolith.modules.sample.expose.enabled=true");
    }

    @Test
    void ac_aud_08_none_and_external_contribute_no_audience_route() throws Exception {
        for (String mode : List.of("none", "external")) {
            run(mode, context -> {
                assertNull(context.getStartupFailure());
                assertEquals(2, context.getBeansOfType(AudienceRequestMatcher.class).size());
                assertEquals(404, get(context, "/mobile/sample/shared", true).statusCode());
                assertTrue(context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                        .getHandlerMethods().keySet().stream()
                        .noneMatch(info -> info.getPatternValues().contains("/mobile/sample/shared")));
            });
        }
    }

    @Test
    void ac_aud_06_package_annotation_has_aot_reflection_hint() throws Exception {
        run("internal", context -> {
            assertNull(context.getStartupFailure());
            RuntimeHints hints = new RuntimeHints();
            ListedRouteHints.register(hints, context.getBean(TopologyResolver.Resolution.class),
                    context.getClassLoader());
            assertTrue(RuntimeHintsPredicates.reflection().onType(context.getClassLoader()
                    .loadClass(ROOT + ".packaged.package-info")).test(hints));
            assertEquals(200, get(context, "/mobile/sample/package", false).statusCode());
        });
    }

    @Test
    void ac_aud_10_audience_route_uses_host_advice() throws Exception {
        run("internal", context -> {
            assertNull(context.getStartupFailure());
            assertEquals(409, get(context, "/mobile/sample/fail", false).statusCode());
            // The server observation stops after the response reaches the client.
            var recorder = context.getBean(CallObservationTest.Recorder.class);
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (recorder.named("http.server.requests").isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertFalse(recorder.named("http.server.requests").isEmpty());
        });
    }
    @Test
    void ac_aud_09_remapping_clash_fails_with_tl0048() throws Exception {
        run("internal", context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0048),
                "spring.profiles.active=clash");
    }

    @Test
    void ac_aud_10_security_chain_can_select_audience() throws Exception {
        run("internal", context -> {
            assertNull(context.getStartupFailure());
            assertEquals(2, context.getBeansOfType(AudienceRequestMatcher.class).size());
            assertEquals(403, get(context, "/mobile/sample/shared", true).statusCode());
            assertEquals(200, get(context, "/partner/sample/shared", true).statusCode());
        }, "spring.profiles.active=security");
    }

    @Test
    void ac_aud_06_servlet_path_encoded_and_matrix_paths_select_matched_audience() throws Exception {
        run("internal", context -> {
            assertNull(context.getStartupFailure());
            assertEquals("mobile", get(context, "/api/mobile/sample/shared", true).body());
            assertEquals("mobile", get(context, "/api/mobil%65/sample/shared", true).body());
            assertEquals("mobile", get(context, "/api/mobile;x=1/sample/shared", true).body());
            assertEquals("partner", get(context, "/api/partner/sample/shared", true).body());
        }, "spring.mvc.servlet.path=/api");
    }

    @Test
    void ac_aud_10_matcher_registration_is_idempotent_for_aot_definitions() throws Exception {
        run("internal", context -> {
            assertNull(context.getStartupFailure());
            var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
            factory.setAllowBeanDefinitionOverriding(false);
            factory.registerSingleton(TopologyResolver.RESOLUTION_BEAN,
                    context.getBean(TopologyResolver.Resolution.class));
            var existing = new org.springframework.beans.factory.support.RootBeanDefinition(
                    AudienceRequestMatcher.class);
            factory.registerBeanDefinition("topolithAudienceRequestMatcher.mobile", existing);
            ExposureConfiguration.AudienceSecurityMatcher.topolithAudienceMatchers().postProcessBeanFactory(factory);
            assertSame(existing, factory.getBeanDefinition("topolithAudienceRequestMatcher.mobile"));
            assertTrue(factory.containsBeanDefinition("topolithAudienceRequestMatcher.partner"));
        });
    }

    @Test
    void ac_aud_26_no_listed_audience_keeps_pre_audience_routes() throws Exception {
        run("internal", false, context -> {
            assertNull(context.getStartupFailure());
            assertEquals(404, get(context, "/sample/shared", true).statusCode());
            assertEquals(404, get(context, "/mobile/sample/shared", true).statusCode());
            assertTrue(context.getBeansOfType(AudienceRequestMatcher.class).isEmpty());
        });
        run("internal", false, context -> {
            assertNull(context.getStartupFailure());
            assertEquals(200, get(context, "/sample/shared", true).statusCode());
            assertEquals(404, get(context, "/mobile/sample/shared", true).statusCode());
            assertTrue(context.getBeansOfType(AudienceRequestMatcher.class).isEmpty());
        }, "topolith.modules.sample.expose.enabled=true");
        run("loopback", false, context -> {
            assertNull(context.getStartupFailure());
            assertEquals(200, get(context, "/sample/shared", true).statusCode());
            assertEquals(404, get(context, "/mobile/sample/shared", true).statusCode());
            assertTrue(context.getBeansOfType(AudienceRequestMatcher.class).isEmpty());
        });
    }
}
