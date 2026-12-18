package br.com.yuriserrano.linkpulse.analytics;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent;
import br.com.yuriserrano.linkpulse.analytics.domain.RedirectStatistics;
import br.com.yuriserrano.linkpulse.analytics.domain.ShortCode;
import br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService;
import br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService.Registration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent.EventType.REDIRECT_REQUESTED;
import static br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService.Registration.DUPLICATE;
import static br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService.Registration.REGISTERED;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class EventRegistrationTests {

    private static final Instant OCCURRED = Instant.parse("2026-12-18T13:30:00.123456Z");

    @Autowired
    private AnalyticsService analytics;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void commitsBeforeReturningEvenWhenTheCallerRollsBack(@Autowired TransactionTemplate transaction) {
        var event = event(1, "Commit01", OCCURRED);
        transaction.executeWithoutResult(status -> {
            assertThat(analytics.register(event)).isEqualTo(REGISTERED);
            status.setRollbackOnly();
        });
        assertThat(stored(event.eventId())).isEqualTo(event);
    }

    @Test
    void replayAndConflictingPayloadsKeepTheFirstCommittedRow() {
        var original = event(2, "Repeat01", OCCURRED);
        assertThat(analytics.register(original)).isEqualTo(REGISTERED);
        assertThat(analytics.register(original)).isEqualTo(DUPLICATE);
        assertThat(analytics.register(event(2, "Repeat02", OCCURRED.plusSeconds(30)))).isEqualTo(DUPLICATE);
        assertThat(stored(original.eventId())).isEqualTo(original);
        assertThat(count("Repeat01")).isOne();
        assertThat(count("Repeat02")).isZero();
    }

    @Test
    void distinctIdsWithIdenticalPayloadsAreSeparateRequests() {
        assertThat(analytics.register(event(3, "Twice001", OCCURRED))).isEqualTo(REGISTERED);
        assertThat(analytics.register(event(4, "Twice001", OCCURRED))).isEqualTo(REGISTERED);
        assertThat(count("Twice001")).isEqualTo(2);
    }

    @Test
    void concurrentDeliveriesOfOneIdHaveOneWinner() throws Exception {
        var event = event(5, "Race0001", OCCURRED);
        var results = race(java.util.Collections.nCopies(8, event));
        assertThat(results).containsOnlyOnce(REGISTERED).containsOnly(REGISTERED, DUPLICATE);
        assertThat(stored(event.eventId())).isEqualTo(event);
        assertThat(count("Race0001")).isOne();
        assertThat(analytics.statistics(event.code())).isEqualTo(new RedirectStatistics(1, OCCURRED));
    }

    @Test
    void competingPayloadsCannotReplaceTheWinner() throws Exception {
        var first = event(6, "Race0002", OCCURRED);
        var second = event(6, "Race0003", OCCURRED.plusSeconds(1));
        var results = race(List.of(first, second));
        assertThat(results).containsExactlyInAnyOrder(REGISTERED, DUPLICATE);
        assertThat(stored(first.eventId())).isEqualTo(results.getFirst() == REGISTERED ? first : second);
    }

    @Test
    void concurrentDistinctEventsForOneCodeAllCommit() throws Exception {
        var events = IntStream.range(0, 8)
                .mapToObj(i -> event(10 + i, "Race0004", OCCURRED.plusSeconds(i)))
                .toList();
        assertThat(race(events)).hasSize(8).containsOnly(REGISTERED);
        assertThat(count("Race0004")).isEqualTo(8);
        assertThat(analytics.statistics(new ShortCode("Race0004")))
                .isEqualTo(new RedirectStatistics(8, OCCURRED.plusSeconds(7)));
    }

    private List<Registration> race(List<RedirectRequestEvent> events) throws Exception {
        var start = new CyclicBarrier(events.size());
        try (var pool = Executors.newFixedThreadPool(events.size())) {
            var futures = new ArrayList<Future<Registration>>();
            for (var event : events) {
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return analytics.register(event);
                }));
            }
            var results = new ArrayList<Registration>();
            for (var future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private RedirectRequestEvent stored(UUID id) {
        return jdbc.queryForObject("""
                SELECT event_id, code, occurred_at FROM redirect_events WHERE event_id = ?
                """, (row, index) -> new RedirectRequestEvent(row.getObject(1, UUID.class),
                new ShortCode(row.getString(2)), REDIRECT_REQUESTED,
                row.getObject(3, OffsetDateTime.class).toInstant()), id);
    }

    private long count(String code) {
        return jdbc.queryForObject("SELECT count(*) FROM redirect_events WHERE code = ?", Long.class, code);
    }

    private RedirectRequestEvent event(long id, String code, Instant occurredAt) {
        return new RedirectRequestEvent(new UUID(0, id), new ShortCode(code), REDIRECT_REQUESTED, occurredAt);
    }
}
