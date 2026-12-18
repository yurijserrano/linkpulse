package br.com.yuriserrano.linkpulse.analytics.persistence;

import java.time.Instant;
import java.util.UUID;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectStatistics;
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

    @Query("""
            select new br.com.yuriserrano.linkpulse.analytics.domain.RedirectStatistics(
                count(*), max(event.occurredAt))
            from RedirectEventEntity event
            where event.code = :code
            """)
    RedirectStatistics statistics(String code);
}
