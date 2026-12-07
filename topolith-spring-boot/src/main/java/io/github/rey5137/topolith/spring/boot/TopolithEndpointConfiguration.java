package io.github.rey5137.topolith.spring.boot;

import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.boot.internal.GatewayFilterNames;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(value = Endpoint.class,
        name = "org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint")
class TopolithEndpointConfiguration {
    @Bean
    @ConditionalOnAvailableEndpoint
    TopolithEndpoint topolithEndpoint(Topology topolithTopology, TopolithRefreshStatus status,
            TopologyResolver.Resolution resolution, ObjectProvider<GatewayTargets> targets,
            ObjectProvider<GatewayFilterNames> filters, ConfigurableEnvironment environment) {
        return new TopolithEndpoint(topolithTopology, status, () -> AudienceStatus.describe(resolution.audiences(),
                resolution.gatewayRoutes(), targets.getIfAvailable(), filters.getIfAvailable()), environment);
    }
}
