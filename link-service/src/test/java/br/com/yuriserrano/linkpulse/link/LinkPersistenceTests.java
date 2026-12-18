package br.com.yuriserrano.linkpulse.link;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import br.com.yuriserrano.linkpulse.link.persistence.Link;
import br.com.yuriserrano.linkpulse.link.service.CodeAllocationException;
import br.com.yuriserrano.linkpulse.link.service.LinkService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class LinkPersistenceTests {

    private static final String FIRST = "https://example.org/first";
    private static final String SECOND = "https://example.org/second";

    @Autowired
    private LinkService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PostgresTestConfiguration.ScriptedCodes codes;

    @AfterEach
    void resetCodes() {
        codes.use();
    }

    @Test
    void flywayCreatedTheSchema() {
        assertThat(jdbc.queryForObject("""
                SELECT script FROM flyway_schema_history WHERE version = '1' AND success
                """, String.class)).isEqualTo("V1__create_links.sql");
        assertThat(jdbc.queryForObject("""
                SELECT data_type FROM information_schema.columns
                WHERE table_name = 'links' AND column_name = 'created_at'
                """, String.class)).isEqualTo("timestamp with time zone");
    }

    @Test
    void retrievesExactStoredValuesAndDistinguishesCase() {
        codes.use("Case1234", "case1234");
        Link first = service.create(FIRST);
        service.create(SECOND);
        Link loaded = service.find("Case1234").orElseThrow();
        assertThat(loaded.getCreatedAt()).isNotNull().isEqualTo(first.getCreatedAt());
        assertThat(loaded.getDestinationUrl()).isEqualTo(FIRST);
        assertThat(service.find("case1234").orElseThrow().getDestinationUrl()).isEqualTo(SECOND);
    }

    @Test
    void databaseRejectsDuplicatesAndInvalidRows() {
        String insert = "INSERT INTO links (code, destination_url) VALUES (?, ?)";
        jdbc.update(insert, "Unique01", FIRST);
        assertThatThrownBy(() -> jdbc.update(insert, "Unique01", SECOND)).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "Short", FIRST)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "Invalid!", FIRST)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "Unique02", null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "Unique03", "x".repeat(2049)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void retriesOnlyCollisionsAndKeepsTheOriginal() {
        codes.use("Retry001", "Retry001", "Retry002");
        service.create(FIRST);
        assertThat(service.create(SECOND).getCode()).isEqualTo("Retry002");
        assertThat(service.find("Retry001").orElseThrow().getDestinationUrl()).isEqualTo(FIRST);
    }

    @Test
    void stopsAfterFiveConflicts() {
        codes.use("Full0001");
        service.create(FIRST);
        codes.use("Full0001", "Full0001", "Full0001", "Full0001", "Full0001", "Free0001");
        assertThatThrownBy(() -> service.create(SECOND)).isInstanceOf(CodeAllocationException.class);
        assertThat(service.create(SECOND).getCode()).isEqualTo("Free0001");
        assertThat(service.find("Full0001").orElseThrow().getDestinationUrl()).isEqualTo(FIRST);
    }

    @Test
    void unrelatedConstraintFailuresPropagateWithoutRetry() {
        codes.use("bad!", "Free0002");
        assertThatThrownBy(() -> service.create(FIRST)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(service.create(SECOND).getCode()).isEqualTo("Free0002");
    }

    @Test
    void concurrentTransactionsCannotOverwriteEachOther() throws Exception {
        codes.use("Race0001", "Race0001", "Race0002");
        CountDownLatch ready = new CountDownLatch(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> createTogether(ready, FIRST));
            var b = executor.submit(() -> createTogether(ready, SECOND));
            String codeA = a.get(15, TimeUnit.SECONDS).getCode();
            String codeB = b.get(15, TimeUnit.SECONDS).getCode();
            assertThat(java.util.List.of(codeA, codeB)).containsExactlyInAnyOrder("Race0001", "Race0002");
            assertThat(service.find(codeA).orElseThrow().getDestinationUrl()).isEqualTo(FIRST);
            assertThat(service.find(codeB).orElseThrow().getDestinationUrl()).isEqualTo(SECOND);
        }
    }

    private Link createTogether(CountDownLatch ready, String url) throws InterruptedException {
        ready.countDown();
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        return service.create(url);
    }
}
