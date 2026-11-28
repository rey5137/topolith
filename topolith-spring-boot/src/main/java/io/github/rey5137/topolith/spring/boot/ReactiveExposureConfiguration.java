package io.github.rey5137.topolith.spring.boot;

import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * TL0028: exposure and the gateway are served by Spring MVC only, so an exposed or loopback module, or an enabled
 * gateway, on a reactive host fails startup (D-43, D-44, D-76, D-140). Imported only when a module is exposed or
 * loopback or a gateway is enabled. Eager, so lazy initialization cannot skip it.
 */
@Configuration(proxyBeanMethods = false)
@Lazy(false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
class ReactiveExposureConfiguration {
    ReactiveExposureConfiguration(TopologyResolver.Resolution resolution) {
        if (!resolution.exposed().isEmpty()) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0028, "module(s) " + resolution.exposed()
                    + " are exposed or loopback, but this is a reactive (WebFlux) application and their routes need "
                    + "Spring MVC.", "Remove topolith.modules.<id>.expose.enabled, set a loopback module's mode to "
                    + "internal, or run the provider as a servlet application."));
        }
        Set<String> gateways = new TreeSet<>();
        resolution.gatewayRoutes().forEach(route -> gateways.add(route.audience()));
        if (!gateways.isEmpty()) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0028, "the gateway is enabled for audience(s) "
                    + gateways + ", but this is a reactive (WebFlux) application and a Topolith gateway needs Spring "
                    + "MVC.", "Remove topolith.audiences.<audience>.gateway.enabled, or run the gateway as a servlet "
                    + "application; a reactive gateway can read the actuator's route table instead."));
        }
    }
}
