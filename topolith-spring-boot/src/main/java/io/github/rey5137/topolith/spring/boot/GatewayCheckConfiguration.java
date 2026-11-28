package io.github.rey5137.topolith.spring.boot;

import java.util.List;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithException;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

/**
 * TL0056 when an enabled gateway lacks what it needs, checked once the web application type is known (D-154). A
 * reactive host matches neither part, so its TL0028 ({@link ReactiveExposureConfiguration}) wins whatever its class
 * path. Imported only when a gateway is enabled. Eager, so lazy initialization cannot skip it.
 */
@Configuration(proxyBeanMethods = false)
class GatewayCheckConfiguration {
    private static void check(TopologyResolver.Resolution resolution, Environment environment,
            ConfigurableListableBeanFactory beans, boolean servlet) {
        List<Diagnostic> problems = GatewaySettings.dependencies(resolution.gatewayRoutes(), environment,
                beans.getBeanClassLoader(), servlet);
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Lazy(false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class Servlet {
        Servlet(TopologyResolver.Resolution resolution, Environment environment,
                ConfigurableListableBeanFactory beans) {
            check(resolution, environment, beans, true);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Lazy(false)
    @ConditionalOnNotWebApplication
    static class NotWeb {
        NotWeb(TopologyResolver.Resolution resolution, Environment environment,
                ConfigurableListableBeanFactory beans) {
            check(resolution, environment, beans, false);
        }
    }
}
