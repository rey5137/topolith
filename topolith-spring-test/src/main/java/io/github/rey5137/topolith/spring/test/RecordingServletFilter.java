package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.function.Predicate;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;

import io.micrometer.context.ContextSnapshot;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import io.github.rey5137.topolith.spring.boot.internal.TestRecordingHeader;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;

/** Restores only recorder ownership around each servlet dispatch. */
final class RecordingServletFilter implements Filter {
    static final String HEADER = TestRecordingHeader.NAME;
    static final String TOKEN = RecordingServletFilter.class.getName() + ".token";
    private final ModuleCallRecorder recorder;
    private final Predicate<String> loopback;

    RecordingServletFilter(ModuleCallRecorder recorder) { this(recorder, id -> false); }

    RecordingServletFilter(ModuleCallRecorder recorder, Predicate<String> loopback) {
        this.recorder = recorder;
        this.loopback = loopback;
    }

    static Predicate<String> loopback(ConfigurableListableBeanFactory beans) {
        return id -> {
            var topology = beans.getBeanProvider(Topology.class).getIfAvailable();
            return topology != null && topology.idsOf(Mode.LOOPBACK).contains(id);
        };
    }

    static void install(ConfigurableListableBeanFactory beans, ModuleCallRecorder recorder) {
        var registration = new FilterRegistrationBean<>(new RecordingServletFilter(recorder, loopback(beans)));
        registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR));
        registration.setAsyncSupported(true);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        beans.registerSingleton(RecordingServletFilter.class.getName(), registration);
        recorder.capability("http-servlet");
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var http = (HttpServletRequest) request;
        var snapshot = (ContextSnapshot) http.getAttribute(TOKEN + ".scope");
        List<String> tokens = Collections.list(http.getHeaders(HEADER));
        boolean local = tokens.isEmpty() && http.getAttribute(TOKEN) != null;
        if (local) { tokens = List.of((String) http.getAttribute(TOKEN)); }
        var wrapped = new HttpServletRequestWrapper(http) {
            @Override public String getHeader(String name) {
                return HEADER.equalsIgnoreCase(name) ? null : super.getHeader(name);
            }
            @Override public java.util.Enumeration<String> getHeaders(String name) {
                return HEADER.equalsIgnoreCase(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
            }
            @Override public java.util.Enumeration<String> getHeaderNames() {
                return Collections.enumeration(Collections.list(super.getHeaderNames()).stream()
                        .filter(name -> !HEADER.equalsIgnoreCase(name)).toList());
            }
        };
        String path = http.getRequestURI().substring(http.getContextPath().length());
        // The servlet mapping may prefix module routes (for example /api/ledger/**).
        String servlet = http.getServletPath();
        if (http.getPathInfo() != null && path.startsWith(servlet)) { path = path.substring(servlet.length()); }
        String id = path.startsWith("/") ? path.substring(1).split("/", 2)[0] : "";
        boolean excluded = loopback.test(id);
        try (var ignored = excluded ? recorder.identify(ModuleCallRecorder.Activity.LOOPBACK)
                : snapshot == null ? recorder.restoreHttpTokens(tokens) : snapshot.setThreadLocals()) {
            http.setAttribute(TOKEN + ".scope", recorder.capture());
            chain.doFilter(wrapped, response);
        } finally {
            if (local) { tokens.forEach(recorder::releaseHttpToken); }
        }
    }
}
