package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The audience's {@code gateway.max-body-size} (R-AUD-05, D-156), the same in every placement: a body a filter reads
 * is counted against it, a request body until the target is entered and a response body from the target's answer
 * until the filters return. Past it, the request answers 413 and the response 502, before the filter has the body.
 * What the target reads and what is written to the client after the filters is not counted, so a body no filter
 * buffers streams.
 */
final class BodyLimit {
    private static final String STATE = BodyLimit.class.getName() + ".state";

    private BodyLimit() {
    }

    /** The layer outside the route's filters: it arms both limits and answers when one is passed. */
    static HandlerFilterFunction<ServerResponse, ServerResponse> filters(long max) {
        return (request, next) -> {
            State state = new State(max);
            LimitedRequest servlet = new LimitedRequest(request.servletRequest(), state);
            Object previous = servlet.getAttribute(STATE);
            servlet.setAttribute(STATE, state);
            try {
                ServerResponse response = next.handle(limited(request, servlet));
                state.response = false;
                return response;
            } catch (Exception e) {
                for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                    if (cause instanceof TooLarge tooLarge) {
                        if (!tooLarge.request) {
                            close(state.body);
                            close(MvcUtils.getAttribute(request, MvcUtils.CLIENT_RESPONSE_ATTR));
                        }
                        return ServerResponse.status(tooLarge.request ? HttpStatus.CONTENT_TOO_LARGE
                                : HttpStatus.BAD_GATEWAY).build();
                    }
                }
                throw e;
            } finally {
                servlet.setAttribute(STATE, previous);
            }
        };
    }

    /** The layer around the target: the request body is the target's from here, the response the filters'. */
    static HandlerFilterFunction<ServerResponse, ServerResponse> target() {
        return (request, next) -> {
            if (!(request.servletRequest().getAttribute(STATE) instanceof State state)) {
                return next.handle(request);
            }
            state.request = false;
            ServerResponse response = next.handle(request);
            InputStream body = MvcUtils.getAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR);
            if (body != null) {
                state.body = new LimitedResponse(body, state);
                state.response = true;
                MvcUtils.putAttribute(request, MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, state.body);
            }
            return response;
        };
    }

    /** {@code request} reading its body, by servlet stream or by {@code body(...)}, through the limit. */
    private static ServerRequest limited(ServerRequest request, HttpServletRequest servlet) {
        ServerRequest reader = ServerRequest.create(servlet, request.messageConverters());
        return (ServerRequest) Proxy.newProxyInstance(ServerRequest.class.getClassLoader(),
                new Class<?>[] {ServerRequest.class}, (ignored, method, args) -> {
                    if (method.getName().equals("servletRequest")) {
                        return servlet;
                    }
                    try {
                        return method.invoke(method.getName().equals("body") ? reader : request, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static void close(Object closeable) {
        if (closeable instanceof Closeable resource) {
            try {
                resource.close();
            } catch (IOException | RuntimeException e) {
                // the answer is 502 either way
            }
        }
    }

    /** One request's limit; the flags say which body is still counted. */
    static final class State {
        private final long max;
        private boolean request = true;
        private boolean response;
        private InputStream body;

        State(long max) {
            this.max = max;
        }
    }

    /** A body past the limit while a filter reads it. */
    static final class TooLarge extends RuntimeException {
        private final boolean request;

        TooLarge(boolean request, long max) {
            super((request ? "request" : "response") + " body over gateway.max-body-size " + max + " bytes", null,
                    false, false);
            this.request = request;
        }
    }

    private static final class LimitedRequest extends HttpServletRequestWrapper {
        private final State state;
        private ServletInputStream stream;

        LimitedRequest(HttpServletRequest request, State state) {
            super(request);
            this.state = state;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) {
                ServletInputStream delegate = super.getInputStream();
                stream = new ServletInputStream() {
                    private long count;

                    private void counted(int read) {
                        if (state.request) {
                            if (count == 0 && getContentLengthLong() > state.max) {
                                throw new TooLarge(true, state.max);
                            }
                            count += Math.max(read, 0);
                            if (count > state.max) {
                                throw new TooLarge(true, state.max);
                            }
                        }
                    }

                    @Override
                    public int read() throws IOException {
                        int read = delegate.read();
                        counted(read < 0 ? 0 : 1);
                        return read;
                    }

                    @Override
                    public int read(byte[] bytes, int offset, int length) throws IOException {
                        int read = delegate.read(bytes, offset, length);
                        counted(read);
                        return read;
                    }

                    @Override
                    public boolean isFinished() {
                        return delegate.isFinished();
                    }

                    @Override
                    public boolean isReady() {
                        return delegate.isReady();
                    }

                    @Override
                    public void setReadListener(ReadListener listener) {
                        delegate.setReadListener(listener);
                    }

                    @Override
                    public void close() throws IOException {
                        delegate.close();
                    }
                };
            }
            return stream;
        }

        @Override
        public String getParameter(String name) {
            formWithinLimit();
            return super.getParameter(name);
        }

        @Override
        public String[] getParameterValues(String name) {
            formWithinLimit();
            return super.getParameterValues(name);
        }

        @Override
        public Enumeration<String> getParameterNames() {
            formWithinLimit();
            return super.getParameterNames();
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            formWithinLimit();
            return super.getParameterMap();
        }

        /**
         * A urlencoded {@code POST} body the container parses into parameters bypasses the counted stream, and
         * Spring rebuilds a filter's body from those parameters; so while a filter reads, its declared length, or
         * without one its parsed fields' encoded size, counts against the limit.
         */
        private void formWithinLimit() {
            if (!state.request || !"POST".equalsIgnoreCase(getMethod()) || getContentType() == null
                    || !getContentType().toLowerCase(Locale.ROOT).contains("application/x-www-form-urlencoded")) {
                return;
            }
            long length = getContentLengthLong();
            if (length < 0) {
                String query = getQueryString();
                length = query == null ? 0 : -query.length() - 1;
                for (var entry : super.getParameterMap().entrySet()) {
                    for (String value : entry.getValue()) {
                        length += URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8).length() + 2
                                + (value == null ? 0 : URLEncoder.encode(value, StandardCharsets.UTF_8).length());
                    }
                }
            }
            if (length > state.max) {
                throw new TooLarge(true, state.max);
            }
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String name = getCharacterEncoding();
            Charset charset = name == null ? StandardCharsets.ISO_8859_1 : Charset.forName(name);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }

    private static final class LimitedResponse extends InputStream {
        private final InputStream delegate;
        private final State state;
        private long count;

        LimitedResponse(InputStream delegate, State state) {
            this.delegate = delegate;
            this.state = state;
        }

        private int counted(int read) {
            if (state.response && read > 0) {
                count += read;
                if (count > state.max) {
                    throw new TooLarge(false, state.max);
                }
            }
            return read;
        }

        @Override
        public int read() throws IOException {
            int read = delegate.read();
            counted(read < 0 ? 0 : 1);
            return read;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            return counted(delegate.read(bytes, offset, length));
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
