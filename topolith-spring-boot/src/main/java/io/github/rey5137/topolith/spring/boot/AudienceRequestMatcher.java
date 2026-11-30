package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.internal.DispatcherServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Matches one listed audience's source prefix, or all of its served gateway client prefixes, for the host's security
 * chain. Prefixes lie within the dispatcher servlet path ({@code spring.mvc.servlet.path}, D-165), so the dispatcher
 * servlet's path is the matcher's base path and a request another servlet serves never matches.
 */
@Incubating
public final class AudienceRequestMatcher implements RequestMatcher {
    private final String audience;
    private final List<String> paths;
    private final DispatcherServletMapping.Resolver dispatcher = new DispatcherServletMapping.Resolver();
    /** One delegate per servlet path seen, normally one. */
    private final Map<String, RequestMatcher> delegates = new ConcurrentHashMap<>();

    public AudienceRequestMatcher(String audience, String path) {
        this(audience, List.of(path));
    }

    /** Matches every one of {@code paths}, such as the client prefixes of an audience's gateway (D-169). */
    public AudienceRequestMatcher(String audience, List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            throw new IllegalArgumentException("Audience '" + audience + "' matcher needs at least one path.");
        }
        this.audience = audience;
        this.paths = List.copyOf(paths);
    }

    /** The audience this matcher protects. */
    public String audience() {
        return audience;
    }

    @Override
    public boolean matches(HttpServletRequest request) {
        String servletPath = dispatcher.prefix(request);
        if (servletPath == null) {
            return false; // another servlet's request lies outside every audience prefix (D-165)
        }
        return delegates.computeIfAbsent(AudienceSettings.stripSlash(servletPath), base -> {
            PathPatternRequestMatcher.Builder builder = base.isEmpty() ? PathPatternRequestMatcher.withDefaults()
                    : PathPatternRequestMatcher.withDefaults().basePath(base);
            return new OrRequestMatcher(paths.stream().<RequestMatcher>map(path -> builder
                    .matcher(AudienceSettings.stripSlash(path) + "/**")).toList());
        }).matches(request);
    }
}
