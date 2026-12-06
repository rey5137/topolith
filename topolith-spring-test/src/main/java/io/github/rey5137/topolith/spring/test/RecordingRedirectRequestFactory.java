package io.github.rey5137.topolith.spring.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.function.Supplier;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.AbstractClientHttpRequest;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;

/** D-236: redirects are handled here, never by the underlying transport. */
final class RecordingRedirectRequestFactory implements ClientHttpRequestFactory {
    private final Supplier<URI> host;
    private final ClientHttpRequestFactory transport;
    private final HttpClient.Redirect redirects;
    private final boolean getOnly;

    RecordingRedirectRequestFactory(Supplier<URI> host, ClientHttpRequestFactory original) {
        this.host = host;
        var settings = RecordingTransports.blocking(original);
        transport = settings.transport();
        redirects = settings.redirects();
        getOnly = settings.getOnly();
    }

    @Override public ClientHttpRequest createRequest(URI uri, HttpMethod method) {
        return new AbstractClientHttpRequest() {
            private final ByteArrayOutputStream body = new ByteArrayOutputStream();
            @Override public URI getURI() { return uri; }
            @Override public HttpMethod getMethod() { return method; }
            @Override protected OutputStream getBodyInternal(HttpHeaders headers) { return body; }
            @Override protected ClientHttpResponse executeInternal(HttpHeaders headers) throws IOException {
                URI target = uri;
                HttpMethod verb = method;
                byte[] bytes = body.toByteArray();
                for (int hop = 0; hop <= RecordingRedirects.LIMIT; hop++) {
                    if (!RecordingHttpSupport.sameHost(target, host.get())) {
                        headers.remove(TestRecordingHeader.NAME);
                    }
                    var outgoing = transport.createRequest(target, verb);
                    outgoing.getHeaders().putAll(headers);
                    outgoing.getAttributes().putAll(getAttributes());
                    if (bytes.length > 0) { outgoing.getBody().write(bytes); }
                    var response = outgoing.execute();
                    int status = response.getStatusCode().value();
                    URI location = response.getHeaders().getLocation();
                    if (!RecordingRedirects.follows(status, location)
                            || getOnly && (status == 308 || !Boolean.TRUE.equals(outgoing.getAttributes()
                                    .get(RecordingTransports.SIMPLE_FOLLOW))
                                    || !target.getScheme().equalsIgnoreCase(target.resolve(location).getScheme()))
                            || !RecordingTransports.follows(redirects, target, target.resolve(location))) {
                        return response;
                    }
                    response.close();
                    if (hop == RecordingRedirects.LIMIT) { throw new IOException("Recording redirect limit exceeded"); }
                    URI next;
                    try { next = RecordingRedirects.target(target, location); }
                    catch (IllegalArgumentException failure) { throw new IOException(failure); }
                    if (!RecordingHttpSupport.sameHost(target, next)) {
                        headers.remove(HttpHeaders.AUTHORIZATION);
                        headers.remove(HttpHeaders.COOKIE);
                    }
                    HttpMethod nextMethod = RecordingRedirects.method(status, verb);
                    if (nextMethod != verb) {
                        bytes = new byte[0];
                        headers.remove(HttpHeaders.CONTENT_LENGTH);
                        headers.remove(HttpHeaders.CONTENT_TYPE);
                        headers.remove(HttpHeaders.TRANSFER_ENCODING);
                    }
                    verb = nextMethod;
                    target = next;
                }
                throw new IOException("Recording redirect limit exceeded");
            }
        };
    }
}
