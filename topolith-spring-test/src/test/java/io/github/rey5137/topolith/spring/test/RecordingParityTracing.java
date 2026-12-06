package io.github.rey5137.topolith.spring.test;

import java.util.List;

import brave.Tracing;
import brave.propagation.ThreadLocalCurrentTraceContext;
import brave.sampler.Sampler;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.CurrentTraceContext;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.brave.bridge.BraveCurrentTraceContext;
import io.micrometer.tracing.brave.bridge.BravePropagator;
import io.micrometer.tracing.brave.bridge.BraveTracer;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.micrometer.tracing.handler.PropagatingSenderTracingObservationHandler;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;

import static org.junit.jupiter.api.Assertions.*;

/** Real tracing stays isolated from the optional-classpath parity probe. */
final class RecordingParityTracing implements AutoCloseable {
    private static final String TRACE_ID = "463ac35c9f6413ad";
    private static final String UPSTREAM_SPAN = "a2fb4a1d1a96d312";
    private final Tracing brave = Tracing.newBuilder()
            .currentTraceContext(ThreadLocalCurrentTraceContext.newBuilder().build())
            .sampler(Sampler.ALWAYS_SAMPLE).build();
    private final BraveTracer tracer = new BraveTracer(brave.tracer(),
            new BraveCurrentTraceContext(brave.currentTraceContext()));

    RecordingParityTracing(ObservationRegistry registry) {
        var propagator = new BravePropagator(brave);
        registry.observationConfig().observationHandler(new ObservationHandler.FirstMatchingCompositeObservationHandler(
                new PropagatingSenderTracingObservationHandler<>(tracer, propagator),
                new PropagatingReceiverTracingObservationHandler<>(tracer, propagator),
                new DefaultTracingObservationHandler(tracer)));
    }

    CurrentTraceContext.Scope openTrace() {
        assertCleared();
        return tracer.currentTraceContext().newScope(tracer.traceContextBuilder()
                .traceId(TRACE_ID).spanId(UPSTREAM_SPAN).sampled(true).build());
    }

    void assertCall(Observation.Context call, Observation parent, List<Observation.Context> http) {
        var span = trace(call);
        if (parent == null) {
            assertNull(span.parentId());
            assertNotEquals(TRACE_ID, span.traceId());
            assertNull(tracer.currentSpan());
            assertNull(tracer.currentTraceContext().context());
        } else {
            var root = trace(parent.getContext());
            assertEquals(UPSTREAM_SPAN, root.parentId());
            assertEquals(TRACE_ID, root.traceId());
            assertEquals(root.traceId(), span.traceId());
            assertEquals(root.spanId(), span.parentId());
            assertEquals(root.spanId(), tracer.currentSpan().context().spanId());
        }
        for (var child : http) {
            var transport = trace(child);
            assertEquals(span.traceId(), transport.traceId());
            assertEquals(span.spanId(), transport.parentId());
            assertNotEquals(span.spanId(), transport.spanId());
        }
    }

    String shape(List<Observation.Context> observations) {
        return observations.stream().map(context -> context.getName() + ":"
                + (TRACE_ID.equals(trace(context).traceId()) ? TRACE_ID : "worker-trace"))
                .sorted().toList().toString();
    }

    private static TraceContext trace(Observation.Context context) {
        TracingContext tracing = context.get(TracingContext.class);
        assertNotNull(tracing, context.getName());
        assertNotNull(tracing.getSpan(), context.getName());
        assertFalse(tracing.getSpan().isNoop(), context.getName());
        return tracing.getSpan().context();
    }

    void assertCleared() {
        assertNull(tracer.currentSpan());
        assertNull(tracer.currentTraceContext().context());
    }

    @Override public void close() { brave.close(); }
}
