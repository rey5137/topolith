package io.github.rey5137.topolith.spring.boot;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import io.github.rey5137.topolith.spring.boot.internal.ResilienceRefresh;
import org.springframework.core.Ordered;

/**
 * Activates the internal modules (D-30). It is ordered first and imports a non-deferred selector, so a module's beans
 * are parsed before the conditions of every later auto-configuration are evaluated.
 */
@Incubating
@AutoConfiguration
@AutoConfigureOrder(Ordered.HIGHEST_PRECEDENCE)
@Import({TopolithModuleImportSelector.class, TopolithEndpointConfiguration.class,
        ModuleClientsCheckConfiguration.class, EventListenerConfiguration.class})
public class TopolithAutoConfiguration {

    @Bean
    static TopolithBoundaryCheck topolithBoundaryCheck() {
        return new TopolithBoundaryCheck();
    }

    /** The persistence checks that need no persistence library (D-32). */
    @Bean
    static TopolithPersistenceCheck topolithPersistenceCheck() {
        return new TopolithPersistenceCheck();
    }

    @Bean
    @Lazy(false)
    EventListenerCheck topolithEventListenerCheck(
            org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans) {
        return new EventListenerCheck(beans);
    }

    @Bean
    @Lazy(false)
    EventTransportRuntime topolithEventTransportRuntime(
            org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans,
            Environment environment) {
        // AOT skips import selectors; the Modulith post-processor can request this before the boundary check.
        var topology = TopologyResolver.resolve(beans, environment, beans.getBeanClassLoader()).topology();
        return new EventTransportRuntime(beans, environment, topology);
    }

    /** What a refresh left behind, read by the actuator endpoint (D-50). */
    @Bean
    static TopolithRefreshStatus topolithRefreshStatus() {
        return new TopolithRefreshStatus();
    }

    /** Eager, so a refresh is compared with the environment the application started with. */
    @Bean
    @Lazy(false)
    TopolithRefresh topolithRefresh(Environment environment, Topology topology, TopolithRefreshStatus status,
            ObjectProvider<ExternalClientEndpoints> endpoints, ObjectProvider<ResilienceRefresh> resilience,
            ObjectProvider<RecordedTopology> recorded) {
        TopolithRefresh refresh = new TopolithRefresh(environment, topology, status, endpoints, resilience);
        if (recorded.getIfAvailable() != null) {
            refresh.freeze();
        }
        return refresh;
    }

    /** Eager, so lazy initialization cannot skip the readiness checks (D-24). */
    @Bean
    @Lazy(false)
    VersionReadiness topolithVersionReadiness(BeanFactory beanFactory) {
        return new VersionReadiness(beanFactory);
    }
}
