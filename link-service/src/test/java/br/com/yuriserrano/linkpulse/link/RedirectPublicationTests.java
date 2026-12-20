package br.com.yuriserrano.linkpulse.link;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import br.com.yuriserrano.linkpulse.link.messaging.RedirectPublisher;
import br.com.yuriserrano.linkpulse.link.messaging.RedirectTopology;
import br.com.yuriserrano.linkpulse.link.service.LinkService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
// Other HTTP tests can leave publications in flight, counters and messages in the cached context.
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
@Isolated("The return test temporarily unbinds the dedicated test queue")
class RedirectPublicationTests {

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private AmqpAdmin admin;

    @LocalServerPort
    private int port;

    @Test
    void onlySuccessfulGetPublishesPersistentJson(@Autowired LinkService links, @Autowired JsonMapper json) throws Exception {
        double before = count("submitted");
        var link = links.create("https://example.org/target");
        String path = "/r/" + link.getCode();
        try (var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            assertThat(status(client, "GET", "/api/v1/links/" + link.getCode())).isEqualTo(200);
            assertThat(status(client, "GET", "/r/NoSuch01")).isEqualTo(404);
            assertThat(status(client, "GET", path + ";bad")).isEqualTo(404);
            assertThat(status(client, "GET", path + "%3Bbad")).isEqualTo(404);
            assertThat(status(client, "GET", "/r/bad!")).isEqualTo(404);
            var head = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(5)).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
            var response = client.send(head, HttpResponse.BodyHandlers.ofByteArray());
            assertThat(response.statusCode()).isEqualTo(302);
            assertThat(response.headers().firstValue("Location")).contains(link.getDestinationUrl());
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(response.body()).isEmpty();
            assertThat(count("submitted")).isEqualTo(before);
            double routedBefore = count("routed");
            Instant start = Instant.now().minusMillis(1);
            assertThat(status(client, "GET", path)).isEqualTo(302);
            Instant end = Instant.now();
            assertThat(count("submitted")).isEqualTo(before + 1);
            var message = rabbit.receive(RedirectTopology.QUEUE, 8000);
            assertThat(message).isNotNull();
            var properties = message.getMessageProperties();
            var body = json.readTree(message.getBody());
            assertThat(body.get("code").asString()).isEqualTo(link.getCode());
            assertThat(body.get("eventType").asString()).isEqualTo("REDIRECT_REQUESTED");
            assertThat(body.size()).isEqualTo(4);
            assertThat(Instant.parse(body.get("occurredAt").asString())).isBetween(start, end);
            assertThat(UUID.fromString(properties.getMessageId()).toString()).isEqualTo(body.get("eventId").asString());
            assertThat(properties.getReceivedRoutingKey()).isEqualTo("redirect.requested.v1");
            assertThat(properties.getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            assertThat(properties.getContentType()).isEqualTo("application/json");
            assertThat(properties.getHeaders()).doesNotContainKey("__TypeId__");
            await().atMost(Duration.ofSeconds(5)).until(() -> count("routed") == routedBefore + 1);
        }
    }

    @Test
    void mandatoryReturnOverridesPositiveConfirm(@Autowired RedirectPublisher publisher) {
        var binding = new Binding(RedirectTopology.QUEUE, Binding.DestinationType.QUEUE,
                RedirectTopology.EXCHANGE, "redirect.requested.v1", null);
        double returned = count("unroutable");
        admin.removeBinding(binding);
        try {
            publisher.submit("NoRoute1");
            await().atMost(Duration.ofSeconds(5)).until(() -> count("unroutable") == returned + 1);
        } finally {
            admin.declareBinding(binding);
        }
    }

    private double count(String outcome) {
        return meters.counter("linkpulse.redirect.publication", "outcome", outcome).count();
    }

    private int status(HttpClient client, String method, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5)).method(method, HttpRequest.BodyPublishers.noBody()).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
