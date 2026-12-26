package dev.pedro.triage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Audit the two local measurement files without contacting an inference provider in CI. */
class PublishedMetricsTest {
    private static final Path CAPTURE = Path.of("docs", "telemetry");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void liveDecisionMatchesTheCapturedStdinAndAnOldCopyCannotTriggerAnotherCall() throws IOException {
        // Git stores LF. PowerShell sent a CRLF-terminated record to the JVM on Windows.
        var stdin = Files.readString(CAPTURE.resolve("live-window.json")).stripTrailing() + "\r\n";
        var bytes = stdin.getBytes(StandardCharsets.UTF_8);
        var report = JSON.readValue(Files.readAllBytes(CAPTURE.resolve("live-qwen3.json")), MetricsReplay.Report.class);
        var baseline = MetricsReplay.evaluate(bytes, TriageService.create(TriageService.Engine.RULES, null));
        assertThat(report.mode()).isEqualTo("LIVE");
        assertThat(report.inputSha256()).isEqualTo(baseline.inputSha256());
        assertThat(report.implementation()).isEqualTo(TriageService.Engine.QWEN3.implementation());
        assertThat(report.engineCalls()).isOne();
        assertThat(report.failedCalls()).isZero();
        assertThat(report.predictions()).hasSize(1);
        var row = report.predictions().getFirst();
        assertThat(row.decision()).isEqualTo(baseline.predictions().getFirst().decision());
        assertThat(row.decision().runbook()).isEqualTo(Runbook.DEAD_LETTER);
        assertThat(row.assessmentMicros()).isPositive();

        var counter = new AtomicInteger();
        var service = new TriageService(TriageService.Engine.QWEN3, summary -> {
            counter.incrementAndGet();
            return Decision.suggest(Runbook.DEAD_LETTER);
        });
        long last = JSON.readTree(bytes).at("/windows/0/samples/2/at").asLong();
        var later = Clock.fixed(Instant.ofEpochSecond(last + 11), ZoneOffset.UTC);
        var stale = MetricsReplay.observe(bytes, service, later);
        assertThat(stale.predictions().getFirst().decision().signal()).isEqualTo(MetricTriage.Signal.STALE);
        assertThat(counter.get()).isZero();
    }

    @Test
    void bothReportsUseTheSameCaptureAndSeparateEngineCallsFromHumanDeferrals() throws IOException {
        var bytes = Files.readAllBytes(CAPTURE.resolve("windows.json"));
        var baseline = MetricsReplay.evaluate(bytes, TriageService.create(TriageService.Engine.RULES, null));
        var expected = List.of(Runbook.REVIEW, Runbook.REVIEW, Runbook.DEAD_LETTER,
                Runbook.REVIEW, Runbook.UPSTREAM_TIMEOUT, Runbook.REVIEW);
        assertThat(baseline.predictions()).hasSize(expected.size());
        for (var engine : List.of(TriageService.Engine.RULES, TriageService.Engine.QWEN3)) {
            var name = engine == TriageService.Engine.RULES ? "rules.json" : "qwen3.json";
            var report = JSON.readValue(Files.readAllBytes(CAPTURE.resolve(name)), MetricsReplay.Report.class);
            assertThat(report.mode()).isEqualTo("CAPTURE_REPLAY");
            assertThat(report.implementation()).isEqualTo(engine.implementation());
            assertThat(report.inputSha256()).isEqualTo(baseline.inputSha256());
            assertThat(report.engineCalls()).isEqualTo(2);
            assertThat(report.failedCalls()).isZero();
            assertThat(report.predictions()).hasSize(expected.size());
            for (int i = 0; i < expected.size(); i++) {
                var row = report.predictions().get(i);
                assertThat(row.window()).isEqualTo(i + 1);
                assertThat(row.decision()).isEqualTo(baseline.predictions().get(i).decision());
                assertThat(row.decision().humanReviewRequired()).isTrue();
                assertThat(row.decision().runbook()).isEqualTo(expected.get(i));
                if (expected.get(i) == Runbook.REVIEW) {
                    assertThat(row.decision().engineRunbook()).isNull();
                    assertThat(row.assessmentMicros()).isNull();
                } else {
                    assertThat(row.decision().engineRunbook()).isEqualTo(expected.get(i));
                    assertThat(row.assessmentMicros()).isNotNegative();
                }
            }
        }
    }
}
