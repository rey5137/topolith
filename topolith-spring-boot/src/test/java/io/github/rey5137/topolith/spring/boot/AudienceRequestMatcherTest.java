package io.github.rey5137.topolith.spring.boot;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.MappingMatch;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.mock.web.MockHttpServletMapping;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.GenericWebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The servlet a request maps to decides whether an audience prefix applies (D-165, AC-AUD-30). */
class AudienceRequestMatcherTest {
    private final AudienceRequestMatcher matcher = new AudienceRequestMatcher("mobile", "/mobile");

    @Test
    void ac_aud_30_a_dispatcher_at_the_root_or_under_a_servlet_path_matches_its_prefix() {
        assertTrue(matcher.matches(request("", "/mobile/x", "dispatcherServlet", MappingMatch.DEFAULT)));
        assertTrue(matcher.matches(request("/api", "/api/mobile/x", "dispatcherServlet", MappingMatch.PATH)));
        assertFalse(matcher.matches(request("/api", "/api/other/x", "dispatcherServlet", MappingMatch.PATH)));
    }

    @Test
    void ac_aud_30_another_path_mapped_servlet_never_matches() {
        assertFalse(matcher.matches(request("/legacy", "/legacy/mobile/x", "legacyServlet", MappingMatch.PATH)));
        assertFalse(matcher.matches(request("", "/mobile/x", "legacyServlet", MappingMatch.EXACT)));
    }

    @Test
    void ac_aud_30_a_request_without_a_mapping_matches_nothing() {
        HttpServletRequest bare = new MockHttpServletRequest("GET", "/mobile/x") {
            @Override
            public jakarta.servlet.http.HttpServletMapping getHttpServletMapping() {
                return null;
            }
        };
        assertFalse(matcher.matches(bare));
        assertTrue(matcher.matches(new MockHttpServletRequest("GET", "/mobile/x")));
    }

    @Test
    void ac_aud_30_a_renamed_dispatcher_servlet_is_known_by_its_configured_path() {
        for (String path : List.of("", "/api")) {
            var matcher = new AudienceRequestMatcher("mobile", "/mobile");
            var context = new GenericWebApplicationContext(new MockServletContext());
            context.registerBean("path", DispatcherServletPath.class, () -> () -> path);
            context.refresh();
            ((MockServletContext) context.getServletContext()).setAttribute(
                    WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context);
            var servlet = context.getServletContext();
            var dispatcher = path.isEmpty() ? request(servlet, "", "/mobile/x", "renamed", MappingMatch.DEFAULT)
                    : request(servlet, path, path + "/mobile/x", "renamed", MappingMatch.PATH);
            assertTrue(matcher.matches(dispatcher), path);
            var legacy = request(servlet, "/legacy", "/legacy/mobile/x", "dispatcherServlet", MappingMatch.PATH);
            assertFalse(matcher.matches(legacy), "the name no longer decides: " + path);
        }
    }

    @Test
    void ac_aud_30_a_matcher_needs_at_least_one_path() {
        assertThrows(IllegalArgumentException.class, () -> new AudienceRequestMatcher("mobile", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AudienceRequestMatcher("mobile", (List<String>) null));
    }

    private static MockHttpServletRequest request(String servletPath, String uri, String servlet, MappingMatch match) {
        return request(new MockServletContext(), servletPath, uri, servlet, match);
    }

    private static MockHttpServletRequest request(jakarta.servlet.ServletContext context, String servletPath,
            String uri, String servlet, MappingMatch match) {
        var request = new MockHttpServletRequest(context, "GET", uri);
        request.setServletPath(servletPath);
        request.setHttpServletMapping(new MockHttpServletMapping(uri.substring(servletPath.length()),
                servletPath + "/*", servlet, match));
        return request;
    }
}
