package io.github.rey5137.topolith.spring.test;

import java.net.URI;
import java.net.http.HttpClient;
import java.util.function.Function;
import java.util.function.Supplier;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import org.reactivestreams.Publisher;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ClientHttpConnector;
import org.springframework.http.client.reactive.ClientHttpRequest;
import org.springframework.http.client.reactive.ClientHttpRequestDecorator;
import org.springframework.http.client.reactive.ClientHttpResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** D-236's reactive transport, including bounded redirect following and response release. */
final class RecordingRedirectConnector implements ClientHttpConnector {
    private final Supplier<URI> host;
    private final ClientHttpConnector transport;
    private final HttpClient.Redirect redirects;

    RecordingRedirectConnector(Supplier<URI> host, ClientHttpConnector original) {
        this.host = host;
        var settings = RecordingTransports.reactive(original);
        transport = settings.transport();
        redirects = settings.redirects();
    }

    @Override public Mono<ClientHttpResponse> connect(HttpMethod method, URI uri,
            Function<? super ClientHttpRequest, Mono<Void>> callback) {
        return follow(method, uri, callback, 0, false, false, false);
    }

    private Mono<ClientHttpResponse> follow(HttpMethod method, URI uri,
            Function<? super ClientHttpRequest, Mono<Void>> callback, int hop,
            boolean leftHost, boolean dropBody, boolean dropCredentials) {
        boolean strip = leftHost || !RecordingHttpSupport.sameHost(uri, host.get());
        return transport.connect(method, uri, request -> {
            request.beforeCommit(() -> {
                if (strip) { request.getHeaders().remove(TestRecordingHeader.NAME); }
                if (dropCredentials) {
                    request.getHeaders().remove(HttpHeaders.AUTHORIZATION);
                    request.getHeaders().remove(HttpHeaders.COOKIE);
                    request.getCookies().clear();
                }
                if (dropBody) {
                    request.getHeaders().remove(HttpHeaders.CONTENT_LENGTH);
                    request.getHeaders().remove(HttpHeaders.CONTENT_TYPE);
                    request.getHeaders().remove(HttpHeaders.TRANSFER_ENCODING);
                }
                return Mono.empty();
            });
            if (!dropBody) { return callback.apply(request); }
            return callback.apply(new ClientHttpRequestDecorator(request) {
                @Override public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
                    return Flux.from(body).doOnNext(DataBufferUtils::release).then(Mono.defer(request::setComplete));
                }
                @Override public Mono<Void> writeAndFlushWith(
                        Publisher<? extends Publisher<? extends DataBuffer>> body) {
                    return Flux.from(body).concatMap(Flux::from).doOnNext(DataBufferUtils::release)
                            .then(Mono.defer(request::setComplete));
                }
            });
        }).flatMap(response -> {
            int status = response.getStatusCode().value();
            URI location = response.getHeaders().getLocation();
            if (!RecordingRedirects.follows(status, location)
                    || !RecordingTransports.follows(redirects, uri, uri.resolve(location))) {
                return Mono.just(response);
            }
            return response.getBody().doOnNext(DataBufferUtils::release).then(Mono.defer(() -> {
                if (hop == RecordingRedirects.LIMIT) {
                    return Mono.error(new IllegalStateException("Recording redirect limit exceeded"));
                }
                URI next = RecordingRedirects.target(uri, location);
                HttpMethod nextMethod = RecordingRedirects.method(status, method);
                return follow(nextMethod, next, callback, hop + 1, strip, dropBody || nextMethod != method,
                        dropCredentials || !RecordingHttpSupport.sameHost(uri, next));
            }));
        });
    }
}
