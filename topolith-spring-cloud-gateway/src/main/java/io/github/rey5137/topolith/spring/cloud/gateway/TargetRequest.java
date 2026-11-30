package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The servlet request an internal target forwards (R-AUD-05, D-156, D-158): the final {@link ServerRequest}'s method,
 * query, headers and body, so every filter rewrite holds in-process as over HTTP. The body is the final servlet
 * request's stream, read only by the target. Parameters are the final query parameters and, for a urlencoded
 * {@code POST} in a host without SCG's form filter, the fields of the final body up to Tomcat's form size, as the
 * HTTP target hop's container parses them. Attributes the target hop sets or removes are
 * put back after the forward, as the HTTP target hop's attributes never reach the gateway hop.
 */
final class TargetRequest extends HttpServletRequestWrapper {
    private final ServerRequest request;
    private final HttpHeaders headers;
    private final String query;
    private final long maxFormSize;
    private final Map<String, Optional<Object>> touched = new HashMap<>();
    private Map<String, List<String>> parameters;
    private String encoding;

    /**
     * @param headers the final request's headers as the target receives them
     * @param maxFormSize the largest urlencoded body parsed into parameters, negative for no limit, or {@code 0} to
     *     parse none, as on the HTTP target hop of a host whose SCG form filter keeps form bodies as bodies
     */
    TargetRequest(ServerRequest request, HttpHeaders headers, long maxFormSize) {
        super(request.servletRequest());
        this.request = request;
        this.headers = headers;
        this.maxFormSize = maxFormSize;
        MultiValueMap<String, String> encoded = MvcUtils.encodeQueryParams(request.params());
        String built = UriComponentsBuilder.newInstance().replaceQueryParams(encoded).build(true).getQuery();
        this.query = built == null || built.isEmpty() ? null : built;
    }

    /** The final request's query, as the HTTP target sends it. */
    @Override
    public String getQueryString() {
        return query;
    }

    @Override
    public String getMethod() {
        return request.method().name();
    }

    @Override
    public String getHeader(String name) {
        return headers.getFirst(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        List<String> values = headers.get(name);
        return Collections.enumeration(values == null ? List.of() : values);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
        return Collections.enumeration(headers.headerNames());
    }

    @Override
    public int getIntHeader(String name) {
        String value = getHeader(name);
        return value == null ? -1 : Integer.parseInt(value);
    }

    @Override
    public long getDateHeader(String name) {
        return headers.getFirstDate(name);
    }

    @Override
    public String getContentType() {
        return getHeader(HttpHeaders.CONTENT_TYPE);
    }

    @Override
    public int getContentLength() {
        long length = getContentLengthLong();
        return length > Integer.MAX_VALUE ? -1 : (int) length;
    }

    @Override
    public long getContentLengthLong() {
        return headers.getContentLength();
    }

    /** The encoding set on this request, else the final Content-Type's charset, else the original request's. */
    @Override
    public String getCharacterEncoding() {
        if (encoding != null) {
            return encoding;
        }
        try {
            MediaType type = headers.getContentType();
            if (type != null && type.getCharset() != null) {
                return type.getCharset().name();
            }
        } catch (IllegalArgumentException e) {
            // an unreadable Content-Type falls back to the original encoding, as Tomcat ignores it
        }
        return super.getCharacterEncoding();
    }

    @Override
    public void setCharacterEncoding(String env) throws UnsupportedEncodingException {
        try {
            encoding = Charset.forName(env).name();
        } catch (IllegalArgumentException e) {
            throw new UnsupportedEncodingException(env);
        }
    }

    @Override
    public void setCharacterEncoding(Charset env) {
        encoding = env.name();
    }

    @Override
    public BufferedReader getReader() throws IOException {
        String name = getCharacterEncoding();
        Charset charset = name == null ? StandardCharsets.ISO_8859_1 : Charset.forName(name);
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    /** The final Cookie header's cookies: the original request's while a filter left that header alone. */
    @Override
    public Cookie[] getCookies() {
        List<String> values = headers.get(HttpHeaders.COOKIE);
        HttpServletRequest original = (HttpServletRequest) getRequest();
        if (values != null && values.equals(Collections.list(original.getHeaders(HttpHeaders.COOKIE)))) {
            return original.getCookies();
        }
        if (values == null) {
            return null;
        }
        List<Cookie> cookies = new ArrayList<>();
        for (String value : values) {
            for (String pair : value.split(";")) {
                int equals = pair.indexOf('=');
                String name = (equals < 0 ? pair : pair.substring(0, equals)).trim();
                if (!name.isEmpty() && !name.startsWith("$")) {
                    String content = equals < 0 ? "" : pair.substring(equals + 1).trim();
                    if (content.length() > 1 && content.startsWith("\"") && content.endsWith("\"")) {
                        content = content.substring(1, content.length() - 1);
                    }
                    cookies.add(new Cookie(name, content));
                }
            }
        }
        return cookies.isEmpty() ? null : cookies.toArray(Cookie[]::new);
    }

    @Override
    public String getParameter(String name) {
        List<String> values = parameters().get(name);
        return values == null ? null : values.getFirst();
    }

    @Override
    public String[] getParameterValues(String name) {
        List<String> values = parameters().get(name);
        return values == null ? null : values.toArray(String[]::new);
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return Collections.enumeration(parameters().keySet());
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        Map<String, String[]> map = new LinkedHashMap<>();
        parameters().forEach((name, values) -> map.put(name, values.toArray(String[]::new)));
        return Collections.unmodifiableMap(map);
    }

    private Map<String, List<String>> parameters() {
        if (parameters == null) {
            parameters = new LinkedHashMap<>();
            request.params().forEach((name, values) -> parameters.put(name, new ArrayList<>(values)));
            if (maxFormSize != 0 && form()) {
                readForm();
            }
        }
        return parameters;
    }

    private boolean form() {
        if (!HttpMethod.POST.equals(request.method())) {
            return false;
        }
        try {
            MediaType type = headers.getContentType();
            return type != null && MediaType.APPLICATION_FORM_URLENCODED.equalsTypeAndSubtype(type);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The form fields of the final body, after the query parameters; a body over the limit answers 413. */
    private void readForm() {
        String name = getCharacterEncoding();
        Charset charset = name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try {
            ServletInputStream in = getInputStream();
            byte[] chunk = new byte[8192];
            for (int read = in.read(chunk); read >= 0; read = in.read(chunk)) {
                body.write(chunk, 0, read);
                if (maxFormSize >= 0 && body.size() > maxFormSize) {
                    throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE); // as Tomcat answers
                }
            }
        } catch (IOException e) {
            return;
        }
        for (String pair : body.toString(charset).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int equals = pair.indexOf('=');
            String key = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), charset);
            String value = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), charset);
            parameters.computeIfAbsent(key, ignored -> new ArrayList<>()).add(value);
        }
    }

    @Override
    public void setAttribute(String name, Object o) {
        touch(name);
        super.setAttribute(name, o);
    }

    @Override
    public void removeAttribute(String name) {
        touch(name);
        super.removeAttribute(name);
    }

    private void touch(String name) {
        touched.computeIfAbsent(name, key -> Optional.ofNullable(getRequest().getAttribute(key)));
    }

    /** A fresh target hop runs once-per-request filters even while the gateway's filters are still active. */
    void resetFilterMarkers() {
        for (String name : Collections.list(getAttributeNames())) {
            if (name.endsWith(OncePerRequestFilter.ALREADY_FILTERED_SUFFIX)) {
                removeAttribute(name);
            }
        }
    }

    /** Puts back every attribute the target hop set or removed. */
    void restoreAttributes() {
        touched.forEach((name, value) -> {
            if (value.isPresent()) {
                getRequest().setAttribute(name, value.get());
            } else {
                getRequest().removeAttribute(name);
            }
        });
        touched.clear();
    }
}
