package io.github.rey5137.topolith.spring.boot;

import io.github.rey5137.topolith.core.Incubating;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/** Matches one listed audience's source prefix for the host's security chain. */
@Incubating
public final class AudienceRequestMatcher implements RequestMatcher {
    private final String audience;
    private final RequestMatcher delegate;

    public AudienceRequestMatcher(String audience, String path) {
        this.audience = audience;
        String base = AudienceSettings.stripSlash(path);
        this.delegate = PathPatternRequestMatcher.withDefaults().matcher(base + "/**");
    }

    /** The audience this matcher protects. */
    public String audience() {
        return audience;
    }

    @Override
    public boolean matches(HttpServletRequest request) {
        return delegate.matches(request);
    }
}
