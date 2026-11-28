package io.github.rey5137.topolith.spring.cloud.gateway;

import java.io.IOException;
import java.util.Random;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M9.7: the response an internal target forwards into (R-AUD-05, D-156). */
class CapturedResponseTest {
    @Test
    void ac_aud_17_a_large_body_reads_back_whole_from_its_segments() throws IOException {
        byte[] bytes = new byte[1024 * 1024 + 17];
        new Random(7).nextBytes(bytes);
        CapturedResponse response = new CapturedResponse(null);
        var out = response.getOutputStream();
        for (int offset = 0; offset < bytes.length; offset += 1000) {
            out.write(bytes, offset, Math.min(1000, bytes.length - offset));
        }
        assertEquals(bytes.length, response.size());
        assertArrayEquals(bytes, response.body().readAllBytes());
        assertArrayEquals(bytes, response.body().readAllBytes());
    }

    @Test
    void ac_aud_17_status_headers_cookies_and_the_writer_charset_are_captured() throws IOException {
        CapturedResponse response = new CapturedResponse(null);
        response.setStatus(201);
        response.setContentType("text/plain");
        response.addHeader("X-Many", "a");
        response.addHeader("X-Many", "b");
        response.setIntHeader("X-Count", 3);
        response.setContentLength(4);
        Cookie cookie = new Cookie("id", "1");
        cookie.setPath("/");
        cookie.setHttpOnly(true);
        response.addCookie(cookie);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("café");
        var headers = response.headers();
        assertEquals(201, response.status());
        assertEquals("text/plain;charset=UTF-8", headers.getFirst("Content-Type"));
        assertEquals(java.util.List.of("a", "b"), headers.get("X-Many"));
        assertEquals("3", headers.getFirst("X-Count"));
        assertEquals("4", headers.getFirst("Content-Length"));
        assertEquals("id=1; Path=/; HttpOnly", headers.getFirst("Set-Cookie"));
        assertEquals("café", new String(response.body().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void ac_aud_17_it_commits_on_a_flush_or_past_the_buffer_and_then_refuses_a_reset() throws IOException {
        CapturedResponse response = new CapturedResponse(null);
        response.getOutputStream().write(new byte[100]);
        assertFalse(response.isCommitted());
        response.reset();
        response.getOutputStream().write(new byte[response.getBufferSize() + 1]);
        assertTrue(response.isCommitted());
        assertThrows(IllegalStateException.class, response::reset);
        CapturedResponse flushed = new CapturedResponse(null);
        flushed.getOutputStream().flush();
        assertTrue(flushed.isCommitted());
    }

    /** Review round 1, finding 3: Tomcat's {@code getWriter().close()} after a forward adds no charset. */
    @Test
    void ac_aud_17_the_writer_sets_the_charset_only_once_used_before_the_commit() throws IOException {
        CapturedResponse committed = new CapturedResponse(null);
        committed.setContentType("application/json");
        committed.flushBuffer();
        committed.getWriter().close();
        assertEquals("application/json", committed.headers().getFirst("Content-Type"));
        CapturedResponse unused = new CapturedResponse(null);
        unused.setContentType("text/plain");
        unused.getWriter().close();
        assertEquals("text/plain", unused.headers().getFirst("Content-Type"));
        CapturedResponse written = new CapturedResponse(null);
        written.setContentType("text/plain");
        written.getWriter().write("x");
        written.getWriter().close();
        assertEquals("text/plain;charset=ISO-8859-1", written.headers().getFirst("Content-Type"));
    }

    @Test
    void ac_aud_17_an_error_or_a_redirect_drops_the_body() throws IOException {
        CapturedResponse error = new CapturedResponse(null);
        error.sendError(404);
        error.getOutputStream().write(new byte[10]);
        assertEquals(404, error.status());
        assertEquals(0, error.size());
        CapturedResponse redirect = new CapturedResponse(null);
        redirect.sendRedirect("/next");
        assertEquals(302, redirect.status());
        assertEquals("/next", redirect.headers().getFirst("Location"));
    }
}
