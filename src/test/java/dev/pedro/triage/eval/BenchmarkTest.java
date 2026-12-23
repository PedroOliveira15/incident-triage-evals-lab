package dev.pedro.triage.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;

import dev.pedro.triage.Decision;
import dev.pedro.triage.Runbook;
import dev.pedro.triage.TriageService;
import dev.pedro.triage.eval.Scorecard.Observation;
import org.junit.jupiter.api.Test;

class BenchmarkTest {
    @Test
    void fixturesAreDistinctAndTheHoldoutIsBalanced() throws IOException {
        var dev = Benchmark.examples("dev");
        var holdout = Benchmark.examples("holdout");
        assertThat(dev).hasSize(10);
        assertThat(holdout).hasSize(40);
        var ids = new HashSet<String>();
        var texts = new HashSet<String>();
        for (var split : List.of(dev, holdout)) {
            for (var item : split) {
                assertThat(ids.add(item.id())).isTrue();
                assertThat(texts.add(item.summary())).isTrue();
                assertThat(item.summary()).isNotBlank().hasSizeLessThanOrEqualTo(600);
                assertThat(item.expected()).isNotNull();
            }
        }
        for (var label : Runbook.values()) {
            int expected = label == Runbook.REVIEW ? 8 : 4;
            assertThat(holdout.stream().filter(item -> item.expected() == label)).hasSize(expected);
        }
    }

    @Test
    void categoryMatchAndExactRunbookAreScoredSeparately() {
        var scores = Scorecard.from(List.of(
                example(Runbook.DB_POOL, Runbook.DB_LOCKS),
                example(Runbook.BAD_RELEASE, Runbook.BAD_RELEASE),
                example(Runbook.DEAD_LETTER, Runbook.DEAD_LETTER),
                example(Runbook.RATE_LIMIT, Runbook.RATE_LIMIT),
                example(Runbook.REVIEW, Runbook.REVIEW)));
        assertThat(scores.macroF1()).isEqualTo(1);
        assertThat(scores.exactRunbooks()).isEqualTo(3);
        assertThat(scores.wrongRunbooks()).isOne();
        assertThat(scores.abstainedOnActionable()).isZero();
        assertThat(scores.actionable()).isEqualTo(4);
        assertThat(scores.correctReviews()).isOne();
    }

    @Test
    void failuresCannotEarnAbstentionCreditOrDisappearFromDenominators() {
        var failure = new Decision(Runbook.REVIEW, Decision.Reason.MODEL_UNAVAILABLE);
        var scores = Scorecard.from(List.of(
                new Observation("outage", Runbook.REVIEW, failure, 1),
                example(Runbook.DB_LOCKS, Runbook.REVIEW),
                example(Runbook.BAD_RELEASE, Runbook.BAD_RELEASE),
                example(Runbook.DEAD_LETTER, Runbook.DEAD_LETTER),
                example(Runbook.RATE_LIMIT, Runbook.RATE_LIMIT)));
        assertThat(scores.macroF1()).isCloseTo(0.6, within(1e-9));
        assertThat(scores.correctReviews()).isZero();
        assertThat(scores.reviewCases()).isOne();
        assertThat(scores.abstainedOnActionable()).isOne();
        assertThat(scores.failedCalls()).isOne();
    }

    @Test
    void macroF1WeightsEachCategoryEquallyAndP95UsesNearestRank() {
        var samples = new ArrayList<>(Arrays.stream(Runbook.values())
                .map(book -> example(book, book)).toList());
        samples.add(example(Runbook.DB_POOL, Runbook.REVIEW));
        // Database F1 = 4/5 and review F1 = 2/3. The other three categories are perfect.
        assertThat(Scorecard.from(samples).macroF1()).isCloseTo((0.8 + 2.0 / 3 + 3) / 5, within(1e-9));

        var times = IntStream.rangeClosed(1, 20)
                .mapToObj(i -> new Observation("case-" + i, Runbook.DB_POOL,
                        new Decision(Runbook.DB_POOL, Decision.Reason.SUGGESTED), (21 - i) * 1000L))
                .toList();
        assertThat(Scorecard.from(times).p95Millis()).isEqualTo(19.0);
        assertThatThrownBy(() -> Scorecard.from(List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void publishedBaselineCanBeReproduced() throws IOException {
        var service = TriageService.create(TriageService.Engine.RULES, "irrelevant-in-rules-mode");
        var report = Benchmark.measure("holdout", service);
        assertThat(report.scores().failedCalls()).isZero();
        assertThat(report.scores().exactRunbooks()).isEqualTo(17);
        assertThat(report.scores().correctReviews()).isEqualTo(7);
        assertThat(report.scores().macroF1()).isCloseTo(0.636923, within(1e-6));
    }

    private Observation example(Runbook expected, Runbook actual) {
        var reason = actual == Runbook.REVIEW ? Decision.Reason.NEEDS_CONTEXT : Decision.Reason.SUGGESTED;
        return new Observation("fixture", expected, new Decision(actual, reason), 1);
    }
}
