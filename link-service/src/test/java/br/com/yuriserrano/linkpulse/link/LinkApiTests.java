package br.com.yuriserrano.linkpulse.link;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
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

    @Autowired
    private PostgresTestConfiguration.ScriptedCodes codes;

    @AfterEach
    void clearCodes() {
        codes.use();
    }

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
    void concurrentPostsResolveAForcedCollisionWithoutLosingEitherDestination() throws Exception {
        codes.use("Post0001", "Post0001", "Post0002");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> post("{\"url\":\"https://example.org/a\"}"));
            var second = executor.submit(() -> post("{\"url\":\"https://example.org/b\"}"));
            var a = first.get(15, TimeUnit.SECONDS);
            var b = second.get(15, TimeUnit.SECONDS);
            assertThat(a.statusCode()).isEqualTo(201);
            assertThat(b.statusCode()).isEqualTo(201);
            String codeA = json.readTree(a.body()).get("code").asString();
            String codeB = json.readTree(b.body()).get("code").asString();
            assertThat(List.of(codeA, codeB)).containsExactlyInAnyOrder("Post0001", "Post0002");
            assertThat(get("/r/" + codeA).headers().firstValue("Location")).contains("https://example.org/a");
            assertThat(get("/r/" + codeB).headers().firstValue("Location")).contains("https://example.org/b");
        }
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
        assertProblem(response, 404, "/r/Unknown2");
        assertThat(response.headers().firstValue("Location")).isEmpty();
    }

    @Test
    void metadataRequiresCanonicalCodeButAllowsQueryParameters() throws Exception {
        String code = json.readTree(post("{\"url\":\"https://example.org/path\"}").body()).get("code").asString();
        String path = LINKS + "/" + code;
        var response = get(path + "?source=a;b");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body()).get("code").asString()).isEqualTo(code);
        for (String invalid : List.of(path + ";x=1", path + "%3Bx=1", LINKS + "/bad!")) {
            assertProblem(get(invalid), 404, invalid);
        }
    }

    @Test
    void unknownMetadataReturnsNotFound() throws Exception {
        assertProblem(get(LINKS + "/Unknown1"), 404, LINKS + "/Unknown1");
    }

    @Test
    void rejectsUnsupportedDestination() throws Exception {
        assertProblem(post("{\"url\":\"ftp://example.org\"}"), 400, LINKS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{", "[]", "{}", "{\"url\":null}", "{\"url\":\" \"}",
            "{\"url\":[]}", "{\"url\":123}", "{\"url\":\"https://example.org\"} {}"})
    void rejectsMissingOrMalformedInput(String body) throws Exception {
        assertProblem(post(body), 400, LINKS);
    }

    @Test
    void invalidDestinationDoesNotLeakCredentials() throws Exception {
        var response = post("{\"url\":\"https://user:secret@example.org\"}");
        assertProblem(response, 400, LINKS);
        assertThat(response.body()).doesNotContain("secret", "user", "example.org");
    }

    @Test
    void returnsServiceUnavailableWhenAllCodesCollide() throws Exception {
        codes.use("Busy0001");
        var created = post("{\"url\":\"https://example.org/original\"}");
        assertThat(created.statusCode()).isEqualTo(201);
        codes.use("Busy0001", "Busy0001", "Busy0001", "Busy0001", "Busy0001");
        assertProblem(post("{\"url\":\"https://example.org/new\"}"), 503, LINKS);
        assertThat(get("/r/Busy0001").headers().firstValue("Location")).contains("https://example.org/original");
    }

    @Test
    void currentlyIgnoresUnknownPropertiesAlongsideAValidUrl() throws Exception {
        var response = post("{\"url\":\"https://example.org/known\",\"extra\":1}");
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(json.readTree(response.body()).get("url").asString()).isEqualTo("https://example.org/known");
    }

    @Test
    void unsupportedMethodPreservesAllowedMethods() throws Exception {
        String path = LINKS + "/Unknown1";
        var response = HTTP.send(request(path).DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertProblem(response, 405, path);
        assertThat(response.headers().firstValue("Allow")).contains("GET");
    }

    @Test
    void unacceptableMetadataFormatPreservesSupportedTypes() throws Exception {
        String code = json.readTree(post("{\"url\":\"https://example.org\"}").body()).get("code").asString();
        String path = LINKS + "/" + code;
        var request = request(path).header("Accept", "application/xml").GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertProblem(response, 406, path);
        assertThat(response.headers().firstValue("Accept").orElseThrow())
                .contains("application/json", "application/*+json");
        assertThat(json.readTree(response.body()).get("detail").asString()).isEqualTo("No acceptable response format.");
    }

    @Test
    void unsupportedMediaTypePreservesAcceptedTypes() throws Exception {
        var request = request(LINKS).header("Content-Type", "text/plain")
                .header("Accept", "application/problem+json")
                .POST(HttpRequest.BodyPublishers.ofString("private input")).build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertProblem(response, 415, LINKS);
        assertThat(response.headers().firstValue("Accept").orElseThrow())
                .contains("application/json", "application/*+json");
        assertThat(response.body()).doesNotContain("private input");
    }

    @Test
    void hidesInternalDatabaseErrors() throws Exception {
        codes.use("bad!");
        var response = post("{\"url\":\"https://example.org/private\"}");
        assertProblem(response, 500, LINKS);
        assertThat(response.body()).doesNotContain("links_code_format", "bad!", "example.org", "INSERT", "SQL");
    }

    private void assertProblem(HttpResponse<String> response, int status, String path) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        JsonNode body = json.readTree(response.body());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
        assertThat(body.get("type").asString()).isEqualTo("about:blank");
        assertThat(body.get("status").asInt()).isEqualTo(status);
        assertThat(body.get("title").asString()).isNotBlank();
        assertThat(body.get("detail").asString()).isNotBlank();
        assertThat(body.get("instance").asString()).isEqualTo(path);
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
