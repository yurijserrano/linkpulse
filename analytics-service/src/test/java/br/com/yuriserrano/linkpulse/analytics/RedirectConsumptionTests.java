package br.com.yuriserrano.linkpulse.analytics;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectStatistics;
import br.com.yuriserrano.linkpulse.analytics.domain.ShortCode;
import br.com.yuriserrano.linkpulse.analytics.messaging.RedirectTopology;
import br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
@Isolated("Uses a deferred constraint trigger on the dedicated test database")
class RedirectConsumptionTests {

    private static final String KEY = "redirect.requested.v1";
    private static final Duration WAIT = Duration.ofSeconds(12);

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private MeterRegistry metrics;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AnalyticsService analytics;

    @Test
    void acknowledgesCommittedEventsAndDuplicatesWithoutOverwriting(
            @Autowired SimpleMessageListenerContainer listener) throws Exception {
        String original = event("Consume1");
        var acks = new AtomicInteger();
        double duplicates = count("DUPLICATE");
        // The container copies its acknowledgement hook when creating a consumer.
        listener.stop();
        listener.setMessageAckListener((success, tag, error) -> {
            if (success && analytics.statistics(new ShortCode("Consume1")).totalRedirects() == 1) {
                acks.incrementAndGet();
            }
        });
        try {
            listener.start();
            send(original);
            send(original);
            send(original.replace("Consume1", "Consume2").replace("19:30", "20:30"));
            await().atMost(WAIT).until(() -> acks.get() == 3);
            assertThat(count("DUPLICATE")).isEqualTo(duplicates + 2);
            assertThat(analytics.statistics(new ShortCode("Consume1")))
                    .isEqualTo(new RedirectStatistics(1, Instant.parse("2026-12-18T19:30:00Z")));
            assertThat(analytics.statistics(new ShortCode("Consume2")).totalRedirects()).isZero();
        } finally {
            listener.stop();
            listener.setMessageAckListener((success, tag, error) -> { });
            listener.start();
        }
    }

    @Test
    void deadLettersInvalidBodiesAndUnsupportedRoutesOnce() throws Exception {
        String valid = event("Invalid1");
        send("{");
        assertDeadLetter("{");
        String invalid = valid.replace("Invalid1", "invalid!");
        send(invalid);
        assertDeadLetter(invalid);
        // Bypass the direct binding to deliver an unsupported key to the v1 consumer.
        rabbit.send("", RedirectTopology.QUEUE, MessageBuilder.withBody(valid.getBytes(UTF_8))
                .setContentType("application/json").build());
        assertDeadLetter(valid);
        assertThat(count("unsupported-version")).isOne();
        assertThat(count("invalid-fields")).isOne();
        assertThat(count("malformed-json")).isOne();
        assertThat(analytics.statistics(new ShortCode("Invalid1")).totalRedirects()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"Fail0001,23514,1,1,permanent-failure", "Recover1,40001,2,3,REGISTERED",
            "Exhaust1,40001,3,3,retries-exhausted"})
    void handlesFailuresAtCommit(String code, String state, int failures, int attempts, String outcome) throws Exception {
        String body = event(code);
        double before = count(outcome);
        double retries = count("retry");
        jdbc.execute("CREATE SEQUENCE test_attempt");
        try {
            // Sequence advancement survives rollback, unlike rows in the failed transaction.
            jdbc.execute("""
                    CREATE FUNCTION fail_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF nextval('test_attempt') <= %d THEN
                            RAISE EXCEPTION 'injected commit failure' USING ERRCODE = '%s';
                        END IF;
                        RETURN NEW;
                    END $$
                    """.formatted(failures, state));
            jdbc.execute("""
                    CREATE CONSTRAINT TRIGGER test_commit AFTER INSERT ON redirect_events
                    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fail_commit()
                    """);
            send(body);
            await().atMost(WAIT).until(() -> count(outcome) == before + 1);
            boolean recovered = outcome.equals("REGISTERED");
            if (!recovered) {
                assertDeadLetter(body);
            }
            assertThat(jdbc.queryForObject("SELECT last_value FROM test_attempt", Long.class)).isEqualTo(attempts);
            assertThat(count("retry")).isEqualTo(retries + attempts - 1);
            assertThat(analytics.statistics(new ShortCode(code)).totalRedirects()).isEqualTo(recovered ? 1 : 0);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_commit ON redirect_events");
            jdbc.execute("DROP FUNCTION IF EXISTS fail_commit()");
            jdbc.execute("DROP SEQUENCE test_attempt");
        }
    }

    private String event(String code) throws Exception {
        return Files.readString(Path.of("../docs/redirect.requested.v1.json"))
                .replace("a8F2kP7z", code)
                .replace("550e8400-e29b-41d4-a716-446655440000", java.util.UUID.randomUUID().toString());
    }

    private void send(String body) {
        rabbit.send(RedirectTopology.EXCHANGE, KEY, MessageBuilder.withBody(body.getBytes(UTF_8))
                .setContentType("application/json").build());
    }

    private void assertDeadLetter(String expected) {
        var dead = rabbit.receive(RedirectTopology.DEAD_QUEUE, 10000);
        assertThat(dead).isNotNull();
        assertThat(new String(dead.getBody(), UTF_8)).isEqualTo(expected);
        var deaths = dead.getMessageProperties().getXDeathHeader();
        assertThat(deaths).hasSize(1);
        assertThat(deaths.getFirst().get("reason")).isEqualTo("rejected");
        assertThat(deaths.getFirst().get("count")).isEqualTo(1L);
    }

    private double count(String outcome) {
        return metrics.counter("linkpulse.redirect.consumption", "outcome", outcome).count();
    }
}
