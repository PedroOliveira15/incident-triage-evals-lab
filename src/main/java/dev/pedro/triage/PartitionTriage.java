package dev.pedro.triage;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Read-only policy for the four input partitions of the local Kafka lab. */
public final class PartitionTriage {
    private static final int PARTITIONS = 4;
    private static final long MAX_EXACT_OFFSET = (1L << 53) - 1;
    private static final long MAX_SECONDS = 253_402_300_799L;
    private static final long MAX_AGE_SECONDS = 10;
    private static final long MIN_LAG = 10;
    private static final String SYMPTOM = "Kafka consumer lag is growing on active partitions. "
            + "New records keep arriving while committed offsets remain unchanged across three observations.";

    /** Position i always means partition i. A null offset means unknown, never zero. */
    public record Sample(long at, boolean up, List<Long> end, List<Long> committed) {
        public Sample {
            checkTimestamp(at);
            end = offsets(end);
            committed = offsets(committed);
        }

        private static List<Long> offsets(List<Long> values) {
            if (values == null || values.size() != PARTITIONS
                    || values.stream().anyMatch(v -> v != null && (v < 0 || v > MAX_EXACT_OFFSET))) {
                throw new IllegalArgumentException("Expected four exact, nonnegative offsets or null entries.");
            }
            // List.copyOf rejects explicit nulls.
            return Collections.unmodifiableList(new ArrayList<>(values));
        }

        private boolean unavailable() {
            return !up || end.contains(null) || committed.contains(null);
        }

        private boolean follows(Sample previous) {
            long gap = at - previous.at;
            return gap >= 4 && gap <= 6;
        }
    }

    public record Window(long capturedAt, List<Sample> samples) {
        public Window {
            checkTimestamp(capturedAt);
            if (samples == null || samples.size() != 3 || samples.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("Expected three partition samples.");
            }
            samples = List.copyOf(samples);
        }

        private Signal timing(long now) {
            var last = samples.getLast();
            if (capturedAt < last.at() || capturedAt > now + 1 || now < last.at()
                    || !samples.get(1).follows(samples.getFirst()) || !last.follows(samples.get(1))) {
                return Signal.INVALID_TIMING;
            }
            return now - last.at() > MAX_AGE_SECONDS ? Signal.STALE : null;
        }
    }

    public enum Signal {
        INVALID_TIMING, STALE, UNAVAILABLE, INCONSISTENT, OFFSET_REGRESSION,
        NO_SIGNAL, PARTITION_STALL, DISAGREEMENT
    }

    /** A detector hit is preserved even when the engine abstains or its recommendation is vetoed. */
    public record Result(Runbook runbook, Decision.Reason reason, Signal signal, List<Integer> partitions,
                         boolean routed, Runbook engineRunbook, boolean humanReviewRequired) {
        public Result {
            partitions = List.copyOf(partitions);
            if (!humanReviewRequired || routed != (engineRunbook != null) || routed == partitions.isEmpty()
                    || (runbook != Runbook.REVIEW && (runbook != Runbook.QUEUE_BACKLOG || runbook != engineRunbook
                    || signal != Signal.PARTITION_STALL || reason != Decision.Reason.SUGGESTED))) {
                throw new IllegalArgumentException("Partition suggestions must be supported and reviewed.");
            }
        }
    }

    private final TriageService service;

    public PartitionTriage(TriageService service) {
        this.service = Objects.requireNonNull(service);
    }

    /** Replay is anchored to each capture. Live checks use the host clock before and after inference. */
    public Result assess(Window window) {
        return assess(window, Clock.fixed(java.time.Instant.ofEpochSecond(window.capturedAt()), java.time.ZoneOffset.UTC));
    }

    public Result assess(Window window, Clock clock) {
        var timing = window.timing(clock.instant().getEpochSecond());
        if (timing != null) return defer(timing);
        if (window.samples().stream().anyMatch(Sample::unavailable)) return defer(Signal.UNAVAILABLE);

        var first = window.samples().getFirst();
        var middle = window.samples().get(1);
        var last = window.samples().getLast();
        var stalled = new ArrayList<Integer>();
        for (int p = 0; p < PARTITIONS; p++) {
            long e0 = first.end().get(p), e1 = middle.end().get(p), e2 = last.end().get(p);
            long c0 = first.committed().get(p), c1 = middle.committed().get(p), c2 = last.committed().get(p);
            // One inconsistent partition invalidates the entire snapshot, even after an earlier hit.
            if (e0 < c0 || e1 < c1 || e2 < c2) return defer(Signal.INCONSISTENT);
            if (e1 < e0 || e2 < e1 || c1 < c0 || c2 < c1) return defer(Signal.OFFSET_REGRESSION);
            if (e0 < e1 && e1 < e2 && c0 == c1 && c1 == c2 && e2 - c2 >= MIN_LAG) stalled.add(p);
        }
        if (stalled.isEmpty()) return defer(Signal.NO_SIGNAL);

        // The engine sees only a fixed symptom. One call per window, irrespective of partition count.
        var answer = service.assess(SYMPTOM);
        var signal = window.timing(clock.instant().getEpochSecond());
        if (signal != null) {
            var reason = answer.failed() ? answer.reason() : Decision.Reason.NEEDS_CONTEXT;
            return new Result(Runbook.REVIEW, reason, signal, stalled, true, answer.runbook(), true);
        }
        if (answer.runbook() == Runbook.REVIEW || answer.failed()) {
            return new Result(Runbook.REVIEW, answer.reason(), Signal.PARTITION_STALL,
                    stalled, true, answer.runbook(), true);
        }
        if (answer.runbook() != Runbook.QUEUE_BACKLOG || answer.reason() != Decision.Reason.SUGGESTED) {
            return new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, Signal.DISAGREEMENT,
                    stalled, true, answer.runbook(), true);
        }
        return new Result(Runbook.QUEUE_BACKLOG, answer.reason(), Signal.PARTITION_STALL,
                stalled, true, answer.runbook(), true);
    }

    private static Result defer(Signal signal) {
        return new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, signal, List.of(), false, null, true);
    }

    private static void checkTimestamp(long seconds) {
        if (seconds < 0 || seconds > MAX_SECONDS) throw new IllegalArgumentException("Invalid timestamp.");
    }
}
