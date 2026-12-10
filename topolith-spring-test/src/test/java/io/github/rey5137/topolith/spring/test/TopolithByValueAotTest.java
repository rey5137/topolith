package io.github.rey5137.topolith.spring.test;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.function.Consumer;

import com.zaxxer.hikari.HikariDataSource;
import fixture.invoice.FinalInvoices;
import fixture.invoice.InterfaceInvoicesFactory;
import fixture.invoice.InvoicesImpl;
import fixture.invoice.api.Invoice;
import fixture.invoice.api.Invoices;
import fixture.invoice.api.Line;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.framework.autoproxy.BeanNameAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.aot.AotDetector;
import org.springframework.aot.generate.GeneratedFiles;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.test.context.BootstrapUtils;
import org.springframework.test.context.aot.AotContextLoader;
import org.springframework.test.util.AopTestUtils;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;

@CompileWithForkedClassLoader
class TopolithByValueAotTest {
    @Test
    void ac_aot_15_final_by_value_provider_has_jdk_proxy_hints() {
        try (var build = proxyContext("internal")) {
            var generation = new TestGenerationContext(TopolithByValueAotTest.class);
            new ApplicationContextAotGenerator().processAheadOfTime(build, generation);
            var processor = build.getBean(ByValue.Processor.class);
            Object proxy = processor.postProcessAfterInitialization(new FinalInvoices(), "invoices");
            assertNotEquals(FinalInvoices.class, proxy.getClass());
            assertEquals(proxy.getClass(), processor.determineBeanType(FinalInvoices.class, "invoices"));
            assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(proxy.getClass().getInterfaces())
                    .test(generation.getRuntimeHints()));
        }
    }

    @Test
    void ac_aot_14_none_module_contributes_no_by_value_proxy() {
        try (var baseline = new GenericApplicationContext(); var build = proxyContext("none")) {
            var baselineGeneration = new TestGenerationContext(TopolithByValueAotTest.class);
            new ApplicationContextAotGenerator().processAheadOfTime(baseline, baselineGeneration);
            var generation = new TestGenerationContext(TopolithByValueAotTest.class);
            new ApplicationContextAotGenerator().processAheadOfTime(build, generation);
            var processor = build.getBean(ByValue.Processor.class);
            assertEquals(FinalInvoices.class, processor.determineBeanType(FinalInvoices.class, "invoices"));
            var bean = new FinalInvoices();
            assertSame(bean, processor.postProcessAfterInitialization(bean, "invoices"));
            assertEquals(proxyInterfaces(baselineGeneration.getRuntimeHints()),
                    proxyInterfaces(generation.getRuntimeHints()));
            assertTrue(generation.getGeneratedFiles().getGeneratedFiles(GeneratedFiles.Kind.CLASS).isEmpty());
        }
    }

    private static Set<List<TypeReference>> proxyInterfaces(RuntimeHints hints) {
        return hints.proxies().jdkProxyHints().map(hint -> hint.getProxiedInterfaces())
                .collect(Collectors.toSet());
    }

    private static GenericApplicationContext proxyContext(String mode) {
        var context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("topolithTopology", topology(mode));
        context.registerBeanDefinition("byValue", BeanDefinitionBuilder.rootBeanDefinition(ByValue.Processor.class)
                .addConstructorArgValue(Set.of()).getBeanDefinition());
        context.registerBean("invoices", FinalInvoices.class);
        return context;
    }

    private static Topology topology(String mode) {
        var module = ModuleDescriptor.builder("invoice").packageName("fixture.invoice")
                .apiPackages(List.of("fixture.invoice.api")).apiVersion("1.0.0")
                .provides(List.of(Invoices.class.getName())).build();
        return Topology.resolve(List.of(module), List.of(), Map.of("invoice", mode), null);
    }

    @Test
    void ac_aot_15_by_value_survives_generated_test_context_loading() throws Exception {
        assertGeneratedContext(AotScenario.class, invoices -> assertTrue(AopUtils.isCglibProxy(invoices)));
    }

    @Test
    void ac_aot_15_frozen_provider_outer_proxy_is_generated() throws Exception {
        assertGeneratedProxy(FrozenProvider.class, true, invoices -> {
            assertTrue(AopUtils.isCglibProxy(invoices));
            Object inner = assertDoesNotThrow(() -> ((Advised) invoices).getTargetSource().getTarget());
            assertTrue(((Advised) inner).isFrozen());
        });
    }

    @Test
    void ac_aot_15_interface_factory_uses_the_generated_proxy_strategy() throws Exception {
        assertGeneratedProxy(InterfaceInvoicesFactory.class, false,
                invoices -> assertTrue(AopUtils.isJdkDynamicProxy(invoices)));
    }

    @Test
    void ac_aot_15_unfrozen_provider_keeps_its_existing_proxy() throws Exception {
        assertGeneratedProxy(FrozenProvider.class, false, invoices -> {
            Object target = assertDoesNotThrow(() -> ((Advised) invoices).getTargetSource().getTarget());
            assertEquals(InvoicesImpl.class, target.getClass());
        });
    }

    @Test
    void ac_aot_15_interface_factory_keeps_jvm_proxy_behavior() throws Exception {
        String previousAot = System.getProperty("spring.aot.enabled");
        try {
            System.clearProperty("spring.aot.enabled");
            try (var context = standaloneContext(InterfaceInvoicesFactory.class, false)) {
                context.refresh();
                Invoices invoices = context.getBean(Invoices.class);
                assertTrue(AopUtils.isCglibProxy(invoices));
                assertByValue(invoices);
            }
        } finally {
            if (previousAot == null) {
                System.clearProperty("spring.aot.enabled");
            } else {
                System.setProperty("spring.aot.enabled", previousAot);
            }
        }
    }

    private static GenericApplicationContext standaloneContext(Class<?> configuration, boolean frozen) {
        GenericApplicationContext context = AotDetector.useGeneratedArtifacts()
                ? new GenericApplicationContext() : new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("proxy-shape", Map.of("test.frozen", frozen)));
        context.getBeanFactory().registerSingleton("topolithTopology", topology("internal"));
        ByValue.install(context, Set.of("invoice"));
        if (context instanceof AnnotationConfigApplicationContext annotations) {
            annotations.register(ProxyHost.class, configuration);
        }
        return context;
    }

    @SuppressWarnings("unchecked")
    private static void assertGeneratedProxy(Class<?> configuration, boolean frozen, Consumer<Invoices> checkProxy) {
        String previousAot = System.getProperty("spring.aot.enabled");
        try (var build = standaloneContext(configuration, frozen)) {
            var generation = new TestGenerationContext(configuration);
            String initializer = new ApplicationContextAotGenerator()
                    .processAheadOfTime(build, generation).canonicalName();
            generation.writeGeneratedContent();
            var classes = generation.getGeneratedFiles().getGeneratedFiles(GeneratedFiles.Kind.CLASS);
            TestCompiler.forSystem().with(generation).compile(compiled -> {
                System.setProperty("spring.aot.enabled", "true");
                var generated = compiled.getInstance(ApplicationContextInitializer.class, initializer);
                try (var runtime = standaloneContext(configuration, frozen)) {
                    generated.initialize(runtime);
                    runtime.refresh();
                    Invoices invoices = runtime.getBean(Invoices.class);
                    if (AopUtils.isCglibProxy(invoices)) {
                        String path = invoices.getClass().getName().replace('.', '/') + ".class";
                        assertTrue(classes.containsKey(path), path + " missing from " + classes.keySet());
                    } else {
                        assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(invoices.getClass().getInterfaces())
                                .test(generation.getRuntimeHints()));
                    }
                    checkProxy.accept(invoices);
                    assertByValue(invoices);
                }
            });
        } finally {
            if (previousAot == null) {
                System.clearProperty("spring.aot.enabled");
            } else {
                System.setProperty("spring.aot.enabled", previousAot);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertGeneratedContext(Class<?> scenario, Consumer<Invoices> checkProxy) throws Exception {
        String previousAot = System.getProperty("spring.aot.enabled");
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (var fixtures = FixtureLoader.create("by-value-descriptors/")) {
            Thread.currentThread().setContextClassLoader(fixtures);
            var configuration = BootstrapUtils
                    .resolveTestContextBootstrapper(scenario).buildMergedContextConfiguration();
            var loader = (AotContextLoader) configuration.getContextLoader();
            try (var build = (GenericApplicationContext)
                    loader.loadContextForAotProcessing(configuration, new RuntimeHints())) {
                var generation = new TestGenerationContext(TopolithByValueAotTest.class);
                String initializer = new ApplicationContextAotGenerator()
                        .processAheadOfTime(build, generation).canonicalName();
                generation.writeGeneratedContent();
                var proxyClasses = generation.getGeneratedFiles().getGeneratedFiles(GeneratedFiles.Kind.CLASS);
                Thread.currentThread().setContextClassLoader(original);
                TestCompiler.forSystem().with(generation).compile(compiled -> {
                    Thread.currentThread().setContextClassLoader(fixtures);
                    System.setProperty("spring.aot.enabled", "true");
                    var generated = compiled.getInstance(ApplicationContextInitializer.class,
                            initializer);
                    try (var runtime = (ConfigurableApplicationContext)
                            assertDoesNotThrow(() -> loader.loadContextForAotRuntime(configuration, generated))) {
                        Invoices invoices = runtime.getBean(Invoices.class);
                        if (AopUtils.isCglibProxy(invoices)) {
                            String path = invoices.getClass().getName().replace('.', '/') + ".class";
                            assertTrue(proxyClasses.containsKey(path), path + " missing from " + proxyClasses.keySet());
                        } else {
                            assertTrue(RuntimeHintsPredicates.proxies()
                                    .forInterfaces(invoices.getClass().getInterfaces())
                                    .test(generation.getRuntimeHints()));
                        }
                        checkProxy.accept(invoices);
                        assertByValue(invoices);
                        assertNotNull(runtime.getBean(ByValueRecorder.class));
                        var pool = runtime.getBean(HikariDataSource.class);
                        // The declared factory type differs from the pool it returns; AOT generated only its proxy.
                        var declared = runtime.getBean("declaredPool", AbstractDataSource.class);
                        for (var source : List.of(pool, declared)) {
                            assertTrue(AopUtils.isCglibProxy(source));
                            String path = source.getClass().getName().replace('.', '/') + ".class";
                            assertTrue(proxyClasses.containsKey(path), path + " missing from " + proxyClasses.keySet());
                        }
                        assertSame(AbstractDataSource.class, declared.getClass().getSuperclass());
                        assertDoesNotThrow(() -> {
                            try (var connection = declared.getConnection()) {
                                assertTrue(connection.isValid(1));
                            }
                        });
                        for (var type : List.of(Connection.class, Statement.class, PreparedStatement.class,
                                CallableStatement.class, DatabaseMetaData.class, ResultSet.class)) {
                            assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(type)
                                    .test(generation.getRuntimeHints()), type.getName());
                        }
                        assertDoesNotThrow(() -> {
                            try (var connection = pool.getConnection(); var statement = connection.createStatement();
                                    var rows = statement.executeQuery("select 1")) {
                                assertTrue(rows.next());
                                assertEquals(1, rows.getInt(1));
                                assertSame(connection, statement.getConnection());
                            }
                        });
                    }
                });
            }
        } finally {
            if (previousAot == null) {
                System.clearProperty("spring.aot.enabled");
            } else {
                System.setProperty("spring.aot.enabled", previousAot);
            }
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    @TopolithByValue("invoice")
    @TopolithModuleMode(id = "invoice", mode = Mode.INTERNAL)
    @SpringBootTest(classes = {TopolithTestModesTest.Host.class, OwnershipPool.class},
            properties = {"spring.cloud.refresh.enabled=false", "spring.flyway.enabled=false"})
    static class AotScenario { }

    @Configuration(proxyBeanMethods = false)
    static class OwnershipPool {
        @Bean HikariDataSource ownershipPool() {
            var source = new org.h2.jdbcx.JdbcDataSource();
            source.setURL("jdbc:h2:mem:ownership-aot;DATABASE_TO_LOWER=TRUE");
            var pool = new HikariDataSource();
            pool.setDataSource(source);
            return pool;
        }

        @Bean(defaultCandidate = false) AbstractDataSource declaredPool() {
            return new SimpleDriverDataSource(new org.h2.Driver(), "jdbc:h2:mem:ownership-aot-declared");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ProxyHost {
        @Bean
        RestClient.Builder restClientBuilder() { return RestClient.builder(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class FrozenProvider {
        @Bean
        InvoicesImpl invoices() { return new InvoicesImpl(); }

        @Bean
        static BeanNameAutoProxyCreator frozenInvoices(Environment environment) {
            var creator = new BeanNameAutoProxyCreator();
            creator.setBeanNames("invoices");
            creator.setProxyTargetClass(true);
            creator.setProxyClassLoader(InvoicesImpl.class.getClassLoader());
            creator.setFrozen(environment.getProperty("test.frozen", Boolean.class, true));
            creator.setOrder(Ordered.HIGHEST_PRECEDENCE);
            creator.setInterceptorNames("passthrough");
            return creator;
        }

        @Bean
        static MethodInterceptor passthrough() { return invocation -> invocation.proceed(); }
    }

    private static Invoice invoice() { return new Invoice("first", new Line("a", 2), new Line("b", 3)); }

    private static void assertByValue(Invoices invoices) {
        Invoice argument = invoice();
        assertEquals(5, invoices.total(argument));
        InvoicesImpl provider = AopTestUtils.getUltimateTargetObject(invoices);
        assertNotSame(argument, provider.lastArgument);
        assertNotSame(provider.held, invoices.held());
    }
}
