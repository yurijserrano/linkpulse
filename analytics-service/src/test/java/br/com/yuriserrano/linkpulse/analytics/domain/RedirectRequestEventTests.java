package br.com.yuriserrano.linkpulse.analytics.domain;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent.EventType.REDIRECT_REQUESTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RedirectRequestEventTests {

    private static final UUID ID = UUID.fromString("75d70e80-1b71-4d36-b597-41b839d38154");
    private static final ShortCode CODE = new ShortCode("a8F2kP7z");
    private static final Instant OCCURRED = Instant.parse("2026-12-18T13:30:00.123456Z");

    @Test
    void preservesSuppliedIdentityOccurrenceAndCaseAcrossAttempts() {
        var event = new RedirectRequestEvent(ID, CODE, REDIRECT_REQUESTED, OCCURRED);
        assertThat(event.eventId()).isEqualTo(ID);
        assertThat(event.occurredAt()).isEqualTo(OCCURRED);
        assertThat(event.eventType()).isEqualTo(REDIRECT_REQUESTED);
        assertThat(event.code().value()).isEqualTo("a8F2kP7z");
        assertThat(event.code()).isNotEqualTo(new ShortCode("A8F2kP7z"));
        assertThat(new RedirectRequestEvent(ID, CODE, REDIRECT_REQUESTED, OCCURRED)).isEqualTo(event);
    }

    @Test
    void rejectsMissingFieldsWithoutGeneratingDefaults() {
        assertThatNullPointerException().isThrownBy(() -> new RedirectRequestEvent(null, CODE, REDIRECT_REQUESTED, OCCURRED));
        assertThatNullPointerException().isThrownBy(() -> new RedirectRequestEvent(ID, null, REDIRECT_REQUESTED, OCCURRED));
        assertThatNullPointerException().isThrownBy(() -> new RedirectRequestEvent(ID, CODE, null, OCCURRED));
        assertThatNullPointerException().isThrownBy(() -> new RedirectRequestEvent(ID, CODE, REDIRECT_REQUESTED, null));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"1234567", "123456789", "aBc1234!", "aBc1234 ", "ábc12345", "1234567０", "12345678\n"})
    void rejectsCodesOutsideTheEightCharacterAsciiAlphabet(String value) {
        assertThatThrownBy(() -> new ShortCode(value)).isInstanceOf(InvalidShortCodeException.class);
    }
}
