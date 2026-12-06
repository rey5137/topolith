package io.github.rey5137.topolith.spring.test;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;

import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.ClientHttpConnector;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.ClassUtils;

/** Retains the replaced transport's policy and settings while disabling automatic redirects. */
final class RecordingTransports {
    static final String SIMPLE_FOLLOW = RecordingTransports.class.getName() + ".simpleFollow";
    private RecordingTransports() { }

    record Blocking(ClientHttpRequestFactory transport, HttpClient.Redirect redirects, boolean getOnly) { }
    record Reactive(ClientHttpConnector transport, HttpClient.Redirect redirects) { }

    static Blocking blocking(ClientHttpRequestFactory original) {
        original = unwrap(original);
        if (original instanceof JdkClientHttpRequestFactory) {
            var client = (HttpClient) field(original, "httpClient");
            var copy = new JdkClientHttpRequestFactory(withoutRedirects(client),
                    (java.util.concurrent.Executor) field(original, "executor"));
            var timeout = (Duration) field(original, "readTimeout");
            if (timeout != null) { copy.setReadTimeout(timeout); }
            copy.enableCompression((boolean) field(original, "compression"));
            return new Blocking(copy, client.followRedirects(), false);
        }
        if (original instanceof SimpleClientHttpRequestFactory) {
            var factory = original;
            ClientHttpRequestFactory copy = (uri, method) -> {
                var request = factory.createRequest(uri, method);
                var connection = (HttpURLConnection) field(request, "connection");
                request.getAttributes().put(SIMPLE_FOLLOW, connection.getInstanceFollowRedirects());
                connection.setInstanceFollowRedirects(false);
                return request;
            };
            return new Blocking(copy, HttpClient.Redirect.NORMAL, true);
        }
        throw ModuleCallRecorder.unavailable("Cannot retain redirect policy/settings for " + original.getClass());
    }

    static ClientHttpRequestFactory unwrap(ClientHttpRequestFactory factory) {
        while (factory instanceof org.springframework.http.client.AbstractClientHttpRequestFactoryWrapper) {
            factory = (ClientHttpRequestFactory) field(factory, "requestFactory");
        }
        return factory;
    }

    static Reactive reactive(ClientHttpConnector original) {
        if (!(original instanceof JdkClientHttpConnector)) {
            throw ModuleCallRecorder.unavailable("Cannot retain redirect policy/settings for " + original.getClass());
        }
        var client = (HttpClient) field(original, "httpClient");
        var copy = new JdkClientHttpConnector(withoutRedirects(client));
        var timeout = (Duration) field(original, "readTimeout");
        if (timeout != null) { copy.setReadTimeout(timeout); }
        copy.setBufferFactory((org.springframework.core.io.buffer.DataBufferFactory) field(original, "bufferFactory"));
        copy.setCookieParser((org.springframework.http.ResponseCookie.Parser) field(original, "cookieParser"));
        return new Reactive(copy, client.followRedirects());
    }

    private static HttpClient withoutRedirects(HttpClient original) {
        if (original.followRedirects() == HttpClient.Redirect.NEVER) { return original; }
        var builder = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .sslContext(original.sslContext()).sslParameters(original.sslParameters()).version(original.version());
        original.connectTimeout().ifPresent(builder::connectTimeout);
        original.executor().ifPresent(builder::executor);
        original.proxy().ifPresent(builder::proxy);
        original.authenticator().ifPresent(builder::authenticator);
        original.cookieHandler().ifPresent(builder::cookieHandler);
        return builder.build();
    }

    static boolean follows(HttpClient.Redirect policy, URI from, URI to) {
        return policy != HttpClient.Redirect.NEVER && (policy == HttpClient.Redirect.ALWAYS
                || !"https".equalsIgnoreCase(from.getScheme()) || !"http".equalsIgnoreCase(to.getScheme()));
    }

    static Object field(Object target, String name) {
        var field = ReflectionUtils.findField(target.getClass(), name);
        if (field == null) { throw ModuleCallRecorder.unavailable("Missing HTTP transport setting " + name); }
        ReflectionUtils.makeAccessible(field);
        return ReflectionUtils.getField(field, target);
    }

    static Object invoke(Object target, String name) {
        var method = ReflectionUtils.findMethod(target.getClass(), name);
        if (method == null) { throw ModuleCallRecorder.unavailable("Missing HTTP transport accessor " + name); }
        ReflectionUtils.makeAccessible(method);
        return ReflectionUtils.invokeMethod(method, target);
    }

    static ClientHttpRequestFactory requestFactory(Object restBuilder) {
        return (ClientHttpRequestFactory) invoke(restBuilder, "initRequestFactory");
    }

    static ClientHttpRequestFactory guard(RecordingHttpSupport support, Supplier<URI> host,
            ClientHttpRequestFactory original, String name) {
        var transport = unwrap(original);
        if (ClassUtils.isPresent("org.apache.hc.client5.http.classic.HttpClient", null)
                && transport instanceof org.springframework.http.client.HttpComponentsClientHttpRequestFactory apache) {
            var guarded = RecordingApacheRedirects.guard(apache, host);
            if (guarded != null) { return guarded; }
        }
        if (transport instanceof JdkClientHttpRequestFactory || transport instanceof SimpleClientHttpRequestFactory) {
            return new RecordingRedirectRequestFactory(host, original);
        }
        support.register(name + " [" + transport.getClass().getName() + "]", false);
        return original;
    }

    static ClientHttpConnector connector(Object builder, Supplier<URI> host, RecordingHttpSupport support,
            String name) {
        var connector = (ClientHttpConnector) field(builder, "connector");
        if (connector == null) { connector = (ClientHttpConnector) invoke(builder, "initConnector"); }
        if (ClassUtils.isPresent("reactor.netty.http.client.HttpClient", null)
                && connector instanceof org.springframework.http.client.reactive.ReactorClientHttpConnector netty) {
            return RecordingNettyRedirects.guard(netty, host);
        }
        if (connector instanceof JdkClientHttpConnector) { return new RecordingRedirectConnector(host, connector); }
        support.register(name + " [" + connector.getClass().getName() + "]", false);
        return connector;
    }
}
