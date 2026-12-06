package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.net.URI;
import java.util.function.Supplier;

import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import org.apache.hc.client5.http.classic.ExecChain;
import org.apache.hc.client5.http.classic.ExecChainHandler;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.util.ReflectionUtils;

/** Adds a context-scoped hook inside Apache's redirect chain, retaining its client and redirect strategy. */
final class RecordingApacheRedirects {
    private static final String STATE = RecordingApacheRedirects.class.getName();

    private RecordingApacheRedirects() { }

    static ClientHttpRequestFactory guard(HttpComponentsClientHttpRequestFactory factory, Supplier<URI> host) {
        var client = factory.getHttpClient();
        synchronized (client) {
            var chainField = ReflectionUtils.findField(client.getClass(), "execChain");
            if (chainField == null) { return null; }
            ReflectionUtils.makeAccessible(chainField);
            Object chain = ReflectionUtils.getField(chainField, client);
            boolean installed = false;
            for (int depth = 0; chain != null && depth < 64; depth++) {
                Object handler = RecordingTransports.field(chain, "handler");
                if (handler instanceof Guard) { installed = true; break; }
                if (handler.getClass().getName().equals("org.apache.hc.client5.http.impl.classic.MainClientExec")) {
                    var field = ReflectionUtils.findField(chain.getClass(), "handler");
                    try {
                        ReflectionUtils.makeAccessible(field);
                        ReflectionUtils.setField(field, chain, new Guard((ExecChainHandler) handler));
                    } catch (RuntimeException denied) {
                        return null;
                    }
                    installed = true;
                    break;
                }
                chain = RecordingTransports.field(chain, "next");
            }
            if (!installed) { return null; }
        }
        return (uri, method) -> {
            var request = factory.createRequest(uri, method);
            var context = (HttpContext) RecordingTransports.field(request, "httpContext");
            context.setAttribute(STATE, new State(host));
            return request;
        };
    }

    private static final class State {
        private final Supplier<URI> host;
        private boolean leftHost;
        State(Supplier<URI> host) { this.host = host; }
    }

    private record Guard(ExecChainHandler delegate) implements ExecChainHandler {
        @Override public ClassicHttpResponse execute(ClassicHttpRequest request, ExecChain.Scope scope,
                ExecChain chain) throws IOException, HttpException {
            if (scope.clientContext.getAttribute(STATE) instanceof State state) {
                URI target = URI.create(scope.route.getTargetHost().toURI()).resolve(request.getRequestUri());
                state.leftHost |= !RecordingHttpSupport.sameHost(target, state.host.get());
                if (state.leftHost) { request.removeHeaders(TestRecordingHeader.NAME); }
            }
            return delegate.execute(request, scope, chain);
        }
    }
}
