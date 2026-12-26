package dev.pedro.triage;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class PartitionReplayTest {
    private static final String STALL = """
            {"capturedAt":20,"samples":[
            {"at":10,"up":true,"end":[0,0,0,5],"committed":[0,0,0,5]},
            {"at":15,"up":true,"end":[2,3,4,7],"committed":[0,3,4,5]},
            {"at":20,"up":true,"end":[10,8,9,15],"committed":[0,8,9,5]}]}
            """.strip();
    private static final String UNKNOWN = STALL.replace("[2,3,4,7]", "[2,3,null,7]");
    private final AtomicInteger calls = new AtomicInteger();
    private final TriageService engine = new TriageService(TriageService.Engine.QWEN3, summary -> {
        calls.incrementAndGet();
        return Decision.suggest(Runbook.QUEUE_BACKLOG);
    });

    @Test
    void preservesWindowOrderAndCallsOnlyForValidatedStalls() {
        var input = capture(UNKNOWN, STALL);
        var report = PartitionReplay.evaluate(input, engine);
        assertThat(report.mode()).isEqualTo("CAPTURE_REPLAY");
        assertThat(report.inputSha256()).hasSize(64);
        assertThat(report.implementation()).isEqualTo("qwen3:4b-instruct");
        assertThat(report.predictions()).hasSize(2);
        assertThat(report.engineCalls()).isOne();
        assertThat(calls.get()).isOne();
        var skipped = report.predictions().getFirst();
        assertThat(skipped.window()).isOne();
        assertThat(skipped.assessmentMicros()).isNull();
        assertThat(skipped.decision().signal()).isEqualTo(PartitionTriage.Signal.UNAVAILABLE);
        var hit = report.predictions().getLast();
        assertThat(hit.window()).isEqualTo(2);
        assertThat(hit.assessmentMicros()).isNotNegative();
        assertThat(hit.decision().partitions()).containsExactly(0, 3);
        assertThat(report.predictions()).allMatch(p -> p.decision().humanReviewRequired());
    }

    @Test
    void validatesEveryWindowBeforeStartingInferenceAndNeverEchoesTheInput() {
        for (var bad : new String[]{
                STALL.replace("\"up\":true,", ""),
                STALL.replace("\"up\":true", "\"up\":null"),
                STALL.replace("\"up\":true", "\"up\":1"),
                STALL.replace("\"up\":true", "\"up\":\"true\""),
                STALL.replace("\"up\":true", "\"up\":true,\"up\":true"),
                STALL.replace("\"up\":true", "\"up\":true,\"label\":\"private\""),
                STALL.replace("\"capturedAt\":20", "\"capturedAt\":20.0"),
                STALL.replace("[2,3,4,7]", "[2,3,4,7,8]"),
                STALL.replace("[2,3,4,7]", "[2,3,4]"),
                STALL.replace("[2,3,4,7]", "[2,\"3\",4,7]"),
                STALL.replace("[2,3,4,7]", "[2,true,4,7]"),
                STALL.replace("[2,3,4,7]", "[2,3.0,4,7]"),
                STALL.replace("[2,3,4,7]", "[2,-1,4,7]"),
                STALL.replace("[2,3,4,7]", "[2,9007199254740992,4,7]"),
                STALL.replace("[2,3,4,7]", "null"),
                "null"}) {
            reject(capture(STALL, bad));
        }
        assertThat(calls.get()).isZero();
    }

    @Test
    void enforcesEnvelopeSizeTrailingInputAndVersionSeparation() {
        reject(capture());
        reject(capture(String.join(",", Collections.nCopies(65, UNKNOWN))));
        reject(new byte[65537]);
        reject(new byte[0]);
        var body = new String(capture(STALL), StandardCharsets.UTF_8);
        reject((body + " {}").getBytes(StandardCharsets.UTF_8));
        reject(body.replace("\"version\":2", "\"version\":1").getBytes(StandardCharsets.UTF_8));
        assertThatIllegalArgumentException().isThrownBy(() -> MetricsReplay.evaluate(capture(STALL), engine));
        assertThat(calls.get()).isZero();
        var full = capture(String.join(",", Collections.nCopies(64, UNKNOWN)));
        assertThat(PartitionReplay.evaluate(full, engine).predictions()).hasSize(64);
    }

    @Test
    void usesTheHostClockForOneLiveWindowAndTheCaptureClockOnlyForReplay() {
        var bytes = capture(STALL);
        var past = PartitionReplay.observe(bytes, engine, at(31));
        assertThat(past.mode()).isEqualTo("LIVE");
        assertThat(past.predictions().getFirst().decision().signal()).isEqualTo(PartitionTriage.Signal.STALE);
        var future = PartitionReplay.observe(bytes, engine, at(19));
        assertThat(future.predictions().getFirst().decision().signal())
                .isEqualTo(PartitionTriage.Signal.INVALID_TIMING);
        assertThatIllegalArgumentException().isThrownBy(
                () -> PartitionReplay.observe(capture(STALL, STALL), engine, at(20)));
        assertThat(calls.get()).isZero();
        assertThat(PartitionReplay.observe(bytes, engine, at(30)).engineCalls()).isOne();
        assertThat(PartitionReplay.evaluate(bytes, engine).engineCalls()).isOne();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void providerFailureCountsAsAFailedCallAndPreservesTheAffectedPartitions() {
        var service = new TriageService(TriageService.Engine.QWEN3,
                summary -> Decision.review(Decision.Reason.MODEL_UNAVAILABLE));
        var report = PartitionReplay.evaluate(capture(STALL), service);
        assertThat(report.failedCalls()).isOne();
        var decision = report.predictions().getFirst().decision();
        assertThat(decision.partitions()).containsExactly(0, 3);
        assertThat(decision.runbook()).isEqualTo(Runbook.REVIEW);
    }

    private static Clock at(long seconds) {
        return Clock.fixed(Instant.ofEpochSecond(seconds), ZoneOffset.UTC);
    }

    private static byte[] capture(String... windows) {
        return ("{\"version\":2,\"windows\":[" + String.join(",", windows) + "]}").getBytes(StandardCharsets.UTF_8);
    }

    private void reject(byte[] bytes) {
        assertThatIllegalArgumentException().isThrownBy(() -> PartitionReplay.evaluate(bytes, engine))
                .withMessage("Invalid partition capture. Expected the bounded version 2 schema.");
    }
}
