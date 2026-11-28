package io.github.rey5137.topolith.spring.boot;

import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.context.WebApplicationContext;

/** Keeps audience and route checks eager, including for a non-web host. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping")
class AudienceConfiguration {
    @Bean
    static ListedContractRoutes topolithListedContractRoutes() {
        return new ListedContractRoutes();
    }

    @Bean
    @Lazy(false)
    static RouteCoverageCheck topolithRouteCoverage(ListableBeanFactory beans, ListedContractRoutes routes,
            ApplicationContext context) {
        return new RouteCoverageCheck(beans, routes, context instanceof WebApplicationContext);
    }
}
