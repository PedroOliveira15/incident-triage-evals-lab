package dev.pedro.triage;

import static dev.pedro.triage.PartitionTriage.Signal.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import dev.pedro.triage.PartitionTriage.Result;
import dev.pedro.triage.PartitionTriage.Sample;
import dev.pedro.triage.PartitionTriage.Signal;
import dev.pedro.triage.PartitionTriage.Window;
import org.junit.jupiter.api.Test;

class PartitionTriageTest {
    private static final PartitionTriage RULES = new PartitionTriage(
            TriageService.create(TriageService.Engine.RULES, null));
    private static final PartitionTriage NO_CALLS = withRouter(text -> {
        throw new AssertionError("Untrustworthy or ambiguous data reached the engine");
    });
    private static final Sample FIRST = sample(100, 7, 7);
    private static final Sample MIDDLE = sample(105, 8, 7);
    private static final Sample LAST = sample(110, 17, 7);

    @Test
    void requiresTwoIncreasingIntervalsAFlatCommitAndAtLeastTenOutstandingOffsets() {
        var decision = RULES.assess(window(FIRST, MIDDLE, LAST));
        assertThat(decision).isEqualTo(new Result(Runbook.QUEUE_BACKLOG, Decision.Reason.SUGGESTED,
                PARTITION_STALL, List.of(0), true, Runbook.QUEUE_BACKLOG, true));
        defer(NO_SIGNAL, window(FIRST, MIDDLE, sample(110, 16, 7)));
        defer(NO_SIGNAL, window(FIRST, sample(105, 7, 7), LAST));
        defer(NO_SIGNAL, window(FIRST, sample(105, 17, 7), LAST));
        defer(NO_SIGNAL, window(FIRST, MIDDLE, sample(110, 9999, 8)));
        defer(NO_SIGNAL, window(FIRST, sample(105, 12, 8), sample(110, 9999, 8)));
        defer(NO_SIGNAL, window(sample(100, 500, 7), sample(105, 500, 7), sample(110, 500, 7)));
    }

    @Test
    void movingAndIdlePartitionsDoNotHideOrInheritAnotherPartitionsStall() {
        // P0 and P1 progress. P2 and P3 build a backlog at different rates.
        var input = window(
                new Sample(100, true, List.of(4L, 8L, 23L, 30L), List.of(3L, 6L, 22L, 30L)),
                new Sample(105, true, List.of(8L, 10L, 24L, 38L), List.of(4L, 9L, 22L, 30L)),
                new Sample(110, true, List.of(60L, 28L, 32L, 40L), List.of(8L, 9L, 22L, 30L)));
        var calls = new ArrayList<String>();
        var triage = withRouter(text -> {
            calls.add(text);
            return Decision.suggest(Runbook.QUEUE_BACKLOG);
        });
        assertThat(triage.assess(input).partitions()).containsExactly(2, 3);
        assertThat(calls).hasSize(1);
        var other = window(FIRST, MIDDLE, sample(110, 504, 7));
        assertThat(triage.assess(other).partitions()).containsExactly(0);
        assertThat(calls).hasSize(2);
        assertThat(calls.getFirst()).isEqualTo(calls.getLast()).contains("consumer lag")
                .doesNotContain("QUEUE_BACKLOG", "504", "23", "30");
        assertThat(RULES.assess(other).runbook()).isEqualTo(Runbook.QUEUE_BACKLOG);
    }

    @Test
    void anyMissingOffsetOrFailedScrapeVetoesTheWholeDecisionEvenAfterAValidHit() {
        var partial = Arrays.asList(8L, 0L, 0L, null);
        defer(UNAVAILABLE, window(FIRST, new Sample(105, true, partial, MIDDLE.committed()), LAST));
        defer(UNAVAILABLE, window(FIRST, new Sample(105, true, MIDDLE.end(), partial), LAST));
        defer(UNAVAILABLE, window(FIRST, MIDDLE, new Sample(110, false, LAST.end(), LAST.committed())));
    }

    @Test
    void detectsRegressionsInEitherIntervalAndInconsistencyInOtherPartitions() {
        defer(OFFSET_REGRESSION, window(sample(100, 11, 7), MIDDLE, LAST));
        defer(OFFSET_REGRESSION, window(FIRST, sample(105, 21, 7), LAST));
        defer(OFFSET_REGRESSION, window(FIRST, sample(105, 8, 6), LAST));
        defer(OFFSET_REGRESSION, window(FIRST, sample(105, 8, 8), LAST));
        defer(INCONSISTENT, window(FIRST, sample(105, 8, 9), LAST));
        var badLast = new Sample(110, true, LAST.end(), List.of(7L, 0L, 0L, 1L));
        defer(INCONSISTENT, window(FIRST, MIDDLE, badLast));
    }

    @Test
    void checksBothSamplingIntervalsAndAgeWithInclusiveBoundaries() {
        defer(INVALID_TIMING, new Window(109, List.of(FIRST, MIDDLE, LAST)));
        defer(INVALID_TIMING, window(MIDDLE, FIRST, LAST));
        defer(INVALID_TIMING, window(FIRST, FIRST, LAST));
        defer(INVALID_TIMING, window(FIRST, sample(103, 8, 7), LAST));
        defer(INVALID_TIMING, window(FIRST, MIDDLE, sample(112, 17, 7)));
        defer(STALE, new Window(121, List.of(FIRST, MIDDLE, LAST)));
        var edge = new Window(120, List.of(FIRST, sample(104, 8, 7), LAST));
        assertThat(RULES.assess(edge).signal()).isEqualTo(PARTITION_STALL);
        assertThat(RULES.assess(window(FIRST, sample(106, 8, 7), LAST)).signal()).isEqualTo(PARTITION_STALL);
    }

    @Test
    void keepsDetectorEvidenceWhileVetoingAnIncompatibleRecommendation() {
        var policy = withRouter(summary -> Decision.suggest(Runbook.DEAD_LETTER));
        assertThat(policy.assess(window(FIRST, MIDDLE, LAST))).isEqualTo(
                new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, DISAGREEMENT,
                        List.of(0), true, Runbook.DEAD_LETTER, true));
    }

    @Test
    void keepsEngineAbstentionOrFailureWithoutUsingAnotherEngine() {
        for (var reason : List.of(Decision.Reason.NEEDS_CONTEXT, Decision.Reason.MODEL_UNAVAILABLE,
                Decision.Reason.BUSY, Decision.Reason.INVALID_MODEL_OUTPUT)) {
            var policy = withRouter(summary -> Decision.review(reason));
            assertThat(policy.assess(window(FIRST, MIDDLE, LAST))).isEqualTo(
                    new Result(Runbook.REVIEW, reason, PARTITION_STALL, List.of(0), true, Runbook.REVIEW, true));
        }
    }

    @Test
    void discardsALiveRecommendationIfTheWindowAgesOutDuringInference() {
        var now = new AtomicReference<>(Instant.ofEpochSecond(110));
        var clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
            @Override public Instant instant() { return now.get(); }
        };
        var policy = withRouter(summary -> {
            now.set(Instant.ofEpochSecond(121));
            return Decision.suggest(Runbook.QUEUE_BACKLOG);
        });
        assertThat(policy.assess(window(FIRST, MIDDLE, LAST), clock)).isEqualTo(
                new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, STALE,
                        List.of(0), true, Runbook.QUEUE_BACKLOG, true));
    }

    @Test
    void validatesAndCopiesTheBoundedVectorsAndWindow() {
        var mutable = new ArrayList<>(MIDDLE.end());
        var samples = new ArrayList<>(List.of(FIRST, new Sample(105, true, mutable, MIDDLE.committed()), LAST));
        var input = new Window(110, samples);
        mutable.set(0, 0L);
        samples.clear();
        assertThat(RULES.assess(input).partitions()).containsExactly(0);
        assertThatIllegalArgumentException().isThrownBy(() -> new Sample(100, true, List.of(1L), FIRST.committed()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Window(100, List.of(FIRST, LAST)));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(0, 1L << 53, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(0, 8, -1));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(-1, 8, 1));
        long max = (1L << 53) - 1;
        assertThat(RULES.assess(window(sample(100, max - 10, max - 10),
                sample(105, max - 5, max - 10), sample(110, max, max - 10))).signal()).isEqualTo(PARTITION_STALL);
    }

    private static Sample sample(long at, long end, long committed) {
        return new Sample(at, true, List.of(end, 0L, 0L, 0L), List.of(committed, 0L, 0L, 0L));
    }

    private static Window window(Sample first, Sample middle, Sample last) {
        return new Window(last.at(), List.of(first, middle, last));
    }

    private static PartitionTriage withRouter(TriageService.Router router) {
        return new PartitionTriage(new TriageService(TriageService.Engine.QWEN3, router));
    }

    private static void defer(Signal signal, Window window) {
        assertThat(NO_CALLS.assess(window)).isEqualTo(
                new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, signal, List.of(), false, null, true));
    }
}
