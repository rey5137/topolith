package io.github.rey5137.topolith.spring.boot;

import java.util.Map;
import java.util.TreeMap;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.servlet.function.support.RouterFunctionMapping;

/** Serves the descriptor-based report only for exposed modules (R-VAL-04, D-200). */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class ExposedHandshakeConfiguration implements ApplicationListener<ContextRefreshedEvent> {
    private final TopologyResolver.Resolution resolution;
    private final EventTransportRuntime events;
    private final ConfigurableListableBeanFactory beans;
    private volatile Map<String, String> documents = Map.of();

    ExposedHandshakeConfiguration(TopologyResolver.Resolution resolution, EventTransportRuntime events,
            ConfigurableListableBeanFactory beans) {
        this.resolution = resolution;
        this.events = events;
        this.beans = beans;
    }

    @Override public void onApplicationEvent(ContextRefreshedEvent event) {
        if (event.getApplicationContext().getAutowireCapableBeanFactory() != beans) { return; }
        var reports = new TreeMap<String, String>();
        resolution.exposed().forEach(id -> reports.put(id, events.handshake(id, resolution.apiVersions().get(id))));
        documents = Map.copyOf(reports);
    }

    /** Ahead of MVC mappings, so wildcard module routes cannot shadow the handshake (D-168). */
    @Bean
    RouterFunctionMapping topolithHandshakes() {
        var routes = RouterFunctions.route();
        resolution.exposed().forEach(id -> routes.GET("/" + id + ModuleHandshake.PATH,
                request -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).body(documents.get(id))));
        var mapping = new RouterFunctionMapping(routes.build());
        mapping.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return mapping;
    }
}
