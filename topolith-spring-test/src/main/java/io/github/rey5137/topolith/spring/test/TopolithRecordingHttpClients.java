package io.github.rey5137.topolith.spring.test;

import java.net.URI;

import io.github.rey5137.topolith.core.Incubating;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

/** Explicit R-TEST-07 adapters for clients constructed outside the test context. */
@Incubating
public final class TopolithRecordingHttpClients {
    private TopolithRecordingHttpClients() { }

    /** Adds per-request recording; redirectGuard opts into a Topolith-owned redirect transport (D-236). */
    public static RestTemplate restTemplate(ConfigurableApplicationContext context, URI testHost,
            RestTemplate client, boolean redirectGuard) {
        var support = RecordingHttpSupport.get(context);
        if (support == null) { return client; }
        RecordingRestClients.configure(support, client, () -> testHost,
                redirectGuard, "RestTemplate");
        return client;
    }

    /** Configures a RestClient builder; the global redirect guard also applies. */
    public static RestClient.Builder restClient(ConfigurableApplicationContext context, URI testHost,
            RestClient.Builder builder, boolean redirectGuard) {
        var support = RecordingHttpSupport.get(context);
        if (support == null) { return builder; }
        boolean guard = support.guarded(redirectGuard, () -> testHost);
        support.register("RestClient", guard);
        builder.requestInterceptor(RecordingRestClients.interceptor(support, () -> testHost));
        if (guard) { builder.requestFactory(RecordingTransports.guard(support, () -> testHost,
                RecordingTransports.requestFactory(builder), "RestClient")); }
        return builder;
    }

    /** Configures a WebClient builder; token capture happens when each request is exchanged. */
    public static WebClient.Builder webClient(ConfigurableApplicationContext context, URI testHost,
            WebClient.Builder builder, boolean redirectGuard) {
        var support = RecordingHttpSupport.get(context);
        if (support == null) { return builder; }
        boolean guard = support.guarded(redirectGuard, () -> testHost);
        support.register("WebClient", guard);
        builder.filter(RecordingReactiveClients.filter(support, () -> testHost));
        if (guard) {
            builder.clientConnector(RecordingTransports.connector(builder, () -> testHost, support, "WebClient"));
        }
        return builder;
    }
}
