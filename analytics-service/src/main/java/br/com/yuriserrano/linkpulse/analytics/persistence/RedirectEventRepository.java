package br.com.yuriserrano.linkpulse.analytics.persistence;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface RedirectEventRepository extends Repository<RedirectEventEntity, UUID> {

    @Modifying
    @Query(value = """
            INSERT INTO redirect_events (event_id, code, occurred_at)
            VALUES (:eventId, :code, :occurredAt)
            ON CONFLICT (event_id) DO NOTHING
            """, nativeQuery = true)
    int insert(UUID eventId, String code, Instant occurredAt);
}
