package io.github.rey5137.topolith.events;

import java.util.Map;

import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvelopeHeadersTest {
    @Test void ac_evt_16_payload_context_and_reserved_names_round_trip_unchanged() {
        var envelope = new Envelope("payment.api.OrderPlaced", "payment", " { \"id\": 7 } ",
                Map.of("topolith-event-type", "context", "trace/ü", "value"));
        var headers = EnvelopeHeaders.encode(envelope);
        assertThat(headers.keySet()).allMatch(key -> key.startsWith("topolith-"));
        assertThat(EnvelopeHeaders.decode(envelope.payload(), headers)).isEqualTo(envelope);
    }

    @Test void ac_evt_35_missing_metadata_fails_inbound_instead_of_acknowledging() {
        assertThatThrownBy(() -> EnvelopeHeaders.decode("{}", Map.of())).isInstanceOf(NullPointerException.class);
    }
}
