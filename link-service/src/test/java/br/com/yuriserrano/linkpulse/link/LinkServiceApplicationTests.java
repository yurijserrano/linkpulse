package br.com.yuriserrano.linkpulse.link;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LinkServiceApplicationTests {

    @Test
    void startsWebServer(@LocalServerPort int port) {
        assertThat(port).isPositive();
    }
}
