package io.github.rey5137.topolith.spring.boot.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.util.Map;

import io.github.rey5137.topolith.core.Incubating;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.StreamingHttpOutputMessage;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;

/** Internal boundary for the test-only HTTP recording carrier. */
@Incubating
public final class TestRecordingHeader {
    public static final String NAME = "X-Topolith-Test-Recording";

    private TestRecordingHeader() { }

    public static ClientHttpRequestFactory strip(ClientHttpRequestFactory target) {
        return (uri, method) -> {
            ClientHttpRequest request = target.createRequest(uri, method);
            return request instanceof StreamingHttpOutputMessage ? new StreamingRequest(request)
                    : new StrippingRequest(request);
        };
    }

    private static class StrippingRequest implements ClientHttpRequest {
        final ClientHttpRequest target;
        StrippingRequest(ClientHttpRequest target) { this.target = target; }
        @Override public HttpMethod getMethod() { return target.getMethod(); }
        @Override public URI getURI() { return target.getURI(); }
        @Override public Map<String, Object> getAttributes() { return target.getAttributes(); }
        @Override public HttpHeaders getHeaders() { return target.getHeaders(); }
        @Override public OutputStream getBody() throws IOException { return target.getBody(); }
        @Override public ClientHttpResponse execute() throws IOException {
            target.getHeaders().remove(NAME);
            return target.execute();
        }
    }

    private static final class StreamingRequest extends StrippingRequest implements StreamingHttpOutputMessage {
        StreamingRequest(ClientHttpRequest target) { super(target); }
        @Override public void setBody(Body body) { ((StreamingHttpOutputMessage) target).setBody(body); }
    }
}
