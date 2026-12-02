package io.github.rey5137.topolith.spring.boot.internal;

import java.util.Map;

import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventEnvelopeHeadersTest {
    @Test void ac_evt_28_ac_evt_36_shared_metadata_encoding_is_reversible_without_changing_json() {
        var envelope = new Envelope("payment.api.OrderPlaced", "payment", " { \"id\": 7 } ",
                Map.of("topolith-event-type", "context", "trace/ü", "value"));
        var headers = EnvelopeHeaders.encode(envelope);
        assertThat(headers.keySet()).allMatch(key -> key.startsWith("topolith-"));
        assertThat(headers).containsEntry("topolith-event-type", envelope.eventType())
                .containsEntry("topolith-publisher-module", envelope.publisherModule());
        assertThat(EnvelopeHeaders.decode(envelope.payload(), headers)).isEqualTo(envelope);
    }

    @Test void ac_evt_36_missing_or_malformed_metadata_throws_instead_of_acknowledging() {
        assertThatThrownBy(() -> EnvelopeHeaders.decode("{}", Map.of())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> EnvelopeHeaders.decode("{}", Map.of("topolith-event-type", "payment.OrderPlaced",
                "topolith-publisher-module", "payment", "topolith-context-!", "bad")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
