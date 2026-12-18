package br.com.yuriserrano.linkpulse.analytics;

import org.junit.jupiter.api.Test;
import br.com.yuriserrano.linkpulse.analytics.messaging.RedirectTopology;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class AnalyticsServiceApplicationTests {

    @Test
    void declaresBothQueuesIndependently(@Autowired AmqpAdmin admin) {
        assertThat(admin.getQueueInfo(RedirectTopology.QUEUE)).isNotNull();
        assertThat(admin.getQueueInfo(RedirectTopology.DEAD_QUEUE)).isNotNull();
    }

    @Test
    void startsWebServer(@LocalServerPort int port) {
        assertThat(port).isPositive();
    }
}
