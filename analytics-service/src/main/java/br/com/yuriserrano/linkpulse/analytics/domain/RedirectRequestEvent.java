package br.com.yuriserrano.linkpulse.analytics.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record RedirectRequestEvent(UUID eventId, ShortCode code, EventType eventType, Instant occurredAt) {

    public enum EventType {
        REDIRECT_REQUESTED
    }

    public RedirectRequestEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
