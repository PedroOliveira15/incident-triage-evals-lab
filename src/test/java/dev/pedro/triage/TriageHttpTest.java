package dev.pedro.triage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "triage.engine=RULES")
class TriageHttpTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort
    private int port;

    @Test
    void suggestsAnAllowlistedRunbookWithoutEchoingTheIncident() throws Exception {
        var response = post("{\"summary\":\"Partner returned HTTP 429 for every invoice.\"}");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("invoice");
        var json = JSON.readTree(response.body());
        assertThat(json.get("engine").asString()).isEqualTo("RULES");
        assertThat(json.get("runbook").asString()).isEqualTo("RATE_LIMIT");
        assertThat(json.get("category").asString()).isEqualTo("DEPENDENCY");
        assertThat(json.get("humanReviewRequired").asBoolean()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Unknown status.", "Both a deadlock and a gateway timeout were reported."})
    void abstainsOnMissingOrConflictingSignals(String summary) throws Exception {
        var response = post("{\"summary\":\"" + summary + "\"}");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("REVIEW", "NEEDS_CONTEXT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "null", "[]", "{}", "{\"summary\":null}", "{\"summary\":1}",
            "{\"summary\":\" \"}", "{\"summary\":\"a\\nb\"}", "{\"summary\":\"a\\u2028b\"}",
            "{\"summary\":\"a\\u2029b\"}",
            "{\"summary\":\"a\",\"summary\":\"b\"}", "{\"summary\":\"x\"} {}",
            "{\"summary\":\"x\",\"engine\":\"OLLAMA\"}"})
    void rejectsInvalidOrAmbiguousJson(String body) throws Exception {
        assertThat(post(body).statusCode()).isEqualTo(400);
    }

    @Test
    void limitsSummaryLengthAndRejectsInvalidUtf8() throws Exception {
        assertThat(post("{\"summary\":\"" + "a".repeat(600) + "\"}").statusCode()).isEqualTo(200);
        assertThat(post("{\"summary\":\"" + "a".repeat(601) + "\"}").statusCode()).isEqualTo(400);
        var bytes = "{\"summary\":\"?\"}".getBytes(StandardCharsets.UTF_8);
        bytes[12] = (byte) 0xff;
        assertThat(send(HttpRequest.BodyPublishers.ofByteArray(bytes), "application/json").statusCode())
                .isEqualTo(400);
    }

    @Test
    void capsBothFixedSizeAndChunkedBodies() throws Exception {
        var body = " ".repeat(4097);
        assertThat(post(body).statusCode()).isEqualTo(413);
        var stream = HttpRequest.BodyPublishers.ofInputStream(
                () -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        assertThat(send(stream, "application/json").statusCode()).isEqualTo(413);
    }

    @Test
    void rejectsNonJsonInput() throws Exception {
        assertThat(send(HttpRequest.BodyPublishers.ofString("deadlock"), "text/plain").statusCode())
                .isEqualTo(415);
    }

    private HttpResponse<String> post(String body) throws Exception {
        return send(HttpRequest.BodyPublishers.ofString(body), "application/json");
    }

    private HttpResponse<String> send(HttpRequest.BodyPublisher body, String mediaType) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/triage"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", mediaType)
                .POST(body)
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
