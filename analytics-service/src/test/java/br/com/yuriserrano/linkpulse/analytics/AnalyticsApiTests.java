package br.com.yuriserrano.linkpulse.analytics;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent;
import br.com.yuriserrano.linkpulse.analytics.domain.ShortCode;
import br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent.EventType.REDIRECT_REQUESTED;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
@Isolated("The failure test temporarily renames the table in the disposable test database")
class AnalyticsApiTests {

    private static final String PATH = "/api/v1/analytics/";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private AnalyticsService analytics;

    @AfterAll
    static void closeClient() {
        HTTP.close();
    }

    @Test
    void returnsTypedStatisticsForEventsRegisteredThroughTheService() throws Exception {
        var code = new ShortCode("a8F2kP7z");
        var latest = Instant.parse("2026-12-18T13:30:00.123456Z");
        var newer = new RedirectRequestEvent(new UUID(0, 40), code, REDIRECT_REQUESTED, latest);
        analytics.register(newer);
        analytics.register(new RedirectRequestEvent(new UUID(0, 41), code, REDIRECT_REQUESTED, latest.minusSeconds(1)));
        analytics.register(newer);

        JsonNode body = statistics(code.value());
        assertThat(body.get("totalRedirects").asLong()).isEqualTo(2);
        assertThat(body.get("lastRedirectAt").isString()).isTrue();
        assertThat(body.get("lastRedirectAt").asString()).isEqualTo(latest.toString());
    }

    @Test
    void validCodeWithNoEventsReturnsZeroAndExplicitNull() throws Exception {
        JsonNode body = statistics("Empty001");
        assertThat(body.get("totalRedirects").asLong()).isZero();
        assertThat(body.get("lastRedirectAt").isNull()).isTrue();
    }

    @Test
    void preservesCaseWhenLookingUpAndReturningCodes() throws Exception {
        var code = new ShortCode("Mixed001");
        analytics.register(new RedirectRequestEvent(new UUID(0, 42), code, REDIRECT_REQUESTED, Instant.EPOCH));
        assertThat(statistics("Mixed001").get("totalRedirects").asLong()).isOne();
        assertThat(statistics("mixed001").get("totalRedirects").asLong()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "123456789", "bad_code", "1234567%20", "%C3%A1bc12345",
            "a8F2kP7z;bad", "a8F2kP7z%3Bbad"})
    void invalidCodesReturnProblemDetails(String code) throws Exception {
        assertProblem(get(code), 400, code, "Use exactly eight ASCII letters or digits.");
    }

    @Test
    void databaseFailureDoesNotExposeSqlOrInternalDiagnostics(@Autowired JdbcTemplate jdbc) throws Exception {
        jdbc.execute("ALTER TABLE redirect_events RENAME TO unavailable_events");
        try {
            var response = get("Error001");
            assertProblem(response, 500, "Error001", "Unable to retrieve analytics.");
            assertThat(response.body()).doesNotContain("redirect_events", "SQL", "Exception", "jdbc:", "password");
        } finally {
            jdbc.execute("ALTER TABLE unavailable_events RENAME TO redirect_events");
        }
    }

    @Test
    void unacceptableStatisticsFormatPreservesSupportedTypes() throws Exception {
        var request = request("Format01").header("Accept", "application/xml").GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertProblem(response, 406, "Format01", "No acceptable response format.");
        assertThat(response.headers().firstValue("Accept").orElseThrow())
                .contains("application/json", "application/*+json");
    }

    @Test
    void analyticsResourceDoesNotAcceptEventSubmission() throws Exception {
        var request = request("Blocked1").POST(HttpRequest.BodyPublishers.noBody()).build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertProblem(response, 405, "Blocked1", "Method not supported for this resource.");
        assertThat(response.headers().firstValue("Allow")).contains("GET");
    }

    private JsonNode statistics(String code) throws Exception {
        var response = get(code);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
        JsonNode body = json.readTree(response.body());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("code", "totalRedirects", "lastRedirectAt");
        assertThat(body.get("code").isString()).isTrue();
        assertThat(body.get("code").asString()).isEqualTo(code);
        assertThat(body.get("totalRedirects").isIntegralNumber()).isTrue();
        return body;
    }

    private void assertProblem(HttpResponse<String> response, int status, String code, String detail) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        JsonNode body = json.readTree(response.body());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
        assertThat(body.get("type").asString()).isEqualTo("about:blank");
        assertThat(body.get("title").asString()).isEqualTo(switch (status) {
            case 400 -> "Bad Request";
            case 405 -> "Method Not Allowed";
            case 406 -> "Not Acceptable";
            case 500 -> "Internal Server Error";
            default -> throw new AssertionError("Unexpected status " + status);
        });
        assertThat(body.get("status").asInt()).isEqualTo(status);
        assertThat(body.get("detail").asString()).isEqualTo(detail);
        assertThat(body.get("instance").asString()).isEqualTo(PATH + code);
    }

    private HttpResponse<String> get(String code) throws IOException, InterruptedException {
        return HTTP.send(request(code).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String code) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH + code))
                .timeout(Duration.ofSeconds(10));
    }
}
