package io.github.rey5137.topolith.spring.cloud.gateway;

import java.util.Map;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.TopolithAutoConfiguration;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.filter.FilterBeanFactoryDiscoverer;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The gateway routes of a servlet host with an enabled gateway (R-AUD-03, D-140), only with SCG Server MVC (INV-7) and
 * only when topolith-spring-boot found an enabled gateway, so a host without one gets nothing from this module (INV-2).
 * With SCG Server MVC switched off it backs off too, and topolith-spring-boot fails startup with TL0056 (D-154).
 */
@Incubating
@AutoConfiguration(after = TopolithAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "spring.cloud.gateway.server.webmvc.enabled", matchIfMissing = true)
@ConditionalOnBean(GatewayTargets.class)
public class TopolithGatewayAutoConfiguration {
    @Bean
    HttpGatewayTarget topolithGatewayHttpTarget(GatewayTargets targets,
            ObjectProvider<HttpHeadersFilter.RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<HttpHeadersFilter.ResponseHttpHeadersFilter> responseFilters,
            GatewayMvcProperties properties, ObjectProvider<LoadBalancerClient> balancer) {
        return new HttpGatewayTarget(targets, requestFilters, responseFilters, properties, balancer);
    }

    @Bean
    RouterFunction<ServerResponse> topolithGatewayRoutes(GatewayTargets targets, HttpGatewayTarget http,
            FilterBeanFactoryDiscoverer discoverer) {
        ShortcutFilters filters = new ShortcutFilters(discoverer);
        // one target per mode; an internal module's in-process target has no entry, so its route is not registered
        return new TopolithGatewayRoutes(targets.routes(), Map.of(Mode.LOOPBACK, http, Mode.EXTERNAL, http),
                filters::resolve);
    }
}
