package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.errorfixture.separate.PlainDataSource;
import io.github.rey5137.topolith.spring.boot.errorfixture.separate.PlainHttp;
import io.github.rey5137.topolith.spring.boot.errorfixture.separate.api.PlainContract;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

import static io.github.rey5137.topolith.spring.boot.Fixtures.ERRORS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What generated imports and bean definitions fix at build time is drift-checked at startup (D-188). */
@CompileWithForkedClassLoader
public class TopologyAotWiringTest {
    private static final String ID = "separate";
    private static final String MAPPING = "topolith.modules." + ID + ".remote.http-interface."
            + PlainContract.class.getName();
    private static final String PARTNER = "topolith.audiences.partner.";

    @TempDir
    Path temp;

    /** Mapped interfaces outside the module's package: generated code reaches them from another class loader. */
    public interface Mapped extends PlainContract {
        @Override
        @GetExchange("/find")
        String find(@RequestParam("value") String value);
    }

    public interface Remapped extends PlainContract {
        @Override
        @GetExchange("/lookup")
        String find(@RequestParam("value") String value);
    }

    @Test
    void ac_aot_02_changed_audience_path_fails_with_tl0063() throws IOException {
        drift(Map.of(PARTNER + "path", "/partner"), Map.of(PARTNER + "path", "/p2"),
                "audience 'partner'", "path recorded '/partner'", "runtime '/p2'");
    }

    @Test
    void ac_aot_02_runtime_only_audience_fails_with_tl0063() throws IOException {
        drift(Map.of(PARTNER + "path", "/partner"), Map.of("topolith.audiences.mobile.path", "/mobile"),
                "audience 'mobile'", "path recorded '<absent>'", "runtime '/mobile'");
    }

    @Test
    void ac_aot_02_gateway_enabled_flipped_on_fails_with_tl0063() throws IOException {
        drift(Map.of(PARTNER + "path", "/partner"), Map.of(PARTNER + "gateway.enabled", "true"),
                "audience 'partner'", "gateway.enabled recorded 'false'", "runtime 'true'");
    }

    @Test
    void ac_aot_02_gateway_enabled_flipped_off_fails_with_tl0063() throws IOException {
        drift(Map.of(PARTNER + "path", "/partner", PARTNER + "gateway.enabled", "true"),
                Map.of(PARTNER + "gateway.enabled", "false"),
                "audience 'partner'", "gateway.enabled recorded 'true'", "runtime 'false'");
    }

    @Test
    void ac_aot_02_changed_served_client_prefix_fails_with_tl0063() throws IOException {
        drift(Map.of(PARTNER + "path", "/partner", PARTNER + "gateway.enabled", "true",
                        PARTNER + "gateway.path", "/gw"), Map.of(PARTNER + "gateway.path", "/gw2"),
                "audience 'partner' module 'separate'", "gateway client prefix recorded '/gw/separate'",
                "runtime '/gw2/separate'");
    }

    @Test
    void ac_aot_02_changed_http_interface_mapping_fails_with_tl0063() throws IOException {
        drift(Map.of(), Map.of(MAPPING, Remapped.class.getName()), "module 'separate'",
                "remote.http-interface recorded '{" + PlainContract.class.getName() + "=" + Mapped.class.getName()
                        + "}'", "runtime '{" + PlainContract.class.getName() + "=" + Remapped.class.getName() + "}'");
    }

    @Test
    void ac_aot_02_jvm_descriptor_api_version_changed_fails_with_tl0063() throws IOException {
        generated(Map.of(), values -> { }, root -> {
            api(root, "1.1.0");
            return List.of(root);
        }, runtime -> failure(runtime, "module 'separate'", "descriptor content", "api-version=1.0.0",
                "api-version=1.1.0"));
    }

    @Test
    void ac_desc_08_ac_aot_02_jvm_differing_second_descriptor_copy_fails_with_tl0006() throws IOException {
        Path second = Fixtures.dir(temp, "second");
        module(second, "2.0.0");
        generated(Map.of(), values -> { }, root -> List.of(root, second), runtime -> {
            TopolithException failure = topolith(runtime.getStartupFailure());
            assertEquals(List.of(TopolithCode.TL0006), failure.diagnostics().stream().map(d -> d.code()).toList(),
                    failure.getMessage());
            String descriptor = DescriptorDiscovery.MODULES + ID + ".properties";
            assertTrue(failure.getMessage().contains("/module/" + descriptor), failure.getMessage());
            assertTrue(failure.getMessage().contains("/second/" + descriptor), failure.getMessage());
            assertTrue(failure.getMessage().contains("'separate'"), failure.getMessage());
        });
    }

    @Test
    void ac_aot_02_unchanged_audiences_and_mappings_start_the_generated_host() throws IOException {
        generated(Map.of(PARTNER + "path", "/partner"), values -> { },
                root -> List.of(root), runtime -> {
                    assertNull(runtime.getStartupFailure(), () -> "" + runtime.getStartupFailure());
                    assertNotNull(runtime.getBean(PlainContract.class));
                    RecordedTopology recorded = runtime.getBean(RecordedTopology.class);
                    assertEquals(Map.of("partner", "/partner"), recorded.audiencePaths());
                    assertEquals(Map.of(ID, Map.of(PlainContract.class.getName(), Mapped.class.getName())),
                            recorded.httpInterfaces());
                    assertTrue(recorded.gateways().isEmpty());
                });
    }

    @Test
    void ac_aot_02_mapping_inside_the_module_package_starts_the_generated_host() throws IOException {
        String client = ID + "#" + PlainHttp.class.getName();
        generated(Map.of(MAPPING, PlainHttp.class.getName()), values -> { }, root -> List.of(root), runtime -> {
            assertNull(runtime.getStartupFailure(), () -> "" + runtime.getStartupFailure());
            assertNotNull(runtime.getBean(PlainContract.class));
            // Generated code keeps the group, so TL0007 still tells the client from a bean the module declares.
            assertEquals(ID, runtime.getBeanFactory().getBeanDefinition(client)
                    .getAttribute(ExternalClientAotProcessor.GROUP_ATTRIBUTE));
        });
    }

    @Test
    void ac_aot_02_module_bean_beside_the_mapped_interface_still_fails_with_tl0007() throws IOException {
        // The shape generated code registers for any bean: an instance supplier and no attributes.
        RootBeanDefinition store = new RootBeanDefinition(PlainDataSource.class);
        store.setInstanceSupplier(PlainDataSource::new);
        generated(Map.of(MAPPING, PlainHttp.class.getName()), values -> { }, root -> List.of(root),
                runtime -> runtime.registerBeanDefinition("plainDataSource", store), runtime -> {
                    TopolithException failure = topolith(runtime.getStartupFailure());
                    assertEquals(List.of(TopolithCode.TL0007), failure.diagnostics().stream().map(d -> d.code())
                            .toList(), failure.getMessage());
                    assertTrue(failure.getMessage().contains("bean 'plainDataSource' declared by module 'separate'"),
                            failure.getMessage());
                    assertFalse(failure.getMessage().contains(ID + "#"), failure.getMessage());
                });
    }

    @Test
    void ac_aot_02_unchanged_gateway_passes_the_drift_check() throws IOException {
        // Without the gateway module the generated host stops at its dependency check (TL0056), after the drift check.
        generated(Map.of(PARTNER + "path", "/partner", PARTNER + "gateway.enabled", "true",
                PARTNER + "gateway.path", "/gw"), values -> { }, root -> List.of(root), runtime -> {
                    TopolithException failure = topolith(runtime.getStartupFailure());
                    assertFalse(failure.diagnostics().isEmpty());
                    failure.diagnostics().forEach(d -> assertEquals(TopolithCode.TL0056, d.code(), d.toString()));
                });
    }

    @Test
    void ac_aot_06_none_module_records_no_gateway_route_or_mapping() throws IOException {
        Path root = Fixtures.dir(temp, "none");
        module(root, "1.0.0");
        api(root, "1.0.0");
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("none", Map.of(
                "topolith.modules." + ID + ".mode", "none", PARTNER + "path", "/partner",
                PARTNER + "gateway.enabled", "true")));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            RecordedTopology recorded = AotTopologySettings.capture(
                    TopologyResolver.resolve(null, environment, loader), environment);
            assertEquals(Map.of(ID, "none"), recorded.modes());
            // The gateway still decides imports, so the audience is recorded, but not the none module (INV-2).
            assertEquals(Map.of("partner", Map.of()), recorded.gateways());
            assertEquals(Map.of("partner", "/partner"), recorded.audiencePaths());
            assertTrue(recorded.httpInterfaces().isEmpty());
            assertTrue(recorded.audiences().isEmpty());
        }
    }

    @Test
    void ac_aot_06_none_module_keeps_no_http_service_group_attribute() throws IOException {
        Path root = Fixtures.dir(temp, "group");
        module(root, "1.0.0");
        api(root, "1.0.0");
        String client = ID + "#" + PlainHttp.class.getName();
        for (String mode : List.of("none", "internal", "external")) {
            StandardEnvironment environment = new StandardEnvironment();
            Map<String, Object> values = new HashMap<>(Map.of("topolith.modules." + ID + ".mode", mode,
                    "topolith.modules." + ID + ".remote.url", "http://localhost:1"));
            if (mode.equals("external")) {
                values.put(MAPPING, PlainHttp.class.getName());
            }
            environment.getPropertySources().addFirst(new MapPropertySource(mode, values));
            try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
                DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
                factory.registerSingleton(TopologyResolver.RESOLUTION_BEAN,
                        TopologyResolver.resolve(null, environment, loader));
                RootBeanDefinition definition = new RootBeanDefinition(PlainHttp.class);
                definition.setAttribute(ExternalClientAotProcessor.GROUP_ATTRIBUTE, ID);
                factory.registerBeanDefinition(client, definition);
                assertEquals(mode.equals("external"), new ExternalClientAotProcessor()
                        .processAheadOfTime(RegisteredBean.of(factory, client)) != null, mode);
            }
        }
    }

    private void drift(Map<String, Object> build, Map<String, Object> runtime, String... details)
            throws IOException {
        generated(build, values -> values.putAll(runtime), root -> List.of(root),
                context -> failure(context, details));
    }

    private static void failure(AssertableApplicationContext runtime, String... details) {
        TopolithException failure = topolith(runtime.getStartupFailure());
        assertEquals(List.of(TopolithCode.TL0063), failure.diagnostics().stream().map(d -> d.code()).toList(),
                failure.getMessage());
        for (String detail : details) {
            assertTrue(failure.getMessage().contains(detail), failure.getMessage());
        }
    }

    private static TopolithException topolith(Throwable failure) {
        while (failure != null && !(failure instanceof TopolithException)) {
            failure = failure.getCause();
        }
        assertNotNull(failure);
        return (TopolithException) failure;
    }

    private interface RuntimeRoots {
        List<Path> change(Path root) throws IOException;
    }

    private void generated(Map<String, Object> settings, Consumer<Map<String, Object>> runtimeSettings,
            RuntimeRoots roots, Consumer<AssertableApplicationContext> check) throws IOException {
        generated(settings, runtimeSettings, roots, runtime -> { }, check);
    }

    private void generated(Map<String, Object> settings, Consumer<Map<String, Object>> runtimeSettings,
            RuntimeRoots roots, Consumer<GenericApplicationContext> runtimeBeans,
            Consumer<AssertableApplicationContext> check) throws IOException {
        Map<String, Object> properties = new HashMap<>(Map.of("spring.cloud.refresh.enabled", "false",
                "spring.liquibase.enabled", "false", "topolith.modules." + ID + ".mode", "external",
                "topolith.modules." + ID + ".remote.url", "http://localhost:1", MAPPING, Mapped.class.getName()));
        properties.putAll(settings);
        Path root = Fixtures.dir(temp, "module");
        module(root, "1.0.0");
        api(root, "1.0.0");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", properties));
            build.register(TopologyAotTest.Host.class);
            TestGenerationContext generation = new TestGenerationContext(TopologyAotWiringTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            Map<String, Object> values = new HashMap<>(properties);
            runtimeSettings.accept(values);
            try (Fixtures.RecordingLoader runtimeLoader = new Fixtures.RecordingLoader(loader.getParent(),
                    roots.change(root).toArray(Path[]::new))) {
                TestCompiler.forSystem().with(generation).compile(compiled ->
                        new ApplicationContextRunner(GenericApplicationContext::new).withClassLoader(runtimeLoader)
                                .withInitializer(runtime -> {
                                    runtime.getEnvironment().getPropertySources()
                                            .addFirst(new MapPropertySource("runtime", values));
                                    ApplicationContextInitializer<GenericApplicationContext> generated =
                                            compiled.getInstance(ApplicationContextInitializer.class, initializer);
                                    generated.initialize((GenericApplicationContext) runtime);
                                    runtimeBeans.accept((GenericApplicationContext) runtime);
                                }).run(check::accept));
            }
        }
    }

    private static void module(Path root, String version) throws IOException {
        write(root, "modules", out -> Descriptors.write(ModuleDescriptor.builder(ID).packageName(ERRORS + "." + ID)
                .apiPackages(List.of(ERRORS + "." + ID + ".api")).apiVersion(version)
                .provides(List.of(PlainContract.class.getName())).audiences(Set.of("mobile", "partner")).build(),
                out));
    }

    private static void api(Path root, String version) throws IOException {
        write(root, "apis", out -> Descriptors.write(ApiDescriptor.builder(ID)
                .apiPackages(List.of(ERRORS + "." + ID + ".api")).apiVersion(version)
                .provides(List.of(PlainContract.class.getName())).build(), out));
    }

    private interface Body {
        void write(Writer out) throws IOException;
    }

    private static void write(Path root, String kind, Body body) throws IOException {
        Path file = root.resolve("META-INF/topolith/" + kind + "/" + ID + ".properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file)) {
            body.write(out);
        }
    }
}
