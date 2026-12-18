package br.com.yuriserrano.linkpulse.link;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class LinkApiTests {

    private static final String LINKS = "/api/v1/links";
    private static final String PUBLIC = "https://short.example/gateway";
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private final JsonMapper json = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @AfterAll
    static void closeClient() {
        HTTP.close();
    }

    @Test
    void createsAndRetrievesMetadataUsingOnlyConfiguredPublicBase() throws Exception {
        var created = post("""
                {"url":"https://github.com"}
                """);
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode body = json.readTree(created.body());
        String code = body.get("code").asString();
        assertThat(body.size()).isEqualTo(4);
        assertThat(code).matches("[a-zA-Z0-9]{8}");
        assertThat(body.get("url").asString()).isEqualTo("https://github.com");
        assertThat(body.get("shortUrl").asString()).isEqualTo(PUBLIC + "/r/" + code);
        assertThat(Instant.parse(body.get("createdAt").asString())).isAfter(Instant.EPOCH);
        assertThat(created.headers().firstValue("Location")).contains(PUBLIC + LINKS + "/" + code);

        var retrieved = get(LINKS + "/" + code);
        assertThat(retrieved.statusCode()).isEqualTo(200);
        assertThat(json.readTree(retrieved.body())).isEqualTo(body);
    }

    @Test
    void sameDestinationCanHaveIndependentCodes() throws Exception {
        String payload = "{\"url\":\"https://example.org/repeat\"}";
        String first = json.readTree(post(payload).body()).get("code").asString();
        String second = json.readTree(post(payload).body()).get("code").asString();
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void redirectsWithoutRewritingOrCachingTheDestination() throws Exception {
        String url = "https://EXAMPLE.org:8443/a/../b/%2f?q=first+value&q=x%26y#part%20one";
        var created = post("{\"url\":\"" + url + "\"}");
        String code = json.readTree(created.body()).get("code").asString();

        var response = get("/r/" + code);
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location")).contains(url);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.body()).isEmpty();
    }

    @Test
    void unknownCodeHasNoRedirectLocation() throws Exception {
        var response = get("/r/Unknown2");
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Location")).isEmpty();
    }

    @Test
    void unknownMetadataReturnsNotFound() throws Exception {
        assertThat(get(LINKS + "/Unknown1").statusCode()).isEqualTo(404);
    }

    @Test
    void rejectsUnsupportedDestination() throws Exception {
        assertThat(post("{\"url\":\"ftp://example.org\"}").statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> post(String body) throws IOException, InterruptedException {
        return HTTP.send(request(LINKS).header("Content-Type", "application/json")
                .header("Forwarded", "host=untrusted.example;proto=http")
                .header("X-Forwarded-Host", "untrusted.example")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HTTP.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
    }
}
