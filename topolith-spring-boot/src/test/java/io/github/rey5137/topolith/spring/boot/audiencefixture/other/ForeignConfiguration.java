package io.github.rey5137.topolith.spring.boot.audiencefixture.other;

import io.github.rey5137.topolith.spring.boot.ContextCarrier;
import io.github.rey5137.topolith.spring.boot.TenantContext;
import io.github.rey5137.topolith.spring.boot.audiencefixture.foreign.api.ForeignController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("foreign")
public class ForeignConfiguration {
    @Bean
    ForeignController foreignController(TenantContext tenant, ContextCarrier carrier, HttpServletRequest request) {
        return new ForeignController(tenant, carrier, request);
    }
}
