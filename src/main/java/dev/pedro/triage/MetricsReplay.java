package dev.pedro.triage;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Classify one live window on stdin or replay a bounded file as of its recorded capture times. */
final class MetricsReplay {
    private static final TelemetryCli CLI = new TelemetryCli("Metric", "metrics", "observe", 1, 32 * 1024);

    record Capture(int version, List<MetricTriage.Window> windows) {
        Capture {
            if (version != 1 || windows == null || windows.isEmpty() || windows.size() > 12
                    || windows.stream().anyMatch(java.util.Objects::isNull)) {
                throw new IllegalArgumentException("Expected 1 to 12 version 1 windows.");
            }
            windows = List.copyOf(windows);
        }
    }

    record Prediction(int window, MetricTriage.Result decision, Long assessmentMicros) {}
    record Report(String mode, String implementation, String inputSha256, int engineCalls, int failedCalls,
                  List<Prediction> predictions) implements TelemetryCli.Report {}

    private MetricsReplay() {}

    static void run(String[] args) throws IOException {
        CLI.run(args, MetricsReplay::observe, MetricsReplay::evaluate);
    }

    static Report observe(byte[] bytes, TriageService service, Clock clock) {
        var capture = parse(bytes);
        if (capture.windows().size() != 1) throw CLI.invalid();
        var input = capture.windows().getFirst();
        long now = clock.instant().getEpochSecond();
        if (input.capturedAt() > now + 1 || input.capturedAt() < input.samples().getLast().at()) throw CLI.invalid();
        // A historical file cannot make itself fresh by claiming a different capture time.
        var current = new MetricTriage.Window(now, input.samples());
        return classify(List.of(current), service, "LIVE", bytes);
    }

    static Report evaluate(byte[] bytes, TriageService service) {
        return classify(parse(bytes).windows(), service, "CAPTURE_REPLAY", bytes);
    }

    private static Capture parse(byte[] bytes) {
        return CLI.parse(bytes, Capture.class);
    }

    private static Report classify(List<MetricTriage.Window> windows, TriageService service,
                                   String mode, byte[] bytes) {
        // The whole batch was validated before the first possible model call.
        var policy = new MetricTriage(service);
        var results = new ArrayList<Prediction>();
        int calls = 0;
        int failures = 0;
        for (var window : windows) {
            long start = System.nanoTime();
            var decision = policy.assess(window);
            long elapsed = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start);
            if (decision.routed()) calls++;
            if (new Decision(decision.runbook(), decision.reason()).failed()) failures++;
            results.add(new Prediction(results.size() + 1, decision, decision.routed() ? elapsed : null));
        }
        return new Report(mode, service.engine().implementation(), TelemetryCli.digest(bytes),
                calls, failures, List.copyOf(results));
    }
}
