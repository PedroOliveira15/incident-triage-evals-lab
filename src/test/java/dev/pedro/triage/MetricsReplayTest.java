package dev.pedro.triage;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MetricsReplayTest {
    private final AtomicInteger calls = new AtomicInteger();
    private final TriageService engine = new TriageService(TriageService.Engine.QWEN3, summary -> {
        calls.incrementAndGet();
        return Decision.suggest(Runbook.DEAD_LETTER);
    });

    private static String sample(int at, int total) {
        return """
                {"at":%d,"up":true,"snapshotUp":true,"pending":0,"oldestSeconds":0.0,
                "directoryFailures":0,"directoryTimeouts":0,"quarantined":%d,"confirmationFailures":0}
                """.formatted(at, total).strip();
    }

    private static String window(int total) {
        return "{\"capturedAt\":12,\"samples\":[" + String.join(",",
                sample(2, 0), sample(7, 0), sample(12, total)) + "]}";
    }

    private static byte[] capture(String... windows) {
        return ("{\"version\":1,\"windows\":[" + String.join(",", windows) + "]}").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void keepsGuardedCasesSeparateFromEngineCalls() {
        var report = MetricsReplay.evaluate(capture(window(0), window(2)), engine);
        assertThat(report.engineCalls()).isOne();
        assertThat(calls.get()).isOne();
        assertThat(report.inputSha256()).hasSize(64);
        assertThat(report.predictions().getFirst().assessmentMicros()).isNull();
        assertThat(report.predictions().getLast().decision().engineRunbook()).isEqualTo(Runbook.DEAD_LETTER);
        assertThat(report.predictions()).allMatch(row -> row.decision().humanReviewRequired());
    }

    @Test
    void rejectsMissingExtraDuplicateAndCoercedFieldsBeforeAnyInference() {
        String ok = window(2);
        for (String malformed : new String[] {
                ok.replace("\"pending\":0,", ""),
                ok.replace("\"pending\":0", "\"pending\":null"),
                ok.replace("\"pending\":0", "\"pending\":0,\"pending\":1"),
                ok.replace("\"pending\":0", "\"pending\":0.4"),
                ok.replace("\"pending\":0", "\"pending\":\"1\""),
                ok.replace("\"up\":true", "\"up\":1"),
                ok.replace("\"up\":true", "\"up\":\"true\""),
                ok.replace("\"up\":true", "\"up\":true,\"note\":\"untrusted\""),
                ok.replace("\"quarantined\":2", "\"quarantined\":-1"),
                ok.replace("\"oldestSeconds\":0.0", "\"oldestSeconds\":1e400"),
                "null"
        }) {
            reject(capture(ok, malformed));
        }
        assertThat(calls.get()).isZero();
    }

    @Test
    void rejectsTrailingInputUnknownSchemaAndOversizedBatches() {
        String[] tooMany = new String[13];
        Arrays.fill(tooMany, window(1));
        reject(capture(tooMany));
        reject(capture());
        reject(new byte[32769]);
        reject(new byte[0]);
        var valid = new String(capture(window(1)), StandardCharsets.UTF_8);
        reject((valid + " {}").getBytes(StandardCharsets.UTF_8));
        reject(valid.replace("\"version\":1", "\"version\":2").getBytes(StandardCharsets.UTF_8));
        assertThat(calls.get()).isZero();
    }

    @Test
    void unavailableProviderIsReportedAsAFailure() {
        var unavailable = new TriageService(TriageService.Engine.QWEN3,
                summary -> Decision.review(Decision.Reason.MODEL_UNAVAILABLE));
        var report = MetricsReplay.evaluate(capture(window(2)), unavailable);
        assertThat(report.engineCalls()).isOne();
        assertThat(report.failedCalls()).isOne();
        assertThat(report.predictions().getFirst().decision().runbook()).isEqualTo(Runbook.REVIEW);
    }

    @Test
    void liveObservationUsesTheHostClockWhileReplayUsesTheOriginalCaptureClock() {
        var past = capture(window(2));
        var now = Clock.fixed(Instant.ofEpochSecond(1000), ZoneOffset.UTC);
        var old = MetricsReplay.observe(past, engine, now);
        assertThat(old.mode()).isEqualTo("LIVE");
        assertThat(old.predictions().getFirst().decision().signal()).isEqualTo(MetricTriage.Signal.STALE);
        assertThat(calls.get()).isZero();
        assertThat(MetricsReplay.evaluate(past, engine).engineCalls()).isOne();
        var fresh = MetricsReplay.observe(past, engine, Clock.fixed(Instant.ofEpochSecond(13), ZoneOffset.UTC));
        assertThat(fresh.predictions().getFirst().decision().runbook()).isEqualTo(Runbook.DEAD_LETTER);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void liveModeRejectsBatchesOrFutureCaptureTimesWithoutInference() {
        var clock = Clock.fixed(Instant.ofEpochSecond(3), ZoneOffset.UTC);
        assertThatThrownBy(() -> MetricsReplay.observe(capture(window(1), window(2)), engine, clock))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MetricsReplay.observe(capture(window(1)), engine, clock))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(calls.get()).isZero();
    }

    private void reject(byte[] body) {
        assertThatThrownBy(() -> MetricsReplay.evaluate(body, engine))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid metric capture. Expected the bounded version 1 schema.");
    }
}
