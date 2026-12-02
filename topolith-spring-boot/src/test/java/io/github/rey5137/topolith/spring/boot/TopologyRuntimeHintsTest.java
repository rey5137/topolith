package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.StringWriter;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.boot.fixture.hints.active.MultipleContractProvider;
import io.github.rey5137.topolith.spring.boot.fixture.hints.active.SerializableProvider;
import io.github.rey5137.topolith.spring.boot.fixture.hints.active.api.ActiveContract;
import io.github.rey5137.topolith.spring.boot.fixture.hints.active.api.ActiveHttp;
import io.github.rey5137.topolith.spring.boot.fixture.hints.active.api.SecondaryContract;
import io.github.rey5137.topolith.spring.boot.fixture.hints.disabled.api.DisabledContract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.SpringProxy;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.aot.nativex.FileNativeConfigurationWriter;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.core.DecoratingProxy;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.ProblemDetail;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopologyRuntimeHintsTest {
    private static final String ACTIVE_PACKAGE = ActiveContract.class.getPackageName().replace(".api", "");
    private static final String DISABLED_PACKAGE = DisabledContract.class.getPackageName().replace(".api", "");

    @TempDir
    Path temp;

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external"})
    void ac_aot_09_active_module_and_owned_api_resources_and_aop_proxy_are_hinted(String mode) throws IOException {
        RuntimeHints hints = aot(mode, true, false);
        assertTrue(RuntimeHintsPredicates.resource().forResource(DescriptorDiscovery.MODULES + "active.properties")
                .test(hints));
        assertTrue(RuntimeHintsPredicates.resource().forResource(DescriptorDiscovery.APIS + "active.properties")
                .test(hints));
        assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(ActiveContract.class, SpringProxy.class,
                Advised.class, DecoratingProxy.class).test(hints));
        assertEquals(!mode.equals("internal"),
                RuntimeHintsPredicates.proxies().forInterfaces(RestClient.Builder.class).test(hints));
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external"})
    void ac_aot_09_active_contract_is_registered_for_invocation(String mode) throws Exception {
        RuntimeHints hints = aot(mode, true, true);
        assertTrue(RuntimeHintsPredicates.reflection().onType(ActiveContract.class).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(
                ActiveContract.class.getMethod("exchange", List.class)).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(
                ActiveContract.class.getMethod("inherited")).test(hints));
        assertFalse(RuntimeHintsPredicates.reflection().onType(DisabledContract.class).test(hints));
    }

    @ParameterizedTest
    @ValueSource(strings = {"loopback", "external"})
    void ac_aot_09_client_builder_and_mapped_http_interface_are_registered_for_invocation(String mode)
            throws Exception {
        RuntimeHints hints = aot(mode, true, true,
                Map.of("topolith.modules.active.remote.http-interface." + ActiveContract.class.getName(),
                        ActiveHttp.class.getName()), build -> {
                    // without Spring's HTTP service registry, whose own hints would cover the mapped interface
                    for (String name : build.getBeanDefinitionNames()) {
                        if (HttpClients.class.getName().equals(build.getBeanDefinition(name).getBeanClassName())) {
                            build.removeBeanDefinition(name);
                        }
                    }
                });
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(
                RestClient.Builder.class.getMethod("baseUrl", String.class)).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onType(ActiveHttp.class).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(
                ActiveHttp.class.getMethod("exchange", List.class)).test(hints));
    }

    @Test
    void ac_aot_09_internal_only_host_has_no_client_builder_invocation_hint() throws Exception {
        RuntimeHints hints = aot("internal", true, true);
        assertFalse(RuntimeHintsPredicates.reflection().onMethodInvocation(
                RestClient.Builder.class.getMethod("baseUrl", String.class)).test(hints));
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external"})
    void ac_aot_09_non_none_module_migration_resources_are_hinted(String mode) throws IOException {
        RuntimeHints hints = aot(mode, true, true);
        for (String file : List.of("V1__payment.sql", "db.changelog-master.yaml", "changes/first.sql")) {
            assertTrue(RuntimeHintsPredicates.resource().forResource("db/modules/active/" + file).test(hints));
            assertFalse(RuntimeHintsPredicates.resource().forResource("db/modules/disabled/" + file).test(hints));
        }
    }

    @Test
    void ac_aot_09_external_api_only_contract_gets_resources_and_proxy_without_a_module_descriptor()
            throws IOException {
        RuntimeHints hints = aot("external", false, false);
        assertTrue(RuntimeHintsPredicates.resource().forResource(DescriptorDiscovery.APIS + "active.properties")
                .test(hints));
        assertFalse(RuntimeHintsPredicates.resource().forResource(DescriptorDiscovery.MODULES + "active.properties")
                .test(hints));
        assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(ActiveContract.class, SpringProxy.class,
                Advised.class, DecoratingProxy.class).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onType(ActiveContract.Reply.class).test(hints));
    }

    @ParameterizedTest
    @CsvSource({"external, true", "loopback, true", "external, false", "loopback, false"})
    void ac_aot_09_http_service_registry_contributes_its_proxy_without_topolith_hints(String mode, boolean registered)
            throws IOException {
        RuntimeHints hints = aot(mode, true, false, build -> {
            if (!registered) {
                for (String name : build.getBeanDefinitionNames()) {
                    if (HttpClients.class.getName().equals(build.getBeanDefinition(name).getBeanClassName())) {
                        build.removeBeanDefinition(name);
                    }
                }
            }
            build.addBeanFactoryPostProcessor(factory -> {
                // The HTTP registrar has run; suppress Topolith's contribution to isolate Spring's registry hints.
                ((DefaultListableBeanFactory) factory).destroySingleton(TopologyResolver.RESOLUTION_BEAN);
            });
        });
        assertFalse(RuntimeHintsPredicates.resource().forResource(DescriptorDiscovery.APIS + "active.properties")
                .test(hints));
        assertEquals(registered, RuntimeHintsPredicates.proxies().forInterfaces(ActiveContract.class, SpringProxy.class,
                Advised.class, DecoratingProxy.class).test(hints));
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external", "none"})
    void ac_aot_09_provider_proxy_retains_all_interfaces_in_runtime_order(String mode) throws Exception {
        for (Object provider : List.of(new SerializableProvider(), new MultipleContractProvider())) {
            Path root = Fixtures.dir(temp, provider.getClass().getSimpleName());
            descriptor(root, "active", ACTIVE_PACKAGE, Set.of(ActiveContract.class, SecondaryContract.class), true);
            try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                    AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
                build.setClassLoader(loader);
                Map<String, Object> settings = new HashMap<>(Map.of(
                        "spring.cloud.refresh.enabled", "false", "topolith.modules.active.mode", mode));
                if (mode.equals("external") || mode.equals("none")) {
                    settings.put("topolith.modules.active.remote.url", "http://localhost:8090");
                }
                build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", settings));
                TopologyResolver.resolve(build.getBeanFactory(), build.getEnvironment(), loader);
                build.registerBean("provider", provider.getClass());
                TestGenerationContext generation = new TestGenerationContext(TopologyRuntimeHintsTest.class);
                new ApplicationContextAotGenerator().processAheadOfTime(build, generation);

                ProxyFactory proxy = new ProxyFactory(provider);
                proxy.setProxyTargetClass(false);
                assertEquals(mode.equals("internal") || mode.equals("loopback"),
                        RuntimeHintsPredicates.proxies().forInterfaces(proxy.getProxy().getClass().getInterfaces())
                                .test(generation.getRuntimeHints()), provider.getClass().getName());
            }
        }
    }

    @Test
    void ac_aot_09_client_builder_hint_tolerates_an_absent_rest_client_classpath() throws IOException {
        Path root = Fixtures.dir(temp, "active");
        descriptor(root, "active", ACTIVE_PACKAGE, ActiveContract.class, true);
        try (FilteredClassLoader filtered = new FilteredClassLoader(RestClient.Builder.class);
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", Map.of(
                    "topolith.modules.active.mode", "external",
                    "topolith.modules.active.remote.url", "http://localhost:8090")));
            TopologyResolver.Resolution resolution = TopologyResolver.resolve(build.getBeanFactory(),
                    build.getEnvironment(), loader);
            RuntimeHints hints = new RuntimeHints();
            TopologyRuntimeHints.register(hints, loader, resolution, DescriptorDiscovery.discover(loader),
                    build.getBeanFactory());
            assertFalse(RuntimeHintsPredicates.proxies().forInterfaces(RestClient.Builder.class).test(hints));
            assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(ActiveContract.class, SpringProxy.class,
                    Advised.class, DecoratingProxy.class).test(hints));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external"})
    void ac_aot_11_contract_parameters_returns_and_inherited_generics_have_binding_hints(String mode) throws Exception {
        RuntimeHints hints = aot(mode, true, false);
        for (Class<?> type : List.of(ActiveContract.Request.class, ActiveContract.Reply.class,
                ActiveContract.Inherited.class)) {
            assertTrue(RuntimeHintsPredicates.reflection().onConstructorInvocation(type.getConstructor(String.class))
                    .test(hints), type.getName());
            assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(type, "value").test(hints),
                    type.getName());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external"})
    void ac_aot_12_declared_and_api_runtime_exceptions_and_problem_mapping_are_hinted(String mode) throws Exception {
        RuntimeHints hints = aot(mode, true, false);
        for (Class<?> type : List.of(ActiveContract.MessageFailure.class, ActiveContract.ImplicitFailure.class,
                IllegalArgumentException.class, IllegalStateException.class, UnsupportedOperationException.class)) {
            assertTrue(RuntimeHintsPredicates.reflection().onConstructorInvocation(type.getConstructor(String.class))
                    .test(hints), type.getName());
        }
        assertTrue(RuntimeHintsPredicates.reflection().onConstructorInvocation(
                ActiveContract.NoArgFailure.class.getConstructor()).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(ActiveContract.MessageFailure.class,
                "getReason").test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(ActiveContract.MessageFailure.class,
                "setReason").test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(ProblemDetail.class, "getDetail")
                .test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(ProblemDetail.class, "setDetail")
                .test(hints));
    }

    @Test
    void ac_aot_14_only_none_modules_add_no_module_hints() throws IOException {
        Path root = Fixtures.dir(temp, "active");
        descriptor(root, "active", ACTIVE_PACKAGE, ActiveContract.class, true);
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build",
                    Map.of("topolith.modules.active.mode", "none")));
            TopologyResolver.Resolution resolution = TopologyResolver.resolve(build.getBeanFactory(),
                    build.getEnvironment(), loader);
            RuntimeHints hints = new RuntimeHints();
            TopologyRuntimeHints.register(hints, loader, resolution, DescriptorDiscovery.discover(loader),
                    build.getBeanFactory());
            assertEquals(0, hints.reflection().typeHints().count());
            assertEquals(0, hints.resources().resourcePatternHints().count());
            assertEquals(0, hints.proxies().jdkProxyHints().count());
            assertFalse(RuntimeHintsPredicates.proxies().forInterfaces(RestClient.Builder.class).test(hints));
            assertFalse(RuntimeHintsPredicates.reflection().onType(ActiveContract.class).test(hints));
            assertFalse(RuntimeHintsPredicates.reflection().onType(RestClient.Builder.class).test(hints));
        }
    }

    @Test
    void ac_aot_12_problem_mapping_hints_tolerate_an_absent_web_classpath() throws IOException {
        Path root = Fixtures.dir(temp, "active");
        descriptor(root, "active", ACTIVE_PACKAGE, ActiveContract.class, true);
        try (FilteredClassLoader filtered = new FilteredClassLoader("org.springframework.web",
                "org.springframework.http");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build",
                    Map.of("topolith.modules.active.mode", "internal")));
            TopologyResolver.Resolution resolution = TopologyResolver.resolve(build.getBeanFactory(),
                    build.getEnvironment(), loader);
            RuntimeHints hints = new RuntimeHints();
            TopologyRuntimeHints.register(hints, loader, resolution, DescriptorDiscovery.discover(loader),
                    build.getBeanFactory());
            assertFalse(RuntimeHintsPredicates.reflection().onType(ProblemDetail.class).test(hints));
            assertTrue(RuntimeHintsPredicates.reflection().onType(ActiveContract.Reply.class).test(hints));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external"})
    void ac_aot_14_generated_files_exclude_none_module_despite_leftover_settings(String mode) throws IOException {
        RuntimeHints hints = aot(mode, true, true);
        assertFalse(RuntimeHintsPredicates.resource().forResource(DescriptorDiscovery.MODULES + "disabled.properties")
                .test(hints));
        assertFalse(RuntimeHintsPredicates.resource().forResource(DescriptorDiscovery.APIS + "disabled.properties")
                .test(hints));
        Path output = temp.resolve("native");
        new FileNativeConfigurationWriter(output).write(hints);
        Map<String, String> files = new HashMap<>();
        try (var paths = Files.walk(output)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".json")).toList()) {
                files.put(path.getFileName().toString(), Files.readString(path).replace("\\/", "/"));
            }
        }
        assertFalse(files.isEmpty(), "AOT must write native hint files");
        String metadata = files.getOrDefault("reachability-metadata.json", "");
        String reflection = files.getOrDefault("reflect-config.json", metadata);
        String resources = files.getOrDefault("resource-config.json", metadata);
        String proxies = files.getOrDefault("proxy-config.json", metadata);
        assertTrue(reflection.contains(ActiveContract.Request.class.getName()), "active parameter binding");
        assertTrue(reflection.contains(ActiveContract.Reply.class.getName()), "active return binding");
        assertTrue(reflection.contains(ActiveContract.MessageFailure.class.getName()), "active exception binding");
        assertTrue(resources.contains(DescriptorDiscovery.MODULES + "active.properties"), "active module resource");
        assertTrue(resources.contains(DescriptorDiscovery.APIS + "active.properties"), "active API resource");
        assertTrue(resources.contains("db/modules/active"), "active module migration resources");
        assertTrue(proxies.contains(ActiveContract.class.getName()), "active contract proxy");
        assertTrue(proxies.contains(DecoratingProxy.class.getName()), "Spring AOP proxy shape");
        files.forEach((name, content) -> {
            assertFalse(content.contains(DISABLED_PACKAGE), name + " contains a none module type or proxy");
            assertFalse(content.contains("disabled.properties"), name + " contains a none module descriptor");
            assertFalse(content.contains("db/modules/disabled"), name + " contains none module migrations");
        });
    }

    private RuntimeHints aot(String mode, boolean implementation, boolean disabled) throws IOException {
        return aot(mode, implementation, disabled, build -> { });
    }

    private RuntimeHints aot(String mode, boolean implementation, boolean disabled,
            Consumer<AnnotationConfigApplicationContext> configure) throws IOException {
        return aot(mode, implementation, disabled, Map.of(), configure);
    }

    private RuntimeHints aot(String mode, boolean implementation, boolean disabled, Map<String, Object> extra,
            Consumer<AnnotationConfigApplicationContext> configure) throws IOException {
        Path active = Fixtures.dir(temp, "active");
        descriptor(active, "active", ACTIVE_PACKAGE, ActiveContract.class, implementation);
        for (String file : List.of("V1__payment.sql", "db.changelog-master.yaml", "changes/first.sql")) {
            Fixtures.resource(active, "db/modules/active/" + file, "migration fixture");
        }
        Map<String, Object> settings = new HashMap<>();
        settings.put("spring.cloud.refresh.enabled", "false");
        settings.put("topolith.modules.active.mode", mode);
        if (mode.equals("external")) {
            settings.put("topolith.modules.active.remote.url", "http://localhost:8090");
        }
        settings.putAll(extra);
        Path[] roots = {active};
        if (disabled) {
            Path absent = Fixtures.dir(temp, "disabled");
            descriptor(absent, "disabled", DISABLED_PACKAGE, DisabledContract.class, true);
            for (String file : List.of("V1__payment.sql", "db.changelog-master.yaml", "changes/first.sql")) {
                Fixtures.resource(absent, "db/modules/disabled/" + file, "migration fixture");
            }
            settings.put("topolith.modules.disabled.mode", "none");
            settings.put("topolith.modules.disabled.remote.url", "http://localhost:8091");
            settings.put("topolith.modules.disabled.remote.service-id", "leftover-service");
            settings.put("topolith.modules.disabled.expose.enabled", "false");
            roots = new Path[]{active, absent};
        }
        ClassLoader parent = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith(DISABLED_PACKAGE)) {
                    throw new AssertionError("AOT must not load a none module type: " + name);
                }
                return super.loadClass(name, resolve);
            }

            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (name.startsWith(DISABLED_PACKAGE.replace('.', '/'))) {
                    throw new AssertionError("AOT must not scan a none module: " + name);
                }
                return super.getResources(name);
            }
        };
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(parent, roots);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", settings));
            TopologyResolver.Resolution resolution = TopologyResolver.resolve(build.getBeanFactory(),
                    build.getEnvironment(), loader);
            assertEquals(mode, resolution.topology().mode("active").id());
            if (mode.equals("external") || mode.equals("loopback")) {
                build.register(HttpClients.class);
            }
            configure.accept(build);
            TestGenerationContext generation = new TestGenerationContext(TopologyRuntimeHintsTest.class);
            new ApplicationContextAotGenerator().processAheadOfTime(build, generation);
            generation.writeGeneratedContent();
            return generation.getRuntimeHints();
        }
    }

    private static void descriptor(Path root, String id, String packageName, Class<?> contract, boolean implementation)
            throws IOException {
        descriptor(root, id, packageName, Set.of(contract), implementation);
    }

    private static void descriptor(Path root, String id, String packageName, Set<Class<?>> contracts,
            boolean implementation) throws IOException {
        Set<String> provides = contracts.stream().map(Class::getName).collect(Collectors.toSet());
        ModuleDescriptor module = ModuleDescriptor.builder(id).packageName(packageName)
                .apiPackages(List.of(packageName + ".api")).apiVersion("1.0.0").provides(provides).build();
        StringWriter api = new StringWriter();
        Descriptors.write(module.api(), api);
        Fixtures.resource(root, DescriptorDiscovery.APIS + id + ".properties", api.toString());
        if (implementation) {
            StringWriter descriptor = new StringWriter();
            Descriptors.write(module, descriptor);
            Fixtures.resource(root, DescriptorDiscovery.MODULES + id + ".properties", descriptor.toString());
            ModuleDeclarationsAotTest.declaration(root, packageName, id, provides);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(ExternalHttpServicesRegistrar.class)
    static class HttpClients { }
}
