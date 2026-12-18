package br.com.yuriserrano.linkpulse.analytics.messaging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RedirectConsumerContractTests {

    private final RedirectDecoder decoder = new RedirectDecoder();
    private final String key = "redirect.requested.v1";

    @Test
    void readsCanonicalPayloadAndAdditiveFields() throws IOException {
        var event = decoder.decode(key, fixture().getBytes(UTF_8));
        assertThat(event.eventId().toString()).isEqualTo("550e8400-e29b-41d4-a716-446655440000");
        assertThat(event.code().value()).isEqualTo("a8F2kP7z");
        assertThat(event.eventType().name()).isEqualTo("REDIRECT_REQUESTED");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-12-18T19:30:00Z"));
        String extended = fixture().replace("{", "{\"extra\":true,");
        assertThat(decoder.decode(key, extended.getBytes(UTF_8))).isEqualTo(event);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "{}", "null", "[]", "1"})
    void rejectsMalformedOrIncompleteBodies(String payload) {
        assertThatThrownBy(() -> decoder.decode(key, payload.getBytes(UTF_8))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsWrongVersionEncodingAndExcessSize() throws IOException {
        byte[] valid = fixture().getBytes(UTF_8);
        assertThatThrownBy(() -> decoder.decode("redirect.requested.v2", valid)).hasMessage("unsupported-version");
        assertThatThrownBy(() -> decoder.decode(key, new byte[]{(byte) 0xff})).hasMessage("malformed-json");
        assertThatThrownBy(() -> decoder.decode(key, new byte[4097])).hasMessage("oversized");
    }

    @Test
    void rejectsAmbiguousAndInvalidFields() throws IOException {
        String valid = fixture();
        for (String invalid : new String[]{valid + "{}", valid.replace("{", "{\"code\":\"Ab123456\","),
                valid.replace("550e8400-e29b-41d4-a716-446655440000", "1-1-1-1-1"),
                valid.replace("REDIRECT_REQUESTED", "OTHER"), valid.replace("a8F2kP7z", "invalid!"),
                valid.replace("\"a8F2kP7z\"", "12345678"), valid.replace("19:30:00Z", "24:00:00Z"),
                valid.replace("19:30:00Z", "19:30:00"), valid.replace("00Z", "00.1234567Z")}) {
            assertThatThrownBy(() -> decoder.decode(key, invalid.getBytes(UTF_8)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private String fixture() throws IOException {
        return Files.readString(Path.of("../docs/redirect.requested.v1.json"));
    }
}
