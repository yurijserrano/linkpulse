package br.com.yuriserrano.linkpulse.link.messaging;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

record RedirectRequested(UUID eventId, String code, String eventType, String occurredAt) {

    static final String ROUTING_KEY = "redirect.requested.v1";

    static RedirectRequested create(String code) {
        return new RedirectRequested(UUID.randomUUID(), code, "REDIRECT_REQUESTED",
                Instant.now().truncatedTo(ChronoUnit.MICROS).toString());
    }
}
