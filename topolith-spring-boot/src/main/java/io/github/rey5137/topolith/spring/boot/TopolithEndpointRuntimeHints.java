package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;

import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/** Module-independent actuator payloads and class-presence probes (AC-AOT-13, AC-AOT-15). */
final class TopolithEndpointRuntimeHints implements RuntimeHintsRegistrar {
    private static final List<String> PROBED_TYPES = List.of(
            "io.github.rey5137.topolith.spring.cloud.TopolithRefreshListener",
            "io.github.rey5137.topolith.spring.cloud.TopolithResilienceAutoConfiguration",
            "io.github.rey5137.topolith.spring.cloud.gateway.TopolithGatewayAutoConfiguration",
            "io.micrometer.core.instrument.MeterRegistry",
            "io.micrometer.observation.ObservationRegistry",
            "jakarta.servlet.http.HttpServletRequest",
            "java.util.concurrent.Callable",
            "java.util.concurrent.CompletionStage",
            "org.slf4j.MDC",
            "org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration",
            "org.springframework.boot.http.client.HttpClientSettings",
            "org.springframework.boot.restclient.autoconfigure.service.HttpServiceClientAutoConfiguration",
            "org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext",
            "org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath",
            "org.springframework.cloud.client.loadbalancer.LoadBalancerRestClientHttpServiceGroupConfigurer",
            "org.springframework.cloud.context.environment.EnvironmentChangeEvent",
            "org.springframework.cloud.context.scope.refresh.RefreshScope",
            "org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction",
            "org.springframework.cloud.loadbalancer.blocking.client.BlockingLoadBalancerClient",
            "org.springframework.http.HttpStatus",
            "org.springframework.http.ProblemDetail",
            "org.springframework.modulith.events.core.EventPublicationRegistry",
            "org.springframework.security.core.context.SecurityContextHolder",
            "org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor",
            "org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken",
            "org.springframework.transaction.PlatformTransactionManager",
            "org.springframework.web.client.RestClient$Builder",
            "org.springframework.web.context.request.RequestContextHolder",
            "org.springframework.web.context.request.async.DeferredResult",
            "org.springframework.web.context.request.async.WebAsyncTask",
            "org.springframework.web.service.registry.AbstractHttpServiceRegistrar",
            "org.springframework.web.servlet.DispatcherServlet",
            "org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter",
            "org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody");

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        // A reachable class can still be invisible to Class.forName in a native image without a type hint.
        PROBED_TYPES.forEach(name -> hints.reflection().registerTypeIfPresent(classLoader, name));
        new BindingReflectionHintsRegistrar().registerReflectionHints(hints.reflection(),
                Map.class, List.class, String.class, Boolean.class);
    }
}
