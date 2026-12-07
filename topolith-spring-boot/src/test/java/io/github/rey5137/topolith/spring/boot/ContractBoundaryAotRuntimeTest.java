package io.github.rey5137.topolith.spring.boot;

import java.net.http.HttpClient;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.errorfixture.boundary.BoundaryService;
import io.github.rey5137.topolith.spring.boot.errorfixture.boundary.api.BoundaryContract;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** The boundary's AOT-runtime failures: a contract name lost since the build (TL0063) and D-187's native limit. */
class ContractBoundaryAotRuntimeTest {
    private static final String MISSING = "io.github.rey5137.topolith.absent.MissingContract";

    @Test
    void ac_aot_02_unloadable_listed_contract_of_an_owned_definition_fails_with_tl0063() {
        // path 1: the definition's owner lists a contract that no longer loads; the owned configuration comes first
        runner(true, Set.of(BoundaryContract.class.getName(), MISSING), Set.of(MISSING))
                .withUserConfiguration(JvmBoundary.class, ClassProvider.class).run(context -> {
                    TopolithException failure = failure(context);
                    assertEquals(TopolithCode.TL0063, failure.code());
                    assertTrue(failure.getMessage().contains("bean 'contractBoundaryAotRuntimeTest.ClassProvider'"),
                            failure.getMessage());
                    assertTrue(failure.getMessage().contains(MISSING), failure.getMessage());
                });
    }

    @Test
    void ac_aot_02_unloadable_provided_contract_of_the_owning_module_fails_with_tl0063() {
        // path 2: no listed contract, so the class's module and its provides decide
        runner(true, Set.of(BoundaryContract.class.getName(), MISSING), Set.of())
                .withUserConfiguration(JvmBoundary.class, ClassProvider.class).run(context -> {
                    TopolithException failure = failure(context);
                    assertEquals(TopolithCode.TL0063, failure.code());
                    assertTrue(failure.getMessage().contains(MISSING), failure.getMessage());
                });
    }

    @Test
    void ac_aot_02_unloadable_contract_name_is_still_skipped_on_a_plain_jvm() {
        runner(false, Set.of(BoundaryContract.class.getName(), MISSING), Set.of(MISSING))
                .withUserConfiguration(JvmBoundary.class, ClassProvider.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(AopUtils.isCglibProxy(context.getBean(BoundaryContract.class)));
                });
    }

    @Test
    void ac_aot_02_owned_bootstrap_class_bean_is_no_contract_drift() {
        // Class.forName(name, false, null) misses every contract; that is not drift
        runner(true, Set.of(BoundaryContract.class.getName()), Set.of(BoundaryContract.class.getName()))
                .withUserConfiguration(JvmBoundary.class, BootstrapProvider.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertFalse(AopUtils.isAopProxy(context.getBean(Clock.class)));
                });
    }

    @Test
    void ac_aot_02_owned_platform_loader_bean_is_no_contract_drift() {
        // the JDK platform loader cannot see a contract either; the bean factory's loader can, so nothing drifted
        runner(true, Set.of(BoundaryContract.class.getName()), Set.of(BoundaryContract.class.getName()))
                .withUserConfiguration(JvmBoundary.class, PlatformProvider.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertFalse(AopUtils.isAopProxy(context.getBean(HttpClient.class)));
                });
    }

    @Test
    void ac_aot_17_native_interface_factory_provider_fails_with_tl0067() {
        runner(true, Set.of(BoundaryContract.class.getName()), Set.of())
                .withUserConfiguration(NativeBoundary.class, InterfaceProvider.class).run(context -> {
                    TopolithException failure = failure(context);
                    assertEquals(TopolithCode.TL0067, failure.code());
                    assertTrue(failure.getMessage().contains("provider bean 'provider'"), failure.getMessage());
                    assertTrue(failure.getMessage().contains(BoundaryService.class.getName()), failure.getMessage());
                });
    }

    @Test
    void ac_aot_17_native_concrete_factory_provider_is_not_tl0067() {
        runner(true, Set.of(BoundaryContract.class.getName()), Set.of())
                .withUserConfiguration(NativeBoundary.class, ClassProvider.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(AopUtils.isCglibProxy(context.getBean(BoundaryContract.class)));
                });
    }

    @Test
    void ac_aot_17_interface_factory_provider_keeps_its_class_proxy_off_native() {
        for (boolean aot : List.of(false, true)) {
            runner(aot, Set.of(BoundaryContract.class.getName()), Set.of())
                    .withUserConfiguration(JvmBoundary.class, InterfaceProvider.class).run(context -> {
                        assertNull(context.getStartupFailure());
                        assertTrue(AopUtils.isCglibProxy(context.getBean(BoundaryContract.class)));
                    });
        }
    }

    @Test
    void ac_aot_17_none_module_interface_factory_is_not_tl0067() {
        new ApplicationContextRunner().withInitializer(context -> {
            var factory = context.getBeanFactory();
            factory.registerSingleton(TopologyResolver.RESOLUTION_BEAN, resolution("none", Set.of(), Set.of()));
            factory.registerSingleton(RecordedTopology.BEAN_NAME, recorded());
        }).withUserConfiguration(NativeBoundary.class, InterfaceProvider.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertFalse(AopUtils.isAopProxy(context.getBean(BoundaryContract.class)));
        });
    }

    /** An internal {@code boundary} module; {@code aot} (always so in a native image) adds the generated snapshot. */
    private static ApplicationContextRunner runner(boolean aot, Set<String> contracts, Set<String> listed) {
        return new ApplicationContextRunner().withInitializer(context -> {
            var factory = context.getBeanFactory();
            factory.registerSingleton(TopologyResolver.RESOLUTION_BEAN, resolution("internal", contracts, listed));
            if (aot) {
                factory.registerSingleton(RecordedTopology.BEAN_NAME, recorded());
            }
        });
    }

    private static TopologyResolver.Resolution resolution(String mode, Set<String> contracts, Set<String> listed) {
        var module = ModuleDescriptor.builder("boundary").packageName(BoundaryService.class.getPackageName())
                .apiPackages(List.of(BoundaryContract.class.getPackageName())).apiVersion("1.0.0")
                .provides(List.of(BoundaryContract.class.getName())).build();
        Topology topology = Topology.resolve(List.of(module), List.of(), Map.of("boundary", mode), null);
        Map<String, String> owners = Map.of(ClassProvider.class.getName(), "boundary",
                InterfaceProvider.class.getName(), "boundary", BootstrapProvider.class.getName(), "boundary",
                PlatformProvider.class.getName(), "boundary");
        Map<String, Set<String>> provided = mode.equals("none") ? Map.of() : Map.of("boundary", contracts);
        Map<String, Set<String>> declared = mode.equals("none") ? Map.of() : Map.of("boundary", listed);
        return new TopologyResolver.Resolution(topology, owners, Map.of(), List.of(), provided, Set.of(), Map.of(),
                Map.of(), Map.of(), Map.of(), declared, Map.of(), List.of(), Set.of(), Map.of());
    }

    private static RecordedTopology recorded() {
        return new RecordedTopology(Map.of("boundary", "internal"), Set.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of());
    }

    private static TopolithException failure(AssertableApplicationContext context) {
        Throwable failure = context.getStartupFailure();
        assertNotNull(failure, "the context should have failed to start");
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TopolithException topolith) {
                return topolith;
            }
        }
        return fail("no TopolithException in the cause chain of " + failure);
    }

    @Configuration(proxyBeanMethods = false)
    static class JvmBoundary {
        @Bean
        static BeanPostProcessor topolithContractBoundary(BeanFactory beanFactory) {
            return new ContractTransactionBoundary(beanFactory, () -> false);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class NativeBoundary {
        @Bean
        static BeanPostProcessor topolithContractBoundary(BeanFactory beanFactory) {
            return new ContractTransactionBoundary(beanFactory, () -> true);
        }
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
    static class PlatformProvider {
        @Bean
        HttpClient httpClient() { return HttpClient.newHttpClient(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class BootstrapProvider {
        @Bean
        Clock clock() { return Clock.systemUTC(); }
    }
}
