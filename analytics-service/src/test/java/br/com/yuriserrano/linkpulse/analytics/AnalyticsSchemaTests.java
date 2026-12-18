package br.com.yuriserrano.linkpulse.analytics;

import java.util.UUID;

import jakarta.persistence.EntityManagerFactory;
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
class AnalyticsSchemaTests {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void flywayMigratesTheAnalyticsDatabaseAndHibernateValidatesIt(@Autowired EntityManagerFactory factory) {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("analytics");
        assertThat(jdbc.queryForObject("""
                SELECT script FROM flyway_schema_history WHERE version = '1' AND success
                """, String.class)).isEqualTo("V1__create_redirect_events.sql");
        assertThat(factory.getProperties()).containsEntry("hibernate.hbm2ddl.auto", "validate");
        assertThat(jdbc.queryForObject("""
                SELECT data_type FROM information_schema.columns
                WHERE table_name = 'redirect_events' AND column_name = 'occurred_at'
                """, String.class)).isEqualTo("timestamp with time zone");
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes WHERE indexname = 'redirect_events_code_occurred_at_idx'
                """, String.class)).contains("(code, occurred_at)");
    }

    @Test
    void databaseEnforcesIdentityCodeAndOccurrence() {
        UUID id = UUID.randomUUID();
        String insert = "INSERT INTO redirect_events VALUES (?, ?, CURRENT_TIMESTAMP)";
        jdbc.update(insert, id, "Schema01");
        assertThatThrownBy(() -> jdbc.update(insert, id, "Schema02")).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(insert, null, "Schema02")).isInstanceOf(DataIntegrityViolationException.class);
        for (String code : new String[]{null, "short", "invalid!", "123456789", "ábc12345"}) {
            assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), code))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThatThrownBy(() -> jdbc.update("INSERT INTO redirect_events VALUES (?, 'Schema03', NULL)", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
