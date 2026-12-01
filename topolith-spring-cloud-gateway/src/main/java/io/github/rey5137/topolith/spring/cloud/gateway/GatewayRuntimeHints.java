package io.github.rey5137.topolith.spring.cloud.gateway;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.web.servlet.function.ServerRequest;

/** Runtime wrappers shared by every audience route, independent of module placement (AC-AOT-09). */
final class GatewayRuntimeHints implements RuntimeHintsRegistrar {
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        hints.proxies().registerJdkProxy(HttpServletResponse.class);
        hints.proxies().registerJdkProxy(ServerRequest.class);
        // BodyLimit and HttpGatewayTarget delegate the proxy's interface methods through Method.invoke.
        hints.reflection().registerType(ServerRequest.class, MemberCategory.INVOKE_PUBLIC_METHODS);
    }
}
