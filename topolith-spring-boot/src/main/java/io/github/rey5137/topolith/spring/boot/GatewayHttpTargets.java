package io.github.rey5137.topolith.spring.boot;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import io.github.rey5137.topolith.spring.boot.internal.GatewayTargets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.boot.http.client.autoconfigure.service.HttpServiceClientProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.env.Environment;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;

/**
 * Each gateway HTTP target's client, one per module, built on first use (R-AUD-03): the module's R-EXT-03 timeouts and
 * Boot group settings, no redirect following (the client gets the 3xx), and for a loopback module its R-EXT-10
 * injection on the module's own fault sequence. None of the module's contract retry or breaker applies (AC-AUD-13).
 */
final class GatewayHttpTargets implements GatewayTargets {
    private final TopologyResolver.Resolution resolution;
    private final Environment environment;
    private final ObjectProvider<LoopbackEndpoints> loopback;
    private final ObjectProvider<HttpServiceClientProperties> properties;
    private final ObjectProvider<SslBundles> sslBundles;
    private final ObjectProvider<HttpClientSettings> defaults;
    private final ObjectProvider<ClientHttpRequestFactoryBuilder<?>> factories;
    private final Map<String, HttpTarget> targets = new ConcurrentHashMap<>();

    GatewayHttpTargets(TopologyResolver.Resolution resolution, Environment environment,
            ObjectProvider<LoopbackEndpoints> loopback, ObjectProvider<HttpServiceClientProperties> properties,
            ObjectProvider<SslBundles> sslBundles, ObjectProvider<HttpClientSettings> defaults,
            ObjectProvider<ClientHttpRequestFactoryBuilder<?>> factories) {
        this.resolution = resolution;
        this.environment = environment;
        this.loopback = loopback;
        this.properties = properties;
        this.sslBundles = sslBundles;
        this.defaults = defaults;
        this.factories = factories;
    }

    @Override
    public List<GatewayRoute> routes() {
        return resolution.gatewayRoutes();
    }

    @Override
    public HttpTarget http(GatewayRoute route) {
        if (route.mode() != Mode.LOOPBACK && route.mode() != Mode.EXTERNAL) {
            throw new IllegalArgumentException("module '" + route.module() + "' has mode " + route.mode().id()
                    + ", which has no HTTP gateway target");
        }
        return targets.computeIfAbsent(route.module(), id -> create(id, route.mode()));
    }

    private HttpTarget create(String id, Mode mode) {
        Binder binder = Binder.get(environment);
        Duration connect = timeout(binder, id, "connect-timeout", ExternalClientProperties.CONNECT_TIMEOUT_DEFAULT);
        Duration read = timeout(binder, id, "read-timeout", ExternalClientProperties.READ_TIMEOUT_DEFAULT);
        HttpClientSettings settings = ExternalClientSwapConfiguration.settings(id, properties, sslBundles, defaults)
                .withTimeouts(connect, read).withRedirects(HttpRedirects.DONT_FOLLOW);
        ClassLoader loader = GatewayHttpTargets.class.getClassLoader();
        RestClient.Builder builder = RestClient.builder().requestFactory(
                TestRecordingHeader.strip(factories.getIfAvailable(
                        () -> ClientHttpRequestFactoryBuilder.detect(loader)).build(settings)));
        if (mode == Mode.LOOPBACK) {
            LoopbackEndpoints endpoints = loopback.getObject();
            ClientHttpRequestInterceptor injection = endpoints.injection(id, LoopbackFaults.read(binder, id), read);
            if (injection != null) {
                builder.requestInterceptor(injection);
            }
            return new HttpTarget(() -> {
                String root = endpoints.root();
                return root == null ? null : URI.create(root);
            }, builder.build());
        }
        String source = TopologyResolver.MODES + "." + id + ".remote.";
        String url = environment.getProperty(source + "url");
        URI base = URI.create(url != null && !url.isBlank() ? AudienceSettings.stripSlash(url.trim())
                : ExternalClientProperties.serviceUrl(environment.getProperty(source + "service-id", "")));
        return new HttpTarget(() -> base, builder.build());
    }

    /** As for the module's contract client: its Topolith key, its Boot group key, Boot's global key, the default. */
    private static Duration timeout(Binder binder, String id, String key, String fallback) {
        return binder.bind(TopologyResolver.MODES + "." + id + ".remote." + key, Duration.class)
                .orElseGet(() -> binder.bind(ExternalClientProperties.groupPrefix(id) + key, Duration.class)
                        .orElseGet(() -> binder.bind("spring.http.clients." + key, Duration.class)
                                .orElseGet(() -> DurationStyle.detectAndParse(fallback))));
    }
}
