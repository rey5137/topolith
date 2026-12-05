package io.github.rey5137.topolith.tooling.internal;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StrictJsonTest {
    @Test
    void ac_rep_27_rejects_non_integer_and_invalid_numbers() {
        for (String value : List.of("1.5", "1e0", "01", "+1", "9223372036854775808")) {
            assertThrows(IllegalArgumentException.class, () -> StrictJson.parse(value), value);
        }
    }

    @Test
    void ac_rep_27_rejects_invalid_strings_and_structures() {
        for (String value : List.of("\"a\u0001b\"", "\"\\x\"", "\"\\u12G4\"", "[] trailing",
                "{\"key\":1,\"key\":2}", "[".repeat(130) + "0" + "]".repeat(130))) {
            assertThrows(IllegalArgumentException.class, () -> StrictJson.parse(value), value);
        }
    }

    @Test
    void ac_rep_27_decodes_unicode_text_and_surrogate_pair() {
        assertEquals("é", StrictJson.parse("\"é\"").asText());
        assertEquals("😀", StrictJson.parse("\"\\uD83D\\uDE00\"").asText());
    }
}
