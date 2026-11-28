package io.github.rey5137.topolith.spring.boot;

import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.autoconfigure.service.HttpServiceClientProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * The gateway targets of a servlet host with an enabled gateway (R-AUD-03), for topolith-spring-cloud-gateway to route
 * (D-147). Imported only when a gateway is enabled, so a host without one has no such bean (INV-2).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class GatewayConfiguration {
    @Bean
    static GatewayTargets topolithGatewayTargets(BeanFactory beanFactory, Environment environment,
            ObjectProvider<LoopbackEndpoints> loopback, ObjectProvider<HttpServiceClientProperties> properties,
            ObjectProvider<SslBundles> sslBundles, ObjectProvider<HttpClientSettings> defaults,
            ObjectProvider<ClientHttpRequestFactoryBuilder<?>> factories) {
        return new GatewayHttpTargets(beanFactory.getBean(TopologyResolver.RESOLUTION_BEAN,
                TopologyResolver.Resolution.class), environment, loopback, properties, sslBundles, defaults,
                factories);
    }
}
