package br.com.yuriserrano.linkpulse.analytics;

import java.time.Instant;
import java.util.UUID;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent;
import br.com.yuriserrano.linkpulse.analytics.domain.RedirectStatistics;
import br.com.yuriserrano.linkpulse.analytics.domain.ShortCode;
import br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import static br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent.EventType.REDIRECT_REQUESTED;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class RedirectStatisticsTests {

    private static final Instant LATEST = Instant.parse("2026-12-18T13:30:00.123456Z");

    @Autowired
    private AnalyticsService analytics;

    @Test
    void emptyCodeHistoryHasNoLatestTime() {
        assertThat(analytics.statistics(new ShortCode("NoHits01"))).isEqualTo(new RedirectStatistics(0, null));
    }

    @Test
    void usesEventTimeForOutOfOrderArrivalsAndIgnoresReplays() {
        var code = new ShortCode("Latest01");
        var earlier = event(31, code, LATEST.minusSeconds(60));
        analytics.register(event(30, code, LATEST));
        analytics.register(earlier);
        analytics.register(earlier);
        analytics.register(event(30, code, LATEST.plusSeconds(60)));

        assertThat(analytics.statistics(code)).isEqualTo(new RedirectStatistics(2, LATEST));
    }

    @Test
    void separatesCodesIncludingCaseOnlyDifferences() {
        var upper = new ShortCode("Scope001");
        var lower = new ShortCode("scope001");
        analytics.register(event(32, upper, LATEST));
        analytics.register(event(33, upper, LATEST));
        analytics.register(event(34, lower, LATEST.minusSeconds(5)));

        assertThat(analytics.statistics(upper)).isEqualTo(new RedirectStatistics(2, LATEST));
        assertThat(analytics.statistics(lower)).isEqualTo(new RedirectStatistics(1, LATEST.minusSeconds(5)));
        assertThat(analytics.statistics(new ShortCode("Scope002"))).isEqualTo(new RedirectStatistics(0, null));
    }

    private RedirectRequestEvent event(long id, ShortCode code, Instant time) {
        return new RedirectRequestEvent(new UUID(0, id), code, REDIRECT_REQUESTED, time);
    }
}
