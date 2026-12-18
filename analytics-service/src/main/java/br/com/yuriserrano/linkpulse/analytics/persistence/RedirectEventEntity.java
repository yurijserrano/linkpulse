package br.com.yuriserrano.linkpulse.analytics.persistence;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "redirect_events")
public class RedirectEventEntity {

    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(nullable = false, length = 8)
    private String code;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    protected RedirectEventEntity() {
    }
}
