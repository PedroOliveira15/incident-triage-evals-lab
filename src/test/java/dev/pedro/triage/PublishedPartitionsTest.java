package dev.pedro.triage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Keep the local model outside CI. Reproduce eligibility and hash every captured input. */
class PublishedPartitionsTest {
    private static final Path CAPTURE = Path.of("docs", "partitions");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TriageService RULES = TriageService.create(TriageService.Engine.RULES, null);

    @Test
    void bothEnginesUsedIdenticalOffsetsAndConsultedOnlyOnTheTwoOnsets() throws IOException {
        var input = Files.readAllBytes(CAPTURE.resolve("windows.json"));
        var actual = PartitionReplay.evaluate(input, RULES);
        var summary = JSON.readTree(Files.readAllBytes(CAPTURE.resolve("summary.json")));
        assertThat(actual.predictions()).hasSize(7);
        assertThat(actual.engineCalls()).isEqualTo(2);
        assertThat(summary.get("replayPartitions").size()).isEqualTo(7);
        for (var engine : List.of(TriageService.Engine.RULES, TriageService.Engine.QWEN3)) {
            var file = engine == TriageService.Engine.RULES ? "rules.json" : "qwen3.json";
            var report = read(file);
            assertThat(report.mode()).isEqualTo("CAPTURE_REPLAY");
            assertThat(report.implementation()).isEqualTo(engine.implementation());
            assertThat(report.inputSha256()).isEqualTo(actual.inputSha256());
            assertThat(report.predictions()).hasSize(7);
            assertThat(report.engineCalls()).isEqualTo(2);
            assertThat(report.failedCalls()).isZero();
            for (int i = 0; i < report.predictions().size(); i++) {
                boolean onset = i == 1 || i == 4;
                var row = report.predictions().get(i);
                var expected = actual.predictions().get(i).decision();
                assertThat(row.window()).isEqualTo(i + 1);
                assertThat(row.decision()).isEqualTo(expected);
                assertThat(expected.humanReviewRequired()).isTrue();
                assertThat(expected.routed()).isEqualTo(onset);
                assertThat(expected.runbook()).isEqualTo(onset ? Runbook.QUEUE_BACKLOG : Runbook.REVIEW);
                assertThat(expected.signal()).isEqualTo(onset ? PartitionTriage.Signal.PARTITION_STALL
                        : PartitionTriage.Signal.NO_SIGNAL);
                assertThat(JSON.writeValueAsString(expected.partitions())).isEqualTo(
                        summary.get("replayPartitions").get(i).toString());
                if (onset) {
                    assertThat(expected.partitions()).isNotEmpty();
                    assertThat(row.assessmentMicros()).isNotNegative();
                } else {
                    assertThat(expected.engineRunbook()).isNull();
                    assertThat(row.assessmentMicros()).isNull();
                }
            }
        }
    }

    @Test
    void liveObservationsRequireHumanReviewAndExpireBeforeAnotherEngineCall() throws IOException {
        var runs = JSON.readTree(Files.readAllBytes(CAPTURE.resolve("summary.json"))).get("runs");
        assertThat(runs.size()).isEqualTo(5);
        for (int pair = 1; pair <= 2; pair++) {
            var input = Files.readAllBytes(CAPTURE.resolve("live-" + pair + ".json"));
            var baseline = PartitionReplay.evaluate(input, RULES);
            var measured = read("live-" + pair + "-qwen3.json");
            assertThat(measured.inputSha256()).isEqualTo(baseline.inputSha256());
            assertThat(measured.mode()).isEqualTo("LIVE");
            assertThat(measured.implementation()).isEqualTo(TriageService.Engine.QWEN3.implementation());
            assertThat(measured.engineCalls()).isOne();
            assertThat(measured.failedCalls()).isZero();
            assertThat(measured.predictions()).hasSize(1);
            var row = measured.predictions().getFirst();
            assertThat(row.window()).isOne();
            assertThat(row.assessmentMicros()).isPositive();
            assertThat(row.decision().humanReviewRequired()).isTrue();
            assertThat(row.decision().partitions())
                    .isEqualTo(baseline.predictions().getFirst().decision().partitions()).isNotEmpty();
            var run = runs.get(2 * pair - 1);
            assertThat(run.get("mode").asString()).isEqualTo("crash");
            assertThat(run.get("lead").asString()).isEqualTo(pair == 1 ? "worker-a" : "worker-b");
            var live = run.get("live");
            assertThat(live.get("inputSha256").asString()).isEqualTo(measured.inputSha256());
            assertThat(live.get("engine").asString()).isEqualTo(measured.implementation());
            assertThat(live.get("assessmentMicros").asLong()).isEqualTo(row.assessmentMicros());
            assertThat(live.get("signal").asString()).isEqualTo(row.decision().signal().name());
            assertThat(live.get("runbook").asString()).isEqualTo(row.decision().runbook().name());
            assertThat(live.get("partitions")).isEqualTo(run.get("episode"));
            assertThat(live.get("partitions").toString()).isEqualTo(JSON.writeValueAsString(row.decision().partitions()));
            assertThat(row.decision().engineRunbook()).isEqualTo(Runbook.QUEUE_BACKLOG);
            if (row.decision().signal() == PartitionTriage.Signal.STALE) {
                assertThat(row.decision().runbook()).isEqualTo(Runbook.REVIEW);
            } else {
                assertThat(row.decision()).isEqualTo(baseline.predictions().getFirst().decision());
            }
            long last = JSON.readTree(input).at("/windows/0/samples/2/at").asLong();
            var later = Clock.fixed(Instant.ofEpochSecond(last + 11), ZoneOffset.UTC);
            var offline = new TriageService(TriageService.Engine.QWEN3, ignored -> {
                throw new AssertionError("Expired observations cannot call the engine");
            });
            var stale = PartitionReplay.observe(input, offline, later);
            assertThat(stale.engineCalls()).isZero();
            assertThat(stale.predictions().getFirst().decision().signal()).isEqualTo(PartitionTriage.Signal.STALE);
        }
    }

    private static PartitionReplay.Report read(String name) throws IOException {
        return JSON.readValue(Files.readAllBytes(CAPTURE.resolve(name)), PartitionReplay.Report.class);
    }
}
