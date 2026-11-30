package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.MappingMatch;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.context.ApplicationContext;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.support.WebApplicationContextUtils;

/**
 * The dispatcher servlet's path prefix ({@code spring.mvc.servlet.path}) of a request, the base of every audience
 * prefix (D-165). A request that another servlet serves (a path-mapped {@code /legacy/*}) has none. The dispatcher is
 * known by its configured path (Boot's {@code DispatcherServletPath}), not by its servlet name, so a host that renames
 * the servlet keeps its audience rules and gate.
 */
@Incubating
public final class DispatcherServletMapping {
    private static final String DISPATCHER_SERVLET_PATH =
            "org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath";
    /** Boot's name for the dispatcher servlet, used only when its path is unknown. */
    private static final String DISPATCHER_SERVLET_NAME = "dispatcherServlet";

    private DispatcherServletMapping() {
    }

    /**
     * The dispatcher servlet's configured path prefix in {@code context}, {@code ""} when it serves the root, or
     * {@code null} when Boot's Spring MVC path is unavailable.
     */
    public static String dispatcherPath(ApplicationContext context) {
        return ClassUtils.isPresent(DISPATCHER_SERVLET_PATH, DispatcherServletMapping.class.getClassLoader())
                ? Mvc.prefix(context) : null;
    }

    /**
     * The path prefix of {@code request} when the dispatcher servlet serves it, {@code ""} for the root, or
     * {@code null} when another servlet serves it or it has no mapping. With a {@code dispatcherPath} the dispatcher is
     * the servlet at that path; without one (null) it is the servlet named {@code dispatcherServlet}, and a request
     * without a servlet name (a mock) is taken as its own.
     */
    public static String prefix(HttpServletRequest request, String dispatcherPath) {
        HttpServletMapping mapping = request.getHttpServletMapping();
        if (mapping == null) {
            return null; // Spring cannot parse the path of a request without a mapping either
        }
        MappingMatch match = mapping.getMappingMatch();
        if (dispatcherPath != null) {
            if (dispatcherPath.isEmpty()) {
                return match == MappingMatch.DEFAULT || match == MappingMatch.CONTEXT_ROOT ? "" : null;
            }
            return match == MappingMatch.PATH && dispatcherPath.equals(request.getServletPath())
                    ? dispatcherPath : null;
        }
        String name = mapping.getServletName();
        if (name != null && !name.isEmpty() && !name.equals(DISPATCHER_SERVLET_NAME)) {
            return null;
        }
        // a servlet mapped at "/" reports the whole path as its servlet path: only a path mapping is a prefix
        return match == MappingMatch.PATH ? request.getServletPath() : "";
    }

    /**
     * The path prefix of a request the dispatcher servlet is already handling (the gateway's router runs only there):
     * the servlet path of a path mapping, else {@code ""}.
     */
    public static String servletPath(HttpServletRequest request) {
        HttpServletMapping mapping = request.getHttpServletMapping();
        return mapping != null && mapping.getMappingMatch() == MappingMatch.PATH ? request.getServletPath() : "";
    }

    /** Finds the dispatcher path on the first request and keeps it: the context is known only from a request. */
    public static final class Resolver {
        private volatile String path;
        private volatile boolean known;

        /** As {@link #prefix(HttpServletRequest, String)}, with the dispatcher path of the request's context. */
        public String prefix(HttpServletRequest request) {
            if (!known) {
                ServletContext servletContext = request.getServletContext();
                ApplicationContext context = servletContext == null ? null
                        : WebApplicationContextUtils.getWebApplicationContext(servletContext);
                if (context != null) {
                    path = dispatcherPath(context);
                    known = true;
                }
            }
            return DispatcherServletMapping.prefix(request, path);
        }

        /** Whether the dispatcher path is not known, so the check falls back to the servlet's name. */
        public boolean fallback() {
            return path == null;
        }
    }

    /** Boot's Spring MVC types, loaded only once {@link #DISPATCHER_SERVLET_PATH} is known to be present. */
    private static final class Mvc {
        static String prefix(ApplicationContext context) {
            DispatcherServletPath path = context.getBeanProvider(DispatcherServletPath.class).getIfAvailable();
            return path == null ? null : path.getPrefix();
        }
    }
}
