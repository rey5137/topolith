package io.github.rey5137.topolith.spring.boot.internal;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;

/** Broker metadata stays separate from the already serialized payload. Context keys round-trip without collisions. */
@Incubating
public final class EnvelopeHeaders {
    private static final String TYPE = "topolith-event-type";
    private static final String PUBLISHER = "topolith-publisher-module";
    private static final String CONTEXT = "topolith-context-";

    private EnvelopeHeaders() { }

    public static Map<String, String> encode(Envelope envelope) {
        Map<String, String> result = new LinkedHashMap<>();
        result.put(TYPE, envelope.eventType());
        result.put(PUBLISHER, envelope.publisherModule());
        var encoder = Base64.getUrlEncoder().withoutPadding();
        envelope.headers().forEach((key, value) -> result.put(CONTEXT + encoder
                .encodeToString(key.getBytes(StandardCharsets.UTF_8)), value));
        return result;
    }

    public static Envelope decode(String payload, Map<String, String> headers) {
        Map<String, String> context = new LinkedHashMap<>();
        headers.forEach((key, value) -> {
            if (key.startsWith(CONTEXT)) {
                context.put(new String(Base64.getUrlDecoder().decode(key.substring(CONTEXT.length())),
                        StandardCharsets.UTF_8), value);
            }
        });
        return new Envelope(java.util.Objects.requireNonNull(headers.get(TYPE), TYPE),
                java.util.Objects.requireNonNull(headers.get(PUBLISHER), PUBLISHER), payload, context);
    }
}
