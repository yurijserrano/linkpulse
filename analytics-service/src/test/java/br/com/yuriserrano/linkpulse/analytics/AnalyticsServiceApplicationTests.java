package br.com.yuriserrano.linkpulse.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class AnalyticsServiceApplicationTests {

    @Test
    void startsWebServer(@LocalServerPort int port) {
        assertThat(port).isPositive();
    }
}
