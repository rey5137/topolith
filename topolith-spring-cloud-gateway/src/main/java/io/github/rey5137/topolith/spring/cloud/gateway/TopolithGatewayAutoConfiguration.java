package io.github.rey5137.topolith.spring.cloud.gateway;

import java.util.Map;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.TopolithAutoConfiguration;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.error.ErrorPageRegistrar;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.filter.FilterBeanFactoryDiscoverer;
import org.springframework.cloud.gateway.server.mvc.filter.FormFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationConvention;
import org.springframework.core.env.Environment;
import org.springframework.util.unit.DataSize;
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
    GatewayBypass.Registration topolithGatewayBypass(GatewayTargets targets) {
        return new GatewayBypass.Registration(targets.routes());
    }

    @Bean
    HttpGatewayTarget topolithGatewayHttpTarget(GatewayTargets targets,
            ObjectProvider<HttpHeadersFilter.RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<HttpHeadersFilter.ResponseHttpHeadersFilter> responseFilters,
            GatewayMvcProperties properties, ObjectProvider<LoadBalancerClient> balancer,
            GatewayBypass.Registration topolithGatewayBypass) {
        return new HttpGatewayTarget(targets, requestFilters, responseFilters, properties, balancer,
                topolithGatewayBypass.filter());
    }

    /**
     * The in-process target parses form fields as the HTTP target hop does (D-158): SCG's form filter keeps a form
     * body as the body, and without it Tomcat parses one up to its {@code max-http-form-post-size}. It observes its
     * forward with Boot's server request convention and name, and answers failures with Boot's error page.
     */
    @Bean
    InternalGatewayTarget topolithGatewayInternalTarget(
            ObjectProvider<HttpHeadersFilter.RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<HttpHeadersFilter.ResponseHttpHeadersFilter> responseFilters,
            ObjectProvider<FormFilter> formFilter, ObjectProvider<ObservationRegistry> registry,
            ObjectProvider<ServerRequestObservationConvention> convention,
            ObjectProvider<ErrorPageRegistrar> errorPages, Environment environment) {
        Binder binder = Binder.get(environment);
        long maxFormSize = formFilter.getIfAvailable() != null ? 0 : binder
                .bind("server.tomcat.max-http-form-post-size", DataSize.class).map(DataSize::toBytes)
                .orElse(DataSize.ofMegabytes(2).toBytes());
        String name = environment.getProperty("management.observations.http.server.requests.name",
                "http.server.requests");
        return new InternalGatewayTarget(requestFilters, responseFilters, registry,
                convention.getIfAvailable(() -> new DefaultServerRequestObservationConvention(name)), maxFormSize,
                errorPages, environment.getProperty("server.error.path", "/error"));
    }

    @Bean
    ShortcutFilters topolithGatewayFilterNames(FilterBeanFactoryDiscoverer discoverer) {
        return new ShortcutFilters(discoverer);
    }

    @Bean
    RouterFunction<ServerResponse> topolithGatewayRoutes(GatewayTargets targets, HttpGatewayTarget http,
            InternalGatewayTarget internal, ShortcutFilters filters) {
        return new TopolithGatewayRoutes(targets.routes(),
                Map.of(Mode.INTERNAL, internal, Mode.LOOPBACK, http, Mode.EXTERNAL, http), filters::resolve,
                filters::validate);
    }
}
