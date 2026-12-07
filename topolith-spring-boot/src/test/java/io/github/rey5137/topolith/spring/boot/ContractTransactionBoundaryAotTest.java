package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.errorfixture.boundary.BoundaryService;
import io.github.rey5137.topolith.spring.boot.errorfixture.boundary.FinalPlainProvider;
import io.github.rey5137.topolith.spring.boot.errorfixture.boundary.api.BoundaryContract;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.framework.autoproxy.BeanNameAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.aot.generate.GeneratedFiles;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.*;

@CompileWithForkedClassLoader
class ContractTransactionBoundaryAotTest {
    @Test
    void ac_aot_15_transactional_observed_class_proxy_is_generated() {
        generated(ClassProvider.class, "internal", false, true, runtime -> {
            BoundaryContract provider = runtime.getBean(BoundaryContract.class);
            assertTrue(AopUtils.isCglibProxy(provider));
            assertEquals("inactive:null", inTransaction(provider::own));
            assertEquals(List.of("own"), runtime.getBean(Calls.class).methods);
            assertEquals(List.of(TransactionDefinition.PROPAGATION_NOT_SUPPORTED),
                    runtime.getBean(Manager.class).propagations);
        });
    }

    @Test
    void ac_aot_15_frozen_cglib_outer_proxy_is_generated() { existingProxy(true, true); }

    @Test
    void ac_aot_15_unfrozen_cglib_proxy_is_reused() { existingProxy(false, true); }

    @Test
    void ac_aot_15_frozen_jdk_outer_proxy_is_hinted() { existingProxy(true, false); }

    @Test
    void ac_aot_15_unfrozen_jdk_proxy_is_reused() { existingProxy(false, false); }

    private static void existingProxy(boolean frozen, boolean classBased) {
        generated(ExistingProxy.class, "internal", frozen, classBased, runtime -> {
            Object provider = runtime.getBean(BoundaryContract.class);
            assertEquals(classBased, AopUtils.isCglibProxy(provider));
            Object target = assertDoesNotThrow(() -> ((Advised) provider).getTargetSource().getTarget());
            if (frozen) {
                assertTrue(((Advised) target).isFrozen());
            } else {
                assertEquals(BoundaryService.class, target.getClass());
            }
            assertEquals("inactive:null", inTransaction(((BoundaryContract) provider)::plain));
            assertEquals(List.of("plain"), runtime.getBean(Calls.class).methods);
            assertEquals(List.of(TransactionDefinition.PROPAGATION_NOT_SUPPORTED),
                    runtime.getBean(Manager.class).propagations);
        });
    }

    @Test
    void ac_aot_15_inner_contract_provider_proxy_is_generated() {
        generated(InnerProvider.class, "internal", false, true, runtime -> {
            BoundaryContract provider = runtime.getBean(Holder.class).value();
            assertTrue(AopUtils.isCglibProxy(provider));
            assertEquals("inactive:null", inTransaction(provider::plain));
            assertEquals(List.of("plain"), runtime.getBean(Calls.class).methods);
            assertEquals(List.of(TransactionDefinition.PROPAGATION_NOT_SUPPORTED),
                    runtime.getBean(Manager.class).propagations);
        });
    }

    @Test
    void ac_aot_14_none_inner_provider_contributes_no_boundary_proxy_or_hint() {
        generated(InnerProvider.class, "none", false, true, runtime -> {
            BoundaryContract provider = runtime.getBean(Holder.class).value();
            assertEquals(BoundaryService.class, provider.getClass());
            assertEquals("active:null", inTransaction(provider::plain));
            assertTrue(runtime.getBean(Calls.class).methods.isEmpty());
            assertTrue(runtime.getBean(Manager.class).propagations.isEmpty());
        });
    }

    @Test
    void ac_aot_15_interface_factory_remains_a_native_limit() {
        generated(InterfaceProvider.class, "internal", false, true, false, runtime -> {
            var factory = runtime.getBeanFactory();
            var definition = factory.getBeanDefinition("provider");
            var resolution = factory.getBean(TopologyResolver.RESOLUTION_BEAN, TopologyResolver.Resolution.class);
            assertEquals(BoundaryContract.class.getName(), definition.getBeanClassName());
            // the declared type the boundary's native TL0067 check reads (D-187)
            assertEquals(BoundaryContract.class,
                    factory.getMergedBeanDefinition("provider").getResolvableType().resolve());
            assertTrue(ModuleBeans.owner(definition, resolution).isEmpty());
            assertEquals(TopolithCode.TL0044, assertThrows(TopolithException.class, runtime::refresh).code());
        });
    }

    @Test
    void ac_aot_15_final_provider_uses_hinted_jdk_proxy() {
        generated(FinalProvider.class, "internal", false, true,
                runtime -> assertTrue(AopUtils.isJdkDynamicProxy(runtime.getBean(BoundaryContract.class))));
    }

    @Test
    void ac_aot_15_interface_factory_keeps_plain_jvm_class_proxy() {
        withAot(false, () -> {
            try (var runtime = context(InterfaceProvider.class, "internal", false, true)) {
                runtime.refresh();
                assertTrue(AopUtils.isCglibProxy(runtime.getBean(BoundaryContract.class)));
            }
        });
    }

    @Test
    void ac_aot_14_none_class_provider_contributes_no_boundary_proxy_or_hint() { none(ClassProvider.class); }

    @Test
    void ac_aot_14_none_interface_factory_contributes_no_boundary_proxy_or_hint() { none(InterfaceProvider.class); }

    private static void none(Class<?> configuration) {
        generated(configuration, "none", false, true, runtime -> {
            assertEquals(BoundaryService.class, runtime.getBean(BoundaryContract.class).getClass());
            assertEquals("active:null", inTransaction(runtime.getBean(BoundaryContract.class)::plain));
            assertTrue(runtime.getBean(Calls.class).methods.isEmpty());
            assertTrue(runtime.getBean(Manager.class).propagations.isEmpty());
        });
    }

    @SuppressWarnings("unchecked")
    private static void generated(Class<?> configuration, String mode, boolean frozen, boolean classBased,
            Consumer<GenericApplicationContext> check) {
        generated(configuration, mode, frozen, classBased, true, check);
    }

    private static void generated(Class<?> configuration, String mode, boolean frozen, boolean classBased,
            boolean refresh, Consumer<GenericApplicationContext> check) {
        withAot(false, () -> {
            try (var build = context(configuration, mode, frozen, classBased)) {
                var generation = new TestGenerationContext(configuration);
                String initializer = new ApplicationContextAotGenerator()
                        .processAheadOfTime(build, generation).canonicalName();
                generation.writeGeneratedContent();
                var classes = generation.getGeneratedFiles().getGeneratedFiles(GeneratedFiles.Kind.CLASS);
                if (mode.equals("none")) {
                    assertTrue(classes.isEmpty());
                    assertTrue(generation.getRuntimeHints().proxies().jdkProxyHints()
                            .flatMap(hint -> hint.getProxiedInterfaces().stream())
                            .noneMatch(type -> type.getName().equals(BoundaryContract.class.getName())));
                }
                TestCompiler.forSystem().with(generation).compile(compiled -> withAot(true, () -> {
                    try (var runtime = new GenericApplicationContext()) {
                        settings(runtime, configuration, mode, frozen, classBased);
                        ApplicationContextInitializer<GenericApplicationContext> generated =
                                compiled.getInstance(ApplicationContextInitializer.class, initializer);
                        generated.initialize(runtime);
                        if (refresh) {
                            runtime.refresh();
                            assertFalse(runtime.containsBean("topolithContractBoundaryAotProcessor"));
                        }
                        Object provider = !refresh ? null : configuration == InnerProvider.class
                                ? runtime.getBean(Holder.class).value() : runtime.getBean(BoundaryContract.class);
                        if (provider != null && AopUtils.isCglibProxy(provider)) {
                            String path = provider.getClass().getName().replace('.', '/') + ".class";
                            assertTrue(classes.containsKey(path), path + " missing from " + classes.keySet());
                        } else if (provider != null && AopUtils.isJdkDynamicProxy(provider)) {
                            var interfaces = provider.getClass().getInterfaces();
                            assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(interfaces)
                                    .test(generation.getRuntimeHints()));
                        }
                        check.accept(runtime);
                    }
                }));
            }
        });
    }

    private static AnnotationConfigApplicationContext context(Class<?> configuration, String mode,
            boolean frozen, boolean classBased) {
        var context = new AnnotationConfigApplicationContext();
        settings(context, configuration, mode, frozen, classBased);
        context.register(Host.class, configuration);
        if (configuration == InnerProvider.class) {
            var holder = new RootBeanDefinition(Holder.class);
            holder.getConstructorArgumentValues().addIndexedArgumentValue(0,
                    new RootBeanDefinition(BoundaryService.class));
            context.registerBeanDefinition("holder", holder);
        }
        return context;
    }

    private static void settings(GenericApplicationContext context, Class<?> configuration, String mode,
            boolean frozen, boolean classBased) {
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("proxy-shape",
                Map.of("test.frozen", frozen, "test.class-based", classBased)));
        var module = ModuleDescriptor.builder("boundary").packageName(BoundaryService.class.getPackageName())
                .apiPackages(List.of(BoundaryContract.class.getPackageName())).apiVersion("1.0.0")
                .provides(configuration == InnerProvider.class ? List.of()
                        : List.of(BoundaryContract.class.getName())).build();
        Topology topology = Topology.resolve(List.of(module), List.of(), Map.of("boundary", mode), null);
        Map<String, String> owners = Map.of(ClassProvider.class.getName(), "boundary",
                InterfaceProvider.class.getName(), "boundary", FinalProvider.class.getName(), "boundary",
                ExistingProxy.class.getName(), "boundary");
        Map<String, Set<String>> contracts = mode.equals("none") ? Map.of()
                : Map.of("boundary", Set.of(BoundaryContract.class.getName()));
        Map<String, Set<String>> listed = configuration == InnerProvider.class ? Map.of() : contracts;
        context.getBeanFactory().registerSingleton(TopologyResolver.RESOLUTION_BEAN,
                new TopologyResolver.Resolution(topology, owners, Map.of(), List.of(), contracts, Set.of(),
                        Map.of(), Map.of(), Map.of(), Map.of(), listed, Map.of(), List.of(), Set.of(), Map.of()));
    }

    private static void withAot(boolean enabled, Runnable action) {
        String previous = System.getProperty("spring.aot.enabled");
        try {
            System.setProperty("spring.aot.enabled", Boolean.toString(enabled));
            action.run();
        } finally {
            if (previous == null) { System.clearProperty("spring.aot.enabled"); }
            else { System.setProperty("spring.aot.enabled", previous); }
        }
    }

    private static String inTransaction(Supplier<String> call) {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            return call.get();
        } finally {
            TransactionSynchronizationManager.clear();
        }
    }

    record Holder(BoundaryContract value) { }

    @Configuration(proxyBeanMethods = false)
    static class InnerProvider { }

    @Configuration(proxyBeanMethods = false)
    @Import(ContractBoundaryConfiguration.class)
    static class Host {
        @Bean
        Manager transactionManager() { return new Manager(); }

        @Bean
        Calls calls() { return new Calls(); }
    }

    static class Calls implements CallObserver {
        final List<String> methods = new ArrayList<>();

        @Override
        public Object observe(String module, Mode mode, Class<?> contract,
                String method, Call call) throws Throwable {
            methods.add(method);
            return call.proceed();
        }
    }

    static class Manager implements PlatformTransactionManager {
        final List<Integer> propagations = new ArrayList<>();

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            propagations.add(definition.getPropagationBehavior());
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            TransactionSynchronizationManager.setActualTransactionActive(false);
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            TransactionSynchronizationManager.setActualTransactionActive(true);
        }

        @Override
        public void rollback(TransactionStatus status) { commit(status); }
    }

    @Configuration(proxyBeanMethods = false)
    static class ClassProvider {
        @Bean
        BoundaryService provider() { return new BoundaryService(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class InterfaceProvider {
        @Bean
        BoundaryContract provider() { return new BoundaryService(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class FinalProvider {
        @Bean
        FinalPlainProvider provider() { return new FinalPlainProvider(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class ExistingProxy {
        @Bean
        BoundaryService provider() { return new BoundaryService(); }

        @Bean
        static EarlyProxyCreator creator(Environment environment) {
            var creator = new EarlyProxyCreator();
            creator.setBeanNames("provider");
            creator.setProxyTargetClass(environment.getProperty("test.class-based", Boolean.class, true));
            creator.setFrozen(environment.getProperty("test.frozen", Boolean.class, false));
            creator.setOrder(Ordered.LOWEST_PRECEDENCE);
            creator.setInterceptorNames("passthrough");
            return creator;
        }

        @Bean
        static MethodInterceptor passthrough() { return invocation -> invocation.proceed(); }
    }

    static class EarlyProxyCreator extends BeanNameAutoProxyCreator { }
}
