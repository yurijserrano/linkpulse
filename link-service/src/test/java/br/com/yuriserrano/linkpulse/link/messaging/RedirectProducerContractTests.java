package br.com.yuriserrano.linkpulse.link.messaging;

import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class RedirectProducerContractTests {

    @Test
    void matchesTheCanonicalWireObject() {
        var mapper = JsonMapper.builder().build();
        var event = new RedirectRequested(UUID.fromString("550e8400-e29b-41d4-a716-446655440000"),
                "a8F2kP7z", "REDIRECT_REQUESTED", "2026-12-18T19:30:00Z");
        assertThat(RedirectRequested.ROUTING_KEY).isEqualTo("redirect.requested.v1");
        assertThat(mapper.readTree(mapper.writeValueAsBytes(event)))
                .isEqualTo(mapper.readTree(Path.of("../docs/redirect.requested.v1.json").toFile()));
    }

    @Test
    void capturesMicrosecondOccurrenceOncePerRequest() {
        var event = RedirectRequested.create("a8F2kP7z");
        assertThat(event.eventId().version()).isEqualTo(4);
        assertThat(event.eventType()).isEqualTo("REDIRECT_REQUESTED");
        assertThat(event.code()).isEqualTo("a8F2kP7z");
        assertThat(Instant.parse(event.occurredAt()).getNano() % 1000).isZero();
        assertThat(event.occurredAt()).endsWith("Z");
    }
}
