package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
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
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import io.github.rey5137.topolith.spring.boot.errorfixture.host.ErrorHost;
import io.github.rey5137.topolith.spring.boot.errorfixture.host.ThreadCarrier;
import io.github.rey5137.topolith.spring.boot.errorfixture.host.ThreadTenant;
import io.github.rey5137.topolith.spring.boot.audiencefixture.classification.api.Routes;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(OutputCaptureExtension.class)
class AudienceStartupTest {
    private static final String ROOT = "io.github.rey5137.topolith.spring.boot.audiencefixture.";
    @TempDir
    Path root;

    @Configuration(proxyBeanMethods = false)
    static class MarkProbe implements WebMvcConfigurer {
        @Bean
        HostCall hostCall(Routes routes) { return new HostCall(routes); }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    response.setHeader("X-Marked", Boolean.toString(
                            request.getAttribute(RouteMark.class.getName() + ".handler") != null));
                    return true;
                }
            });
        }
    }

    @RestController
    static class HostCall {
        private final Routes routes;

        HostCall(Routes routes) { this.routes = routes; }

        @GetMapping("/host/wire")
        String call() { return routes.contract(); }
    }

    static class Interceptors extends InterceptorRegistry {
        HandlerInterceptor first() { return (HandlerInterceptor) getInterceptors().get(0); }
    }

    private static HttpResponse<String> wireRequest(AssertableWebApplicationContext context, String route,
            String action) throws Exception {
        return wireRequest(context, route, action, "acme", "alice", "value");
    }

    private static HttpResponse<String> wireRequest(AssertableWebApplicationContext context, String route,
            String action, String tenant, String mdc, String carrier) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + ProviderErrorsTest.port(context) + (route.startsWith("/") ? route : "/sample/wire/" + route)))
                .timeout(Duration.ofSeconds(10))
                .header("Topolith-Tenant", tenant).header("Topolith-Mdc-user.id", mdc)
                .header("Topolith-Context-example", carrier).header("Authorization", "Bearer secret")
                .header("X-Action", action).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void ac_aud_04_mixed_controller_keeps_wire_only_on_non_audience_routes(CapturedOutput output) throws Exception {
        descriptor("classification", Set.of("mobile"));
        otherDescriptor();
        CallObservationTest.Recorder recorder = new CallObservationTest.Recorder();
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class, MarkProbe.class)
                    .withBean(TenantContext.class, ThreadTenant::new)
                    .withBean(ContextCarrier.class, ThreadCarrier::new)
                    .withBean(ObservationRegistry.class, recorder::registry)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "spring.profiles.active=wire", "topolith.modules.other.mode=internal",
                            "topolith.context.mdc-keys=user.id", "topolith.modules.sample.mode=internal",
                            "topolith.modules.sample.expose.enabled=true")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        HttpResponse<String> audience = wireRequest(context, "audience", "read");
                        assertEquals(200, audience.statusCode());
                        assertEquals("null|null|null", audience.body());
                        assertEquals("false", audience.headers().firstValue("X-Marked").orElseThrow());
                        assertTrue(audience.headers().firstValue("Topolith-Module").isEmpty());
                        assertFalse(output.getOut().contains("TL0046"));
                        assertEquals(List.of(), recorder.calls());
                        HttpResponse<String> contract = wireRequest(context, "contract", "read");
                        assertEquals(200, contract.statusCode());
                        assertEquals("acme|alice|value", contract.body());
                        assertEquals("true", contract.headers().firstValue("X-Marked").orElseThrow());
                        assertEquals("sample", contract.headers().firstValue("Topolith-Module").orElseThrow());
                        assertTrue(output.getOut().contains("TL0046"));
                        assertEquals(List.of(), recorder.calls());
                        for (String[] headers : List.of(new String[] {"%zz", "alice", "value"},
                                new String[] {"acme", "%zz", "value"}, new String[] {"acme", "alice", "%zz"})) {
                            assertEquals(200, wireRequest(context, "audience", "read",
                                    headers[0], headers[1], headers[2]).statusCode());
                            assertEquals(400, wireRequest(context, "contract", "read",
                                    headers[0], headers[1], headers[2]).statusCode());
                        }
                        HttpResponse<String> plain = wireRequest(context, "plain", "read");
                        assertEquals("acme|alice|value", plain.body());
                        assertEquals("true", plain.headers().firstValue("X-Marked").orElseThrow());
                        assertEquals("sample", plain.headers().firstValue("Topolith-Module").orElseThrow());
                        HttpResponse<String> call = wireRequest(context, "audience", "call");
                        assertEquals("other", call.body());
                        assertEquals(1, recorder.calls().size());
                        assertEquals("other", recorder.calls().get(0).getLowCardinalityKeyValue("module.id")
                                .getValue());
                        assertEquals("sample", recorder.calls().get(0).getLowCardinalityKeyValue("caller.module")
                                .getValue());
                        recorder.clear();
                        HttpResponse<String> hostCall = wireRequest(context, "/host/wire", "read");
                        assertEquals("null|null|null", hostCall.body());
                        assertEquals(1, recorder.calls().size());
                        HttpResponse<String> audienceFailure = wireRequest(context, "audience", "fail");
                        assertEquals(418, audienceFailure.statusCode());
                        assertEquals("host error", audienceFailure.body());
                        HttpResponse<String> contractFailure = wireRequest(context, "contract", "fail");
                        assertEquals(503, contractFailure.statusCode());
                        assertTrue(contractFailure.body().contains("ModuleUnavailableException"));
                        assertFalse(contractFailure.body().contains("secret"));
                        HttpResponse<String> plainFailure = wireRequest(context, "plain", "fail");
                        assertEquals(503, plainFailure.statusCode());
                        assertTrue(plainFailure.body().contains("ModuleUnavailableException"));
                        RequestMappingHandlerMapping mapping = context.getBean("requestMappingHandlerMapping",
                                RequestMappingHandlerMapping.class);
                        HandlerMethod contractHandler = mapping.getHandlerMethods().values().stream()
                                .filter(handler -> handler.getBeanType().getSimpleName().equals("Wire"))
                                .filter(handler -> handler.getMethod().getName().equals("contract")).findFirst()
                                .orElseThrow();
                        HandlerMethod audienceHandler = mapping.getHandlerMethods().values().stream()
                                .filter(handler -> handler.getBeanType().getSimpleName().equals("Wire"))
                                .filter(handler -> handler.getMethod().getName().equals("audience")).findFirst()
                                .orElseThrow();
                        HandlerMethod asyncHandler = mapping.getHandlerMethods().values().stream()
                                .filter(handler -> handler.getBeanType().getSimpleName().equals("Wire"))
                                .filter(handler -> handler.getMethod().getName().equals("async")).findFirst()
                                .orElseThrow();
                        Interceptors interceptors = new Interceptors();
                        context.getBean(ExposureConfiguration.class).addInterceptors(interceptors);
                        HandlerInterceptor interceptor = interceptors.first();
                        MockHttpServletRequest nested = new MockHttpServletRequest();
                        nested.addHeader("Topolith-Tenant", "outer");
                        MockHttpServletResponse nestedResponse = new MockHttpServletResponse();
                        assertTrue(interceptor.preHandle(nested, nestedResponse, contractHandler));
                        assertEquals("outer", ThreadTenant.tenant());
                        assertTrue(interceptor.preHandle(nested, nestedResponse, audienceHandler));
                        interceptor.afterCompletion(nested, nestedResponse, audienceHandler, null);
                        assertEquals("outer", ThreadTenant.tenant());
                        assertTrue(interceptor.preHandle(nested, nestedResponse, asyncHandler));
                        ((AsyncHandlerInterceptor) interceptor).afterConcurrentHandlingStarted(
                                nested, nestedResponse, asyncHandler);
                        assertEquals("outer", ThreadTenant.tenant());
                        interceptor.afterCompletion(nested, nestedResponse, contractHandler, null);
                        assertNull(ThreadTenant.tenant());
                    });
        }
    }

    @Test
    void ac_aud_04_foreign_definition_keeps_class_owned_wire(CapturedOutput output) throws Exception {
        descriptor("foreign", Set.of());
        otherDescriptor();
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withBean(TenantContext.class, ThreadTenant::new)
                    .withBean(ContextCarrier.class, ThreadCarrier::new)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "spring.profiles.active=foreign", "topolith.context.mdc-keys=user.id",
                            "topolith.modules.sample.mode=internal", "topolith.modules.sample.expose.enabled=true",
                            "topolith.modules.other.mode=internal")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        RequestMappingHandlerMapping mapping = context.getBean("requestMappingHandlerMapping",
                                RequestMappingHandlerMapping.class);
                        HandlerMethod handler = mapping.getHandlerMethods().values().stream()
                                .filter(h -> h.getBeanType().getSimpleName().equals("ForeignController"))
                                .findFirst().orElseThrow();
                        assertEquals(HandlerClassification.Kind.HOST,
                                context.getBean(ListedContractRoutes.class).classification(handler).kind());
                        HttpResponse<String> response = wireRequest(context, "/sample/foreign", "read");
                        assertEquals(200, response.statusCode());
                        assertEquals("acme|alice|value", response.body());
                        assertEquals("sample", response.headers().firstValue("Topolith-Module").orElseThrow());
                        assertTrue(output.getOut().contains("TL0046"));
                        HttpResponse<String> failure = wireRequest(context, "/sample/foreign", "fail");
                        assertEquals(503, failure.statusCode());
                        assertTrue(failure.body().contains("ModuleUnavailableException"));
                        assertFalse(failure.body().contains("secret"));
                        Interceptors interceptors = new Interceptors();
                        context.getBean(ExposureConfiguration.class).addInterceptors(interceptors);
                        MockHttpServletRequest request = new MockHttpServletRequest();
                        MockHttpServletResponse result = new MockHttpServletResponse();
                        assertTrue(interceptors.first().preHandle(request, result, handler));
                        assertTrue(request.getAttribute(RouteMark.class.getName() + ".handler") != null);
                        interceptors.first().afterCompletion(request, result, handler, null);
                    });
        }
    }

    @Test
    void ac_aud_04_audience_ignores_tenant_when_host_has_no_tenant_context(CapturedOutput output) throws Exception {
        descriptor("classification", Set.of("mobile"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class, MarkProbe.class)
                    .withBean(ContextCarrier.class, ThreadCarrier::new)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "spring.profiles.active=wire", "topolith.modules.sample.mode=internal",
                            "topolith.modules.sample.expose.enabled=true")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(200, wireRequest(context, "audience", "read").statusCode());
                        assertFalse(output.getOut().contains("TL0039"));
                        assertFalse(output.getOut().contains("TL0046"));
                        assertEquals(500, wireRequest(context, "contract", "read").statusCode());
                        assertTrue(output.getOut().contains("TL0039"));
                        assertTrue(output.getOut().contains("TL0046"));
                    });
        }
    }

    @Test
    void ac_aud_04_audience_only_controller_does_not_implement_contract() throws Exception {
        classification("audienceonly", "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0044, "contract"));
    }

    private void run(String fixture, Set<String> audiences, String mode,
            ContextConsumer<AssertableWebApplicationContext> check) throws Exception {
        descriptor(fixture, audiences);
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.sample.mode=" + mode,
                            "topolith.modules.sample.remote.url=http://localhost:1")
                    .run(check);
        }
    }

    private void descriptor(String fixture, Set<String> audiences) throws IOException {
        Path file = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName(ROOT + fixture)
                    .apiPackages(List.of(ROOT + fixture + ".api"))
                    .provides(fixture.equals("classification")
                            ? Set.of(ROOT + "classification.api.Routes") : Set.of())
                    .apiVersion("1.0.0").audiences(audiences).build(), out);
        }
        copyFixture(fixture);
    }

    private void otherDescriptor() throws IOException {
        Path file = root.resolve("META-INF/topolith/modules/other.properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder("other").packageName(ROOT + "other")
                    .apiPackages(List.of(ROOT + "other.api")).provides(Set.of(ROOT + "other.api.OtherRoutes"))
                    .apiVersion("1.0.0").build(), out);
        }
        copyFixture("other");
    }

    private void copyFixture(String fixture) throws IOException {
        Path source = Path.of(java.net.URI.create(
                AudienceStartupTest.class.getProtectionDomain().getCodeSource().getLocation().toString()));
        Path relative = Path.of((ROOT + fixture).replace('.', '/'));
        try (var files = Files.walk(source.resolve(relative))) {
            for (Path entry : files.filter(Files::isRegularFile).toList()) {
                if (entry.getFileName().toString().equals("TestOnlyController.class")
                        || entry.getFileName().toString().equals("MissingDependency.class")) {
                    continue;
                }
                Path target = root.resolve(source.relativize(entry));
                Files.createDirectories(target.getParent());
                Files.copy(entry, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private void reactive(ContextConsumer<org.springframework.boot.test.context.assertj.AssertableReactiveWebApplicationContext> check,
            String... properties) throws Exception {
        descriptor("classification", Set.of("mobile"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ReactiveWebApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "spring.profiles.active=local",
                            "topolith.modules.sample.mode=internal")
                    .withPropertyValues(properties).run(check);
        }
    }

    @Test
    void ac_aud_26_a_listed_audience_of_an_internal_module_on_a_reactive_host_fails_with_tl0028() throws Exception {
        reactive(context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0028, "mobile",
                "audience routes need Spring MVC"), "topolith.audiences.mobile.path=/m");
    }

    @Test
    void ac_aud_26_an_exposed_module_keeps_its_own_tl0028_message_before_the_audience_one() throws Exception {
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        reactive(context -> failure.set(context.getStartupFailure()), "topolith.audiences.mobile.path=/m",
                "topolith.modules.sample.expose.enabled=true");
        var thrown = LoopbackTest.fails(failure.get(), TopolithCode.TL0028, "are exposed or loopback");
        assertFalse(thrown.getMessage().contains("audience routes"), thrown.getMessage());
    }

    @Test
    void ac_aud_26_reactive_hosts_listing_no_mapped_audience_stay_green() throws Exception {
        reactive(context -> assertNull(context.getStartupFailure()));
        reactive(context -> assertNull(context.getStartupFailure()), "topolith.modules.sample.mode=none",
                "topolith.audiences.mobile.path=/m");
    }

    private void classification(String profile, String mode, ContextConsumer<AssertableWebApplicationContext> check)
            throws Exception {
        classification(profile, mode, mode.equals("internal"), check);
    }

    private void classification(String profile, String mode, boolean exposed,
            ContextConsumer<AssertableWebApplicationContext> check) throws Exception {
        descriptor("classification", Set.of("mobile"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "spring.profiles.active=" + profile, "topolith.modules.sample.mode=" + mode,
                            "topolith.modules.sample.expose.enabled=" + exposed)
                    .run(check);
        }
    }

    @Test
    void ac_aud_02_direct_and_class_audiences_on_contract_fail() throws Exception {
        for (String profile : List.of("direct", "inherited", "interface", "package")) {
            classification(profile, "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                    TopolithCode.TL0049, "contract", "mobile"));
        }
    }

    @Test
    void ac_aud_05_unhandled_audience_warns_even_with_inapplicable_advice(CapturedOutput output) throws Exception {
        classification("unhandled", "internal", context -> assertNull(context.getStartupFailure()));
        assertTrue(output.getOut().contains("TL0061"));
        assertTrue(output.getOut().contains("mobile"));
        assertTrue(output.getOut().contains("audience"));
        assertFalse(output.getOut().contains("TL0051"));
    }

    @Test
    void ac_aud_05_applicable_advice_handles_unavailable(CapturedOutput output) throws Exception {
        classification("advice", "internal", context -> assertNull(context.getStartupFailure()));
        assertFalse(output.getOut().contains("TL0061"));
    }

    @Test
    void ac_aud_05_exception_handlers_on_non_mixed_controllers_do_not_warn(CapturedOutput output) throws Exception {
        classification("contractonly", "internal", context -> assertNull(context.getStartupFailure()));
        classification("audienceonly", "internal", false, context -> assertNull(context.getStartupFailure()));
        assertFalse(output.getOut().contains("TL0051"));
        assertFalse(output.getOut().contains("TL0061"));
    }

    @Test
    void ac_aud_05_mixed_controller_warns_and_its_handler_handles_unavailable(CapturedOutput output)
            throws Exception {
        classification("local", "internal", context -> assertNull(context.getStartupFailure()));
        assertTrue(output.getOut().contains("TL0051"));
        assertFalse(output.getOut().contains("TL0061"));
    }

    @Test
    void ac_aud_02_empty_method_audience_opts_out_of_class_audience() throws Exception {
        classification("mixed", "internal", context -> {
            assertNull(context.getStartupFailure());
            ListedContractRoutes registry = context.getBean(ListedContractRoutes.class);
            RequestMappingHandlerMapping mapping = context.getBean("requestMappingHandlerMapping",
                    RequestMappingHandlerMapping.class);
            var handlers = mapping.getHandlerMethods().values();
            for (var entry : java.util.Map.of("contract", HandlerClassification.Kind.CONTRACT,
                    "audience", HandlerClassification.Kind.AUDIENCE, "plain", HandlerClassification.Kind.PLAIN_MODULE,
                    "fail", HandlerClassification.Kind.HOST).entrySet()) {
                var handler = handlers.stream().filter(h -> h.getMethod().getName().equals(entry.getKey()))
                        .findFirst().orElseThrow();
                HandlerClassification actual = registry.classification(handler);
                assertEquals(entry.getValue(), actual.kind(), entry.getKey());
                assertEquals(actual, registry.classification(handler.createWithResolvedBean()));
                if (entry.getValue() == HandlerClassification.Kind.AUDIENCE) {
                    assertEquals(Set.of("mobile"), actual.audiences());
                }
            }
        });
    }

    @Test
    void ac_aud_05_none_module_produces_no_classification_warnings(CapturedOutput output) throws Exception {
        classification("local", "none", context -> assertNull(context.getStartupFailure()));
        assertFalse(output.getOut().contains("TL0051"));
        assertFalse(output.getOut().contains("TL0061"));
    }

    @Test
    void ac_aud_24_ignores_classes_outside_the_descriptor_root() throws Exception {
        assertTrue(getClass().getClassLoader().getResource(
                (ROOT + "rootfilter.TestOnlyController").replace('.', '/') + ".class") != null);
        run("rootfilter", Set.of("module"), "internal", context -> assertNull(context.getStartupFailure()));
        assertFalse(Files.exists(root.resolve((ROOT + "rootfilter.TestOnlyController").replace('.', '/') + ".class")));
    }

    @Test
    void ac_aud_24_reads_the_descriptor_jar_root() throws Exception {
        descriptor("rootfilter", Set.of("module"));
        List<Path> entries;
        try (var files = Files.walk(root)) {
            entries = files.filter(Files::isRegularFile).toList();
        }
        Path jar = root.resolve("fixture.jar");
        try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            Set<String> directories = new java.util.HashSet<>();
            for (Path entry : entries) {
                Path parent = root.relativize(entry).getParent();
                while (parent != null) {
                    String name = parent.toString().replace('\\', '/') + "/";
                    if (directories.add(name)) {
                        out.putNextEntry(new java.util.jar.JarEntry(name));
                        out.closeEntry();
                    }
                    parent = parent.getParent();
                }
                out.putNextEntry(new java.util.jar.JarEntry(root.relativize(entry).toString().replace('\\', '/')));
                Files.copy(entry, out);
                out.closeEntry();
            }
        }
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(jar)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> assertNull(context.getStartupFailure()));
        }
    }

    @Test
    void ac_aud_24_inherited_interface_precedes_superclass_and_matches_handler() throws Exception {
        run("hierarchy", Set.of("interface", "inherited", "base-own"), "internal",
                context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_aud_24_skips_classes_with_absent_optional_dependencies() throws Exception {
        descriptor("optional", Set.of("module"));
        try (FilteredClassLoader filtered = new FilteredClassLoader(ROOT + "optional");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> assertNull(context.getStartupFailure()));
            Class<?> optional = Class.forName(ROOT + "optional.OptionalConfiguration", false, loader);
            assertThrows(NoClassDefFoundError.class, optional::getDeclaredMethods);
            Class<?> annotated = Class.forName(ROOT + "optional.BrokenAnnotatedClass", false, loader);
            assertThrows(NoClassDefFoundError.class, annotated::getDeclaredMethods);
            Class<?> inherited = Class.forName(ROOT + "optional.BrokenInheritedClass", false, loader);
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> org.springframework.util.ReflectionUtils.getUniqueDeclaredMethods(inherited));
            assertTrue(failure.getCause() instanceof NoClassDefFoundError);
        }
    }

    @Test
    void ac_aud_01_declarations_replace_each_other_and_empty_opts_out() throws Exception {
        run("good", Set.of("package", "class", "meta", "mobile", "web"), "internal",
                context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_aud_01_invalid_name_fails_with_tl0050() throws Exception {
        run("badname", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "Invalid", "AlsoInvalid", "helper"));
    }

    @Test
    void ac_aud_01_invalid_class_and_package_names_fail_with_tl0050() throws Exception {
        run("badclass", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "BadClass"));
        run("badpackage", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "BadPackage"));
    }

    @Test
    void ac_aud_01_invalid_name_in_plain_application_context_fails_with_tl0050() throws Exception {
        descriptor("badname", Set.of());
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0050, "Invalid"));
        }
    }

    @Test
    void ac_aud_01_invalid_name_without_spring_mvc_fails_with_tl0050() throws Exception {
        descriptor("badname", Set.of());
        try (FilteredClassLoader filtered = new FilteredClassLoader("org.springframework.web.servlet");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0050, "Invalid"));
        }
    }

    @Test
    void ac_aot_07_aot_host_without_spring_mvc_skips_the_runtime_class_scan() throws Exception {
        descriptor("badname", Set.of());
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("modes", Map.of("topolith.modules.sample.mode", "internal")));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            TopologyResolver.Resolution resolution = TopologyResolver.resolve(null, environment, loader);
            DefaultListableBeanFactory jvm = new DefaultListableBeanFactory();
            jvm.setBeanClassLoader(loader);
            jvm.registerSingleton(TopologyResolver.RESOLUTION_BEAN, resolution);
            // The same scan root fails on the JVM, so the generated host passing below means it skipped the scan.
            TopolithException failure = assertThrows(TopolithException.class, () -> AudienceWithoutMvcConfiguration
                    .topolithAudienceWithoutMvc(jvm).afterSingletonsInstantiated());
            assertEquals(List.of(TopolithCode.TL0050), failure.diagnostics().stream().map(d -> d.code()).distinct()
                    .toList(), failure.getMessage());
            DefaultListableBeanFactory aot = new DefaultListableBeanFactory();
            aot.setBeanClassLoader(loader);
            aot.registerSingleton(TopologyResolver.RESOLUTION_BEAN, resolution);
            aot.registerSingleton(RecordedTopology.BEAN_NAME, new RecordedTopology(Map.of(), Set.of(), Map.of(),
                    Map.of(), Map.of(), Map.of(), Map.of()));
            assertDoesNotThrow(() -> AudienceWithoutMvcConfiguration.topolithAudienceWithoutMvc(aot)
                    .afterSingletonsInstantiated());
        }
    }

    @Test
    void ac_aud_03_non_handler_method_fails_with_tl0050() throws Exception {
        run("nonhandler", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "helper"));
    }

    @Test
    void ac_aud_03_package_without_handler_fails_with_tl0050() throws Exception {
        run("handlerfree", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "package", "no owned handler"));
    }

    @Test
    void ac_aud_03_controller_from_another_package_is_not_owned() throws Exception {
        run("unowned", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "OutsideController", "not owned"));
    }

    @Test
    void ac_aud_24_descriptor_mismatch_reports_both_sets() throws Exception {
        run("good", Set.of("wrong"), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0060, "[wrong]", "[class, meta, mobile, package, web]"));
    }

    @Test
    void ac_aud_24_collects_descriptor_mismatch_with_placement_failure() throws Exception {
        run("nonhandler", Set.of("wrong"), "internal", context -> {
            var failure = LoopbackTest.failure(context.getStartupFailure());
            assertEquals(List.of(TopolithCode.TL0050, TopolithCode.TL0060),
                    failure.diagnostics().stream().map(d -> d.code()).distinct().toList());
            assertTrue(failure.getMessage().contains("helper"));
            assertTrue(failure.getMessage().contains("descriptor audiences [wrong] differ from class audiences []"));
        });
    }

    @Test
    void ac_aud_03_and_24_plain_context_checks_handlers_and_descriptor() throws Exception {
        for (String fixture : List.of("nonhandler", "handlerfree", "good")) {
            descriptor(fixture, fixture.equals("good") ? Set.of("wrong") : Set.of());
            try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
                new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                        .withBean(RequestMappingHandlerMapping.class)
                        .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                        .run(context -> LoopbackTest.fails(context.getStartupFailure(),
                                fixture.equals("good") ? TopolithCode.TL0060 : TopolithCode.TL0050,
                                fixture.equals("good") ? "wrong" : "handler"));
            }
        }
    }

    @Test
    void ac_aud_24_good_module_starts_without_mapping_or_with_proxy() throws Exception {
        descriptor("good", Set.of("package", "class", "meta", "mobile", "web"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        assertTrue(java.lang.reflect.Proxy.isProxyClass(context.getBean(Runnable.class).getClass()));
                    });
        }
        try (FilteredClassLoader filtered = new FilteredClassLoader("org.springframework.web.servlet");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        assertTrue(java.lang.reflect.Proxy.isProxyClass(context.getBean(Runnable.class).getClass()));
                    });
        }
    }

    @Test
    void ac_aud_24_inactive_profile_and_inherited_interface_audience_match_descriptor() throws Exception {
        run("profiled", Set.of("interface", "own", "profile"), "internal",
                context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_aud_03_host_controller_with_audience_fails_with_tl0050() throws Exception {
        descriptor("good", Set.of("package", "class", "meta", "mobile", "web"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withBean(HostAudienceController.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.sample.mode=internal")
                    .run(context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0050,
                            "HostAudienceController", "not owned"));
        }
    }

    @org.springframework.web.bind.annotation.RestController
    @io.github.rey5137.topolith.contract.Audience("admin")
    static class HostAudienceController {
        @org.springframework.web.bind.annotation.GetMapping("/host/audience")
        String route() {
            return "host";
        }
    }

    @Test
    void ac_aud_03_none_and_external_modules_are_not_checked() throws Exception {
        for (String mode : List.of("none", "external")) {
            run("badname", Set.of(), mode, context -> assertNull(context.getStartupFailure(), mode));
        }
    }

    @Test
    void ac_aud_03_none_and_external_modules_without_spring_mvc_are_not_checked() throws Exception {
        descriptor("badname", Set.of());
        try (FilteredClassLoader filtered = new FilteredClassLoader("org.springframework.web.servlet");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            for (String mode : List.of("none", "external")) {
                new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                        .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=" + mode,
                                "topolith.modules.sample.remote.url=http://localhost:1")
                        .run(context -> assertNull(context.getStartupFailure(), mode));
            }
        }
    }
}
