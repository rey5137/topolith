package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.util.Arrays;
import java.util.function.Supplier;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import org.springframework.http.client.reactive.ClientHttpConnector;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import reactor.netty.http.client.HttpClient;

/** Composes Netty's native redirect callbacks without replacing its TLS, timeout or redirect configuration. */
final class RecordingNettyRedirects {
    private RecordingNettyRedirects() { }

    static ClientHttpConnector guard(ReactorClientHttpConnector connector, Supplier<URI> host) {
        if (RecordingTransports.field(connector, "httpClient") == null) { connector.start(); }
        var client = (HttpClient) RecordingTransports.field(connector, "httpClient");
        var config = client.configuration();
        if (config.followRedirectPredicate() != null) {
            client = client.followRedirect(config.followRedirectPredicate(), (headers, request) -> {
                if (config.redirectRequestConsumer() != null) { config.redirectRequestConsumer().accept(request); }
                if (config.redirectRequestBiConsumer() != null) {
                    config.redirectRequestBiConsumer().accept(headers, request);
                }
                if (!RecordingHttpSupport.sameHost(URI.create(request.resourceUrl()), host.get())
                        || Arrays.stream(request.redirectedFrom())
                                .anyMatch(from -> !RecordingHttpSupport.sameHost(URI.create(from), host.get()))) {
                    request.requestHeaders().remove(TestRecordingHeader.NAME);
                }
            });
        }
        return new ReactorClientHttpConnector(client);
    }
}
