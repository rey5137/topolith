package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;

/**
 * The response an internal target forwards into (R-AUD-05, D-156): it holds the target's status, headers and whole
 * body in segmented buffers and never reaches the real response, which Tomcat would commit at the end of a forward,
 * so the response-side filters still see and change it. It commits as Tomcat's response does, on a flush or when
 * the body outgrows the buffer size, after which a reset fails, and after an error or a redirect it drops the body.
 */
final class CapturedResponse extends HttpServletResponseWrapper {
    /** The innermost response of the forward: Tomcat unwraps to it and finishes it, so it is not the real one. */
    private static final HttpServletResponse STUB = (HttpServletResponse) Proxy.newProxyInstance(
            CapturedResponse.class.getClassLoader(), new Class<?>[] {HttpServletResponse.class},
            (proxy, method, args) -> {
                Class<?> type = method.getReturnType();
                return type == boolean.class ? Boolean.FALSE : type == int.class ? 0 : type == long.class ? 0L : null;
            });
    private static final int BUFFER_SIZE = 8192;

    private final HttpHeaders headers = new HttpHeaders();
    private final Body body = new Body();
    private final String defaultCharset;
    private int status = HttpServletResponse.SC_OK;
    private String contentType;
    private String charset;
    private Locale locale = Locale.getDefault();
    private int bufferSize = BUFFER_SIZE;
    private boolean committed;
    private boolean suspended;
    private boolean error;
    private String errorMessage;
    private ServletOutputStream stream;
    private Writer writer;

    /** @param defaultCharset the context's response encoding, or {@code null} for the servlet default */
    CapturedResponse(String defaultCharset) {
        super(STUB);
        this.defaultCharset = defaultCharset == null ? StandardCharsets.ISO_8859_1.name() : defaultCharset;
    }

    int status() {
        return status;
    }

    /** The captured headers, Content-Type with the charset the target set. */
    HttpHeaders headers() {
        HttpHeaders all = new HttpHeaders();
        all.putAll(headers);
        String type = getContentType();
        if (type != null) {
            all.set(HttpHeaders.CONTENT_TYPE, type);
        }
        return all;
    }

    /** The whole captured body, read from its segments. */
    InputStream body() {
        if (writer != null) {
            writer.drain();
        }
        return body.reader();
    }

    long size() {
        return body.size;
    }

    @Override
    public boolean isCommitted() {
        return committed;
    }

    @Override
    public void setStatus(int sc) {
        if (!committed) {
            status = sc;
        }
    }

    @Override
    public int getStatus() {
        return status;
    }

    @Override
    public void sendError(int sc) throws IOException {
        sendError(sc, null);
    }

    @Override
    public void sendError(int sc, String msg) {
        checkNotCommitted();
        status = sc;
        resetBuffer();
        suspended = true;
        error = true;
        errorMessage = msg;
    }

    /** Whether the target sent an error, which the host's error page answers. */
    boolean errorSent() {
        return error;
    }

    void restoreErrorStatus(int original, HttpHeaders targetHeaders) {
        if (committed) {
            return;
        }
        reset();
        headers.putAll(targetHeaders);
        charset = null;
        status = original;
    }

    String errorMessage() {
        return errorMessage;
    }

    /**
     * Ready for the error page, as Tomcat readies its response: status and headers kept, the body, the writer or
     * stream dropped. Tomcat keeps the encoding of a writer flushed after sendError.
     * Save a copy of the target headers in case the page fails.
     */
    HttpHeaders prepareErrorPage() {
        body.clear();
        suspended = false;
        error = false;
        stream = null;
        charset = writer == null ? null : writer.errorEncoding;
        writer = null;
        headers.remove(HttpHeaders.CONTENT_LENGTH);
        return HttpHeaders.copyOf(headers);
    }

    @Override
    public void sendRedirect(String location) {
        sendRedirect(location, SC_FOUND, true);
    }

    @Override
    public void sendRedirect(String location, int sc) {
        sendRedirect(location, sc, true);
    }

    @Override
    public void sendRedirect(String location, boolean clearBuffer) {
        sendRedirect(location, SC_FOUND, clearBuffer);
    }

    @Override
    public void sendRedirect(String location, int sc, boolean clearBuffer) {
        checkNotCommitted();
        if (clearBuffer) {
            resetBuffer();
        }
        status = sc;
        headers.set(HttpHeaders.LOCATION, location);
        suspended = true;
    }

    @Override
    public void setHeader(String name, String value) {
        if (committed || name == null) {
            return;
        }
        if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)) {
            setContentType(value);
        } else if (value == null) {
            headers.remove(name);
        } else {
            headers.set(name, value);
        }
    }

    @Override
    public void addHeader(String name, String value) {
        if (committed || name == null || value == null) {
            return;
        }
        if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)) {
            setContentType(value);
        } else {
            headers.add(name, value);
        }
    }

    @Override
    public void setIntHeader(String name, int value) {
        setHeader(name, Integer.toString(value));
    }

    @Override
    public void addIntHeader(String name, int value) {
        addHeader(name, Integer.toString(value));
    }

    @Override
    public void setDateHeader(String name, long date) {
        setHeader(name, date(date));
    }

    @Override
    public void addDateHeader(String name, long date) {
        addHeader(name, date(date));
    }

    private static String date(long date) {
        HttpHeaders formatted = new HttpHeaders();
        formatted.setDate(HttpHeaders.DATE, date);
        return formatted.getFirst(HttpHeaders.DATE);
    }

    @Override
    public boolean containsHeader(String name) {
        return HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name) ? contentType != null : headers.containsHeader(name);
    }

    @Override
    public String getHeader(String name) {
        return HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name) ? getContentType() : headers.getFirst(name);
    }

    @Override
    public Collection<String> getHeaders(String name) {
        if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)) {
            return contentType == null ? List.of() : List.of(getContentType());
        }
        List<String> values = headers.get(name);
        return values == null ? List.of() : List.copyOf(values);
    }

    @Override
    public Collection<String> getHeaderNames() {
        List<String> names = new ArrayList<>(headers.headerNames());
        if (contentType != null) {
            names.add(HttpHeaders.CONTENT_TYPE);
        }
        return names;
    }

    @Override
    public void addCookie(Cookie cookie) {
        ResponseCookie.ResponseCookieBuilder built = ResponseCookie.from(cookie.getName(), cookie.getValue())
                .path(cookie.getPath()).domain(cookie.getDomain()).secure(cookie.getSecure())
                .httpOnly(cookie.isHttpOnly()).sameSite(cookie.getAttribute("SameSite"));
        if (cookie.getMaxAge() >= 0) {
            built.maxAge(cookie.getMaxAge());
        }
        addHeader(HttpHeaders.SET_COOKIE, built.build().toString());
    }

    @Override
    public void setContentType(String type) {
        if (committed) {
            return;
        }
        if (type == null) {
            contentType = null;
            return;
        }
        try {
            MediaType media = MediaType.parseMediaType(type);
            String named = media.getParameter("charset");
            Map<String, String> parameters = new LinkedHashMap<>();
            media.getParameters().forEach((key, value) -> {
                if (!key.equalsIgnoreCase("charset")) {
                    parameters.put(key, value);
                }
            });
            if (named != null && writer == null) {
                charset = named;
            }
            contentType = new MediaType(media.getType(), media.getSubtype(), parameters).toString();
        } catch (IllegalArgumentException e) {
            contentType = type;
        }
    }

    /** As Tomcat's: the type with the charset once one was set, by the type, the encoding or the writer. */
    @Override
    public String getContentType() {
        if (contentType == null) {
            return null;
        }
        return charset == null ? contentType : contentType + ";charset=" + charset;
    }

    @Override
    public void setCharacterEncoding(String encoding) {
        if (!committed && writer == null) {
            charset = encoding;
        }
    }

    @Override
    public void setCharacterEncoding(Charset encoding) {
        setCharacterEncoding(encoding == null ? null : encoding.name());
    }

    @Override
    public String getCharacterEncoding() {
        return charset == null ? defaultCharset : charset;
    }

    @Override
    public void setLocale(Locale loc) {
        if (!committed && loc != null) {
            locale = loc;
            headers.set(HttpHeaders.CONTENT_LANGUAGE, loc.toLanguageTag());
        }
    }

    @Override
    public Locale getLocale() {
        return locale;
    }

    @Override
    public void setContentLength(int len) {
        setContentLengthLong(len);
    }

    @Override
    public void setContentLengthLong(long len) {
        if (!committed) {
            if (len < 0) {
                headers.remove(HttpHeaders.CONTENT_LENGTH);
            } else {
                headers.setContentLength(len);
            }
        }
    }

    @Override
    public void setBufferSize(int size) {
        if (committed || body.size > 0) {
            throw new IllegalStateException("the response has content");
        }
        bufferSize = size;
    }

    @Override
    public int getBufferSize() {
        return bufferSize;
    }

    @Override
    public void flushBuffer() {
        if (writer != null) {
            writer.flush();
        } else if (!error) {
            committed = true;
        }
    }

    @Override
    public void resetBuffer() {
        checkNotCommitted();
        body.clear();
    }

    @Override
    public void reset() {
        resetBuffer();
        headers.clear();
        status = SC_OK;
        contentType = null;
        if (writer == null) {
            charset = null;
        }
        stream = null;
        writer = null;
    }

    private void checkNotCommitted() {
        if (committed) {
            throw new IllegalStateException("the response is committed");
        }
    }

    @Override
    public String encodeURL(String url) {
        return url;
    }

    @Override
    public String encodeRedirectURL(String url) {
        return url;
    }

    @Override
    public ServletOutputStream getOutputStream() {
        if (writer != null) {
            throw new IllegalStateException("getWriter() has already been called");
        }
        if (stream == null) {
            stream = new ServletOutputStream() {
                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener listener) {
                    throw new IllegalStateException("not an asynchronous response");
                }

                @Override
                public void write(int b) {
                    write(new byte[] {(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] bytes, int offset, int length) {
                    CapturedResponse.this.write(bytes, offset, length);
                }

                @Override
                public void flush() {
                    if (!error) {
                        committed = true;
                    }
                }
            };
        }
        return stream;
    }

    @Override
    public PrintWriter getWriter() {
        if (stream != null) {
            throw new IllegalStateException("getOutputStream() has already been called");
        }
        if (writer == null) {
            String encoding = getCharacterEncoding();
            OutputStream out = new OutputStream() {
                @Override
                public void write(int b) {
                    write(new byte[] {(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] bytes, int offset, int length) {
                    writerCharset(encoding);
                    CapturedResponse.this.write(bytes, offset, length);
                }
            };
            writer = new Writer(new OutputStreamWriter(out, Charset.forName(encoding)), encoding);
        }
        return writer;
    }

    /** The writer; an explicit flush commits unless an error page is pending. */
    private final class Writer extends PrintWriter {
        private final String encoding;
        private String errorEncoding;

        Writer(OutputStreamWriter out, String encoding) {
            super(out);
            this.encoding = encoding;
        }

        @Override
        public void flush() {
            if (error) {
                errorEncoding = encoding;
                drain();
                return;
            }
            writerCharset(encoding);
            super.flush();
            committed = true;
        }

        /** The characters still buffered, written without a flush's commit. */
        void drain() {
            super.flush();
        }
    }

    /**
     * The writer's charset becomes the Content-Type's once the writer is used before the response commits. Not on
     * {@code getWriter()} itself: Tomcat calls it to close the response after every forward, which over HTTP adds
     * nothing to a response that wrote no body.
     */
    private void writerCharset(String encoding) {
        if (charset == null && !committed) {
            charset = encoding;
        }
    }

    private void write(byte[] bytes, int offset, int length) {
        if (suspended) {
            return;
        }
        body.write(bytes, offset, length);
        if (body.size > bufferSize) {
            committed = true;
        }
    }

    /** Bytes in segments that double up to 64 KiB, so a large body is never copied into a growing array. */
    static final class Body {
        private static final int FIRST = 4096;
        private static final int LARGEST = 65536;
        private final List<byte[]> segments = new ArrayList<>();
        private int used;
        private long size;

        void write(byte[] bytes, int offset, int length) {
            while (length > 0) {
                byte[] last = segments.isEmpty() ? null : segments.getLast();
                if (last == null || used == last.length) {
                    last = new byte[last == null ? FIRST : Math.min(LARGEST, last.length * 2)];
                    segments.add(last);
                    used = 0;
                }
                int count = Math.min(length, last.length - used);
                System.arraycopy(bytes, offset, last, used, count);
                used += count;
                offset += count;
                length -= count;
                size += count;
            }
        }

        void clear() {
            segments.clear();
            used = 0;
            size = 0;
        }

        long size() {
            return size;
        }

        InputStream reader() {
            List<byte[]> all = List.copyOf(segments);
            int lastUsed = used;
            return new InputStream() {
                private int segment;
                private int position;

                private int limit() {
                    return segment == all.size() - 1 ? lastUsed : all.get(segment).length;
                }

                @Override
                public int read() {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                }

                @Override
                public int read(byte[] target, int offset, int length) {
                    if (length == 0) {
                        return 0;
                    }
                    while (segment < all.size() && position == limit()) {
                        segment++;
                        position = 0;
                    }
                    if (segment == all.size()) {
                        return -1;
                    }
                    int count = Math.min(length, limit() - position);
                    System.arraycopy(all.get(segment), position, target, offset, count);
                    position += count;
                    return count;
                }
            };
        }
    }
}
