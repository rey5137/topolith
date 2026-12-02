package io.github.rey5137.topolith.events;

import java.util.Map;

import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;

/** Shared wire encoding used by the optional broker adapters. */
final class EnvelopeHeaders {
    private EnvelopeHeaders() { }

    static Map<String, String> encode(Envelope envelope) {
        return io.github.rey5137.topolith.spring.boot.internal.EnvelopeHeaders.encode(envelope);
    }

    static Envelope decode(String payload, Map<String, String> headers) {
        return io.github.rey5137.topolith.spring.boot.internal.EnvelopeHeaders.decode(payload, headers);
    }
}
