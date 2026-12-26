package dev.pedro.triage;

import static dev.pedro.triage.MetricTriage.Signal.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import dev.pedro.triage.MetricTriage.Result;
import dev.pedro.triage.MetricTriage.Sample;
import dev.pedro.triage.MetricTriage.Signal;
import dev.pedro.triage.MetricTriage.Window;
import org.junit.jupiter.api.Test;

class MetricTriageTest {
    private static final MetricTriage RULES = new MetricTriage(TriageService.create(TriageService.Engine.RULES, null));
    private static final MetricTriage NO_CALLS = withRouter(summary -> {
        throw new AssertionError("Unsafe or ambiguous telemetry reached the router");
    });
    private static final Sample FIRST = sample(100, 0, 0, 0, 0);
    private static final Sample MIDDLE = sample(105, 0, 0, 0, 0);
    private static final Sample LAST = sample(110, 0, 0, 0, 0);
    private static final Sample TIMEOUT = sample(110, 1, 1, 0, 0);
    private static final Sample PARKED = sample(110, 0, 0, 1, 0);

    @Test
    void acceptsOnlyThreeCompleteSamplesAndCopiesTheWindow() {
        var samples = new ArrayList<>(List.of(FIRST, MIDDLE, LAST));
        var window = new Window(110, samples);
        samples.set(2, TIMEOUT);
        defer(NO_SIGNAL, window);
        assertThatIllegalArgumentException().isThrownBy(() -> new Window(110, samples.subList(0, 2)));
        samples.set(1, null);
        assertThatIllegalArgumentException().isThrownBy(() -> new Window(110, samples));
        assertThatIllegalArgumentException().isThrownBy(() -> new Window(-1, window.samples()));
    }

    @Test
    void rejectsNonFiniteOutOfRangeAndInexactMetrics() {
        for (var age : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -0.1, Double.MAX_VALUE}) {
            assertThatIllegalArgumentException().isThrownBy(() -> pending(110, 1, age));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> sample(110, -1, 0, 0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(110, 0, 0, 0, 1L << 53));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(Long.MAX_VALUE, 0, 0, 0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> pending(110, 10_002, 1));
    }

    @Test
    void rejectsFutureDuplicateReversedAndGappedScrapesBeforeCallingTheEngine() {
        defer(INVALID_TIMING, new Window(109, List.of(FIRST, MIDDLE, TIMEOUT)));
        defer(INVALID_TIMING, window(FIRST, FIRST, TIMEOUT));
        defer(INVALID_TIMING, window(MIDDLE, FIRST, TIMEOUT));
        defer(INVALID_TIMING, window(FIRST, sample(103, 0, 0, 0, 0), TIMEOUT));
        defer(INVALID_TIMING, window(FIRST, sample(107, 0, 0, 0, 0), TIMEOUT));
        defer(STALE, new Window(121, List.of(FIRST, MIDDLE, TIMEOUT)));
        var edge = new Window(120, List.of(FIRST, sample(104, 0, 0, 0, 0), TIMEOUT));
        assertThat(RULES.assess(edge).runbook()).isEqualTo(Runbook.UPSTREAM_TIMEOUT);
    }

    @Test
    void defersOnAFailedScrapeOrStaleDatabaseSnapshotAnywhereInTheWindow() {
        defer(UNAVAILABLE, window(new Sample(100, false, true, 0, 0, 0, 0, 0, 0), MIDDLE, PARKED));
        defer(UNAVAILABLE, window(FIRST, new Sample(105, true, false, 0, 0, 0, 0, 0, 0), TIMEOUT));
    }

    @Test
    void detectsCounterResetsEvenIfTheCounterEndsHigherThanItStarted() {
        defer(COUNTER_RESET, window(sample(100, 1, 1, 0, 0), MIDDLE, sample(110, 3, 3, 0, 0)));
        defer(COUNTER_RESET, window(FIRST, sample(105, 0, 0, 2, 0), PARKED));
        defer(COUNTER_RESET, window(FIRST, sample(105, 0, 0, 0, 1), TIMEOUT));
        defer(COUNTER_RESET, window(FIRST, sample(105, 1, 1, 0, 0), sample(110, 2, 0, 0, 0)));
    }

    @Test
    void checksBothAbsoluteAndIntervalConsistency() {
        defer(INCONSISTENT, window(FIRST, MIDDLE, sample(110, 0, 1, 0, 0)));
        defer(INCONSISTENT, window(FIRST, sample(105, 2, 0, 0, 0), sample(110, 2, 1, 0, 0)));
        defer(INCONSISTENT, window(FIRST, pending(105, 0, 0.1), PARKED));
    }

    @Test
    void doesNotInferKafkaConsumerLagFromAnOutboxGauge() {
        defer(OUTBOX_PENDING, window(pending(100, 1, 0), pending(105, 3, 5), pending(110, 10_001, 10)));
        defer(RECOVERED, window(pending(100, 3, 4), pending(105, 1, 3), LAST));
    }

    @Test
    void noNewSignalsAndResolvedSignalsDoNotTriggerTheModel() {
        defer(NO_SIGNAL, window(sample(100, 8, 2, 7, 4), sample(105, 8, 2, 7, 4), sample(110, 8, 2, 7, 4)));
        defer(RECOVERED, window(FIRST, sample(105, 1, 1, 0, 0), TIMEOUT));
        defer(RECOVERED, window(FIRST, sample(105, 0, 0, 1, 0), PARKED));
    }

    @Test
    void leavesPublicationFailuresForReviewEvenIfTheWorkerDrainedTheOutbox() {
        defer(CONFIRMATION_FAILURE, window(FIRST, MIDDLE, new Sample(110, true, true, 1, 0.5, 0, 0, 0, 1)));
        defer(CONFIRMATION_FAILURE, window(FIRST, sample(105, 0, 0, 0, 1), sample(110, 0, 0, 1, 1)));
    }

    @Test
    void genericDirectoryFailuresAndCompetingSignalsDoNotImplyTimeouts() {
        defer(DIRECTORY_FAILURE, window(FIRST, MIDDLE, sample(110, 2, 0, 0, 0)));
        defer(CONFLICT, window(FIRST, MIDDLE, sample(110, 2, 1, 0, 0)));
        defer(CONFLICT, window(FIRST, MIDDLE, sample(110, 1, 1, 1, 0)));
        defer(CONFLICT, window(FIRST, MIDDLE, new Sample(110, true, true, 1, 2, 0, 0, 1, 0)));
    }

    @Test
    void currentTimeoutsAndQuarantinesRouteWithoutMistakingCountsForHttpStatusCodes() {
        for (int count : new int[]{1, 429, 504}) {
            var timedOut = RULES.assess(window(FIRST, MIDDLE, sample(110, count, count, 0, 0)));
            var parked = RULES.assess(window(FIRST, MIDDLE, sample(110, 0, 0, count, 0)));
            assertThat(timedOut).isEqualTo(suggest(DIRECTORY_TIMEOUT, Runbook.UPSTREAM_TIMEOUT));
            assertThat(parked).isEqualTo(suggest(QUARANTINE, Runbook.DEAD_LETTER));
        }
    }

    @Test
    void sendsOnlyTheLatestIntervalAndFixedFactsToTheSelectedRouter() {
        var prompt = new AtomicReference<String>();
        var engine = withRouter(text -> {
            prompt.set(text);
            return Decision.suggest(Runbook.DEAD_LETTER);
        });
        var result = engine.assess(window(FIRST, sample(106, 0, 0, 30, 0), sample(110, 0, 0, 32, 0)));
        assertThat(result).isEqualTo(suggest(QUARANTINE, Runbook.DEAD_LETTER));
        assertThat(prompt.get()).contains("4s", "+2_events").doesNotContain("32", "30", "DEAD_LETTER");
    }

    @Test
    void unsupportedSuggestionsArePreservedForInspectionButNeverReturnedAsTheRecommendation() {
        var engine = withRouter(text -> Decision.suggest(Runbook.DB_LOCKS));
        assertThat(engine.assess(window(FIRST, MIDDLE, TIMEOUT))).isEqualTo(
                new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, DISAGREEMENT, true, Runbook.DB_LOCKS, true));
    }

    @Test
    void preservesExplicitAbstentionAndModelFailuresWithoutFallingBackToRules() {
        for (var reason : List.of(Decision.Reason.NEEDS_CONTEXT, Decision.Reason.MODEL_UNAVAILABLE,
                Decision.Reason.BUSY, Decision.Reason.INVALID_MODEL_OUTPUT)) {
            var engine = withRouter(text -> Decision.review(reason));
            assertThat(engine.assess(window(FIRST, MIDDLE, TIMEOUT))).isEqualTo(
                    new Result(Runbook.REVIEW, reason, DIRECTORY_TIMEOUT, true, Runbook.REVIEW, true));
        }
    }

    private static Result suggest(Signal signal, Runbook runbook) {
        return new Result(runbook, Decision.Reason.SUGGESTED, signal, true, runbook, true);
    }

    private static MetricTriage withRouter(TriageService.Router router) {
        return new MetricTriage(new TriageService(TriageService.Engine.QWEN3, router));
    }

    private static void defer(Signal signal, Window window) {
        assertThat(NO_CALLS.assess(window)).isEqualTo(
                new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, signal, false, null, true));
    }

    private static Window window(Sample first, Sample middle, Sample last) {
        return new Window(110, List.of(first, middle, last));
    }

    private static Sample sample(long at, long failures, long timeouts, long parked, long confirmations) {
        return new Sample(at, true, true, 0, 0, failures, timeouts, parked, confirmations);
    }

    private static Sample pending(long at, long count, double age) {
        return new Sample(at, true, true, count, age, 0, 0, 0, 0);
    }
}
