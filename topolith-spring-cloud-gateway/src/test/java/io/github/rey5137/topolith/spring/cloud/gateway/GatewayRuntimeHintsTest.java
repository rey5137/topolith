package io.github.rey5137.topolith.spring.cloud.gateway;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.web.servlet.function.ServerRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayRuntimeHintsTest {
    @Test
    void ac_aot_09_gateway_wrappers_have_the_exact_jdk_proxy_hints_from_the_registered_registrar() {
        RuntimeHintsRegistrar registrar = SpringFactoriesLoader.forResourceLocation("META-INF/spring/aot.factories")
                .load(RuntimeHintsRegistrar.class).stream()
                .filter(candidate -> candidate.getClass().getName().equals(
                        "io.github.rey5137.topolith.spring.cloud.gateway.GatewayRuntimeHints"))
                .findFirst().orElseThrow();
        RuntimeHints hints = new RuntimeHints();
        registrar.registerHints(hints, getClass().getClassLoader());

        assertEquals(2, hints.proxies().jdkProxyHints().count());
        assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(HttpServletResponse.class).test(hints));
        assertTrue(RuntimeHintsPredicates.proxies().forInterfaces(ServerRequest.class).test(hints));
        for (var method : ServerRequest.class.getMethods()) {
            assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(method).test(hints), method.toString());
        }
    }
}
