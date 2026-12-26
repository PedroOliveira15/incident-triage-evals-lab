package dev.pedro.triage;

import java.util.List;
import java.util.Objects;

/** A read-only routing policy for three consecutive scrapes of a single enrichment worker. */
public final class MetricTriage {
    private static final long MAX_SECONDS = 253_402_300_799L;
    private static final long MAX_EXACT_COUNTER = (1L << 53) - 1;
    private static final long MAX_PENDING = 10_001; // The worker caps its backlog query here.
    private static final long MAX_AGE_SECONDS = 10;

    public record Sample(long at, boolean up, boolean snapshotUp, long pending, double oldestSeconds,
                         long directoryFailures, long directoryTimeouts, long quarantined,
                         long confirmationFailures) {
        public Sample {
            if (at < 0 || at > MAX_SECONDS || pending < 0 || pending > MAX_PENDING
                    || !Double.isFinite(oldestSeconds) || oldestSeconds < 0 || oldestSeconds > MAX_SECONDS
                    || !counter(directoryFailures) || !counter(directoryTimeouts)
                    || !counter(quarantined) || !counter(confirmationFailures)) {
                throw new IllegalArgumentException("Metric sample outside its supported range.");
            }
        }

        private static boolean counter(long value) {
            return value >= 0 && value <= MAX_EXACT_COUNTER;
        }

        private boolean resetSince(Sample before) {
            return directoryFailures < before.directoryFailures || directoryTimeouts < before.directoryTimeouts
                    || quarantined < before.quarantined || confirmationFailures < before.confirmationFailures;
        }

        private boolean inconsistent() {
            return directoryTimeouts > directoryFailures || (pending == 0 && oldestSeconds > 0);
        }
    }

    /** Epoch seconds at capture time also anchor an offline replay of historical scrapes. */
    public record Window(long capturedAt, List<Sample> samples) {
        public Window {
            if (capturedAt < 0 || capturedAt > MAX_SECONDS || samples == null || samples.size() != 3
                    || samples.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("Expected a capture time and three complete metric samples.");
            }
            samples = List.copyOf(samples);
        }
    }

    public enum Signal {
        INVALID_TIMING, STALE, UNAVAILABLE, COUNTER_RESET, INCONSISTENT, CONFIRMATION_FAILURE,
        CONFLICT, RECOVERED, NO_SIGNAL, OUTBOX_PENDING, DIRECTORY_FAILURE, DIRECTORY_TIMEOUT,
        QUARANTINE, DISAGREEMENT
    }

    /** A null engineRunbook means the input checks stopped routing before the engine was called. */
    public record Result(Runbook runbook, Decision.Reason reason, Signal signal, boolean routed,
                         Runbook engineRunbook, boolean humanReviewRequired) {
        public Result {
            if (!humanReviewRequired || routed != (engineRunbook != null)) {
                throw new IllegalArgumentException("Metric recommendations always require human review.");
            }
        }
    }

    private final TriageService service;

    public MetricTriage(TriageService service) {
        this.service = Objects.requireNonNull(service);
    }

    public Result assess(Window window) {
        var samples = window.samples();
        var first = samples.getFirst();
        var middle = samples.get(1);
        var last = samples.getLast();
        long age = window.capturedAt() - last.at();
        if (age < 0 || !consecutive(first, middle) || !consecutive(middle, last)) {
            return defer(Signal.INVALID_TIMING);
        }
        if (age > MAX_AGE_SECONDS) return defer(Signal.STALE);
        if (samples.stream().anyMatch(s -> !s.up() || !s.snapshotUp())) return defer(Signal.UNAVAILABLE);
        if (middle.resetSince(first) || last.resetSince(middle)) return defer(Signal.COUNTER_RESET);
        if (samples.stream().anyMatch(Sample::inconsistent)
                || invalidTimeoutDelta(first, middle) || invalidTimeoutDelta(middle, last)) {
            return defer(Signal.INCONSISTENT);
        }

        // A PostgreSQL confirmation error after Kafka acknowledgment has no matching runbook.
        if (last.confirmationFailures() > first.confirmationFailures()) {
            return defer(Signal.CONFIRMATION_FAILURE);
        }
        long errors = last.directoryFailures() - first.directoryFailures();
        long timeouts = last.directoryTimeouts() - first.directoryTimeouts();
        long parked = last.quarantined() - first.quarantined();
        if (last.pending() > 0) {
            // Pending output is not evidence of input consumer lag.
            return defer(errors > 0 || parked > 0 ? Signal.CONFLICT : Signal.OUTBOX_PENDING);
        }
        if ((errors > 0 && parked > 0) || (timeouts > 0 && timeouts != errors)) {
            return defer(Signal.CONFLICT);
        }

        // Only changes since the penultimate scrape are current. Never route on lifetime totals.
        long recentQuarantines = last.quarantined() - middle.quarantined();
        long recentTimeouts = last.directoryTimeouts() - middle.directoryTimeouts();
        long seconds = last.at() - middle.at();
        if (recentQuarantines > 0) {
            return consult(Signal.QUARANTINE, Runbook.DEAD_LETTER,
                    "The worker quarantined network readings. The number of dead-letter pointers sent"
                            + " over the last " + seconds + "s increased by +" + recentQuarantines + "_events.");
        }
        if (recentTimeouts > 0) {
            return consult(Signal.DIRECTORY_TIMEOUT, Runbook.UPSTREAM_TIMEOUT,
                    "Device directory HTTP calls exceeded their connection or request deadline."
                            + " Upstream timeout counter change over the last " + seconds + "s was +"
                            + recentTimeouts + "_events.");
        }
        if (last.directoryFailures() > middle.directoryFailures()) return defer(Signal.DIRECTORY_FAILURE);
        boolean earlierActivity = first.pending() > 0 || middle.pending() > 0 || errors > 0 || parked > 0;
        return defer(earlierActivity ? Signal.RECOVERED : Signal.NO_SIGNAL);
    }

    private static boolean consecutive(Sample before, Sample after) {
        long gap = after.at() - before.at();
        return gap >= 4 && gap <= 6;
    }

    private static boolean invalidTimeoutDelta(Sample before, Sample after) {
        // The timeout counter is a subset of all device directory failures.
        return after.directoryTimeouts() - before.directoryTimeouts()
                > after.directoryFailures() - before.directoryFailures();
    }

    private static Result defer(Signal signal) {
        return new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, signal, false, null, true);
    }

    private Result consult(Signal signal, Runbook supported, String summary) {
        var answer = service.assess(summary);
        if (answer.runbook() == Runbook.REVIEW || answer.failed()) {
            return new Result(Runbook.REVIEW, answer.reason(), signal, true, answer.runbook(), true);
        }
        if (answer.runbook() != supported || answer.reason() != Decision.Reason.SUGGESTED) {
            return new Result(Runbook.REVIEW, Decision.Reason.NEEDS_CONTEXT, Signal.DISAGREEMENT,
                    true, answer.runbook(), true);
        }
        return new Result(supported, answer.reason(), signal, true, answer.runbook(), true);
    }
}
