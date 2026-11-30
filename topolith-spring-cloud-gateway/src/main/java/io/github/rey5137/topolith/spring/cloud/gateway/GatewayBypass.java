package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.internal.GatewayRoute;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.RequestPath;
import org.springframework.web.filter.GenericFilterBean;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** The source-path gate and private loopback credential (R-AUD-06, D-160). */
final class GatewayBypass extends GenericFilterBean {
    static final String HEADER = "X-Topolith-Loopback-Key";

    private final byte[] key;
    private final List<PathPattern> sources;

    GatewayBypass(List<GatewayRoute> routes) {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        key = Base64.getUrlEncoder().withoutPadding().encode(bytes);
        sources = routes.stream().filter(route -> route.mode() == Mode.INTERNAL || route.mode() == Mode.LOOPBACK)
                .map(route -> PathPatternParser.defaultInstance.parse(route.sourcePrefix() + "/**")).toList();
    }

    void authorize(HttpHeaders headers) {
        headers.set(HEADER, new String(key, StandardCharsets.US_ASCII));
    }

    static final class Registration extends FilterRegistrationBean<GatewayBypass> {
        Registration(List<GatewayRoute> routes) {
            if (routes.stream().anyMatch(GatewayRoute::served)) {
                setFilter(new GatewayBypass(routes));
            } else {
                setEnabled(false);
            }
            setName("topolithGatewayBypass");
            setOrder(Ordered.HIGHEST_PRECEDENCE);
            setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR, DispatcherType.ASYNC);
        }

        GatewayBypass filter() {
            return isEnabled() ? getFilter() : null;
        }

        @Override
        protected String getDescription() {
            // Boot requests this before checking enabled, even when there is no filter (INV-2).
            return "filter " + getFilterName();
        }
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest http = (HttpServletRequest) request;
        if (http.getDispatcherType() == DispatcherType.REQUEST) {
            var path = RequestPath.parse(http.getRequestURI(), http.getContextPath()).pathWithinApplication();
            String header = http.getHeader(HEADER);
            if (sources.stream().anyMatch(source -> source.matches(path))
                    && !MessageDigest.isEqual(key,
                            header == null ? new byte[0] : header.getBytes(StandardCharsets.US_ASCII))) {
                ((HttpServletResponse) response).sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
        }
        chain.doFilter(new HttpServletRequestWrapper(http) {
            @Override
            public String getHeader(String name) {
                return HEADER.equalsIgnoreCase(name) ? null : super.getHeader(name);
            }

            @Override
            public Enumeration<String> getHeaders(String name) {
                return HEADER.equalsIgnoreCase(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
            }

            @Override
            public Enumeration<String> getHeaderNames() {
                return Collections.enumeration(Collections.list(super.getHeaderNames()).stream()
                        .filter(name -> !HEADER.equalsIgnoreCase(name)).toList());
            }

            @Override
            public int getIntHeader(String name) {
                return HEADER.equalsIgnoreCase(name) ? -1 : super.getIntHeader(name);
            }

            @Override
            public long getDateHeader(String name) {
                return HEADER.equalsIgnoreCase(name) ? -1 : super.getDateHeader(name);
            }
        }, response);
    }
}
