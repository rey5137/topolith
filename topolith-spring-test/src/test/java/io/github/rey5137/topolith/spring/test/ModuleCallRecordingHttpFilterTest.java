package io.github.rey5137.topolith.spring.test;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCallRecordingHttpFilterTest {
    private final ModuleCallRecorder recorder = new ModuleCallRecorder(id -> Mode.INTERNAL);
    private final ModuleCallRecorder.Run run = new ModuleCallRecorder.Run("example.A");
    private final ObservationRegistry registry = ObservationRegistry.create();
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();

    ModuleCallRecordingHttpFilterTest() {
        registry.observationConfig().observationHandler(recorder);
        RecordingServletFilter.install(beans, recorder);
    }

    @Test
    void ac_test_40_carrier_hides_header_restores_dispatch_and_cleans_scope_on_error() throws Exception {
        String identity = recorder.begin(run, "test");
        String token = recorder.httpToken();
        assertNotEquals(identity, token);
        var request = new MockHttpServletRequest();
        request.addHeader(RecordingServletFilter.HEADER, token);
        assertThrows(IllegalStateException.class, () -> filter().doFilter(request, new MockHttpServletResponse(),
                (req, res) -> {
                    var http = (HttpServletRequest) req;
                    assertNull(http.getHeader(RecordingServletFilter.HEADER));
                    assertFalse(http.getHeaders(RecordingServletFilter.HEADER).hasMoreElements());
                    assertFalse(Collections.list(http.getHeaderNames()).contains(RecordingServletFilter.HEADER));
                    call();
                    throw new IllegalStateException("failed");
                }));
        recorder.end();
        assertNull(recorder.httpToken());
        request.setDispatcherType(DispatcherType.ASYNC);
        filter().doFilter(request, new MockHttpServletResponse(), (req, res) -> call());
        assertNull(recorder.httpToken());
        assertEquals(1, run.audit.snapshot().attributed());
        assertEquals(1, run.audit.snapshot().late());
    }

    @Test
    void ac_test_40_active_request_is_attributed_to_its_owner() throws Exception {
        recorder.begin(run, "test");
        String token = recorder.httpToken();
        try (var ignored = recorder.restoreToken(null)) { dispatch(token); }
        assertEquals(1, run.audit.snapshot().attributed());
        assertEquals(0, recorder.contextAudit().eligibleStarts());
        recorder.end();
    }

    @Test
    void ac_test_40_simultaneous_http_tokens_keep_their_invocation_owners() throws Exception {
        var ready = new CountDownLatch(2);
        var complete = new CountDownLatch(2);
        try (var threads = Executors.newFixedThreadPool(4)) {
            var first = threads.submit(() -> {
                concurrentRequest("first", ready, complete, threads);
                return null;
            });
            var second = threads.submit(() -> {
                concurrentRequest("second", ready, complete, threads);
                return null;
            });
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        String rows = run.jsonl();
        assertTrue(rows.contains("\"test\":\"example.A#first\""));
        assertTrue(rows.contains("\"test\":\"example.A#second\""));
        assertEquals(2, run.count());
        assertEquals(2, run.audit.snapshot().attributed());
        assertEquals(0, recorder.contextAudit().eligibleStarts());
    }

    private void concurrentRequest(String name, CountDownLatch ready, CountDownLatch complete,
            java.util.concurrent.ExecutorService threads) throws Exception {
        recorder.begin(run, name);
        try {
            String token = recorder.httpToken();
            ready.countDown();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            var request = threads.submit(() -> {
                try { dispatch(token); }
                finally { complete.countDown(); }
                return null;
            });
            assertTrue(complete.await(5, TimeUnit.SECONDS));
            request.get(5, TimeUnit.SECONDS);
        } finally {
            recorder.end();
        }
    }

    @Test
    void ac_test_40_missing_invalid_cross_context_and_conflicting_tokens_are_audited() throws Exception {
        recorder.begin(run, "test");
        String token = recorder.httpToken();
        try (var ignored = recorder.restoreToken(null)) {
            dispatch(null);
            dispatch("unknown");
            var foreign = new ModuleCallRecorder(id -> Mode.INTERNAL);
            try (var foreignScope = foreign.restoreHttpToken(token)) { foreign.onStart(context()); }
            assertEquals("invalid-token", foreign.contextAudit().reasons().getFirst().reason().code());
        }
        var other = new ModuleCallRecorder.Run("example.B");
        recorder.begin(other, "test");
        dispatch(token);
        recorder.end();
        var audit = recorder.contextAudit();
        assertEquals(3, audit.unattributed());
        assertTrue(audit.failed());
        assertEquals(1, count(audit, "missing-token"));
        assertEquals(1, count(audit, "invalid-token"));
        assertEquals(1, count(audit, "conflicting-owner"));
    }

    @Test
    void ac_test_40_duplicate_headers_resolve_same_owner_and_conflicting_owners() throws Exception {
        String owner = recorder.begin(run, "first");
        String first = recorder.httpToken();
        String same = recorder.httpToken();
        var other = new ModuleCallRecorder.Run("example.B");
        recorder.begin(other, "second");
        String second = recorder.httpToken();
        try (var ignored = recorder.restoreToken(null)) {
            var request = new MockHttpServletRequest();
            request.addHeader(RecordingServletFilter.HEADER, first);
            request.addHeader(RecordingServletFilter.HEADER, first);
            request.addHeader(RecordingServletFilter.HEADER, same);
            filter().doFilter(request, new MockHttpServletResponse(), (req, res) -> call());
            assertEquals(1, run.audit.snapshot().attributed());
            request = new MockHttpServletRequest();
            request.addHeader(RecordingServletFilter.HEADER, first);
            request.addHeader(RecordingServletFilter.HEADER, second);
            filter().doFilter(request, new MockHttpServletResponse(), (req, res) -> call());
            assertEquals(1, count(recorder.contextAudit(), "conflicting-owner"));
            request = new MockHttpServletRequest();
            request.addHeader(RecordingServletFilter.HEADER, first);
            request.addHeader(RecordingServletFilter.HEADER, "unknown");
            filter().doFilter(request, new MockHttpServletResponse(), (req, res) -> call());
            assertEquals(1, count(recorder.contextAudit(), "invalid-token"));
        }
        recorder.end();
        try (var ignored = recorder.restoreToken(owner)) { recorder.end(); }
    }

    @Test
    void ac_test_40_finished_invocation_tokens_are_late_until_exchange_completion() throws Exception {
        recorder.begin(run, "first");
        String pending = recorder.httpToken();
        recorder.end();
        dispatch(pending);
        assertEquals(1, run.audit.snapshot().late());
        assertEquals(0, count(recorder.contextAudit(), "invalid-token"));
        recorder.begin(run, "second");
        String completed = recorder.httpToken();
        recorder.releaseHttpToken(completed);
        try (var ignored = recorder.restoreToken(null)) { dispatch(completed); }
        assertEquals(1, count(recorder.contextAudit(), "invalid-token"));
        recorder.end();
    }

    @Test
    void ac_test_40_loopback_filter_excludes_pre_handler_calls_and_async_dispatch() throws Exception {
        var filter = new RecordingServletFilter(recorder, "ledger"::equals);
        var request = new MockHttpServletRequest("GET", "/host/api/ledger/nested");
        request.setContextPath("/host");
        request.setServletPath("/api");
        request.setPathInfo("/ledger/nested");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> call());
        request.setDispatcherType(DispatcherType.ASYNC);
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> call());
        assertEquals(0, recorder.contextAudit().eligibleStarts());
        call();
        assertEquals(1, count(recorder.contextAudit(), "missing-token"));
    }

    @Test
    void ac_test_40_no_token_keeps_class_fixture_scope_on_the_test_thread() throws Exception {
        try (var scope = recorder.identify(ModuleCallRecorder.Activity.CLASS_FIXTURE)) {
            dispatch(null);
            call();
        }
        assertEquals(2, recorder.contextAudit().fixture());
        assertEquals(0, recorder.contextAudit().unattributed());
    }

    private long count(RecordingAudit.Snapshot audit, String code) {
        return audit.reasons().stream().filter(entry -> code.equals(entry.reason().code()))
                .mapToLong(RecordingAudit.Entry::count).sum();
    }

    private void dispatch(String token) throws Exception {
        var request = new MockHttpServletRequest();
        if (token != null) { request.addHeader(RecordingServletFilter.HEADER, token); }
        filter().doFilter(request, new MockHttpServletResponse(), (req, res) -> call());
    }

    private Filter filter() {
        return ((FilterRegistrationBean<?>) beans.getBean(RecordingServletFilter.class.getName())).getFilter();
    }

    private void call() {
        Observation.createNotStarted("topolith.module.call", this::context, registry).start().stop();
    }

    private ModuleCallContext context() {
        var context = new ModuleCallContext("alpha", Mode.INTERNAL, ModuleCallRecorderTest.Contract.class, "read");
        context.setName("topolith.module.call");
        context.setCallerModule("_host");
        return context;
    }
}
