package dev.pedro.triage;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Version 2 receives bounded input offsets only. It cannot use worker outbox data to diagnose lag. */
final class PartitionReplay {
    private static final TelemetryCli CLI = new TelemetryCli("Partition", "partitions", "observe-partitions",
            2, 64 * 1024);

    record Capture(int version, List<PartitionTriage.Window> windows) {
        Capture {
            if (version != 2 || windows == null || windows.isEmpty() || windows.size() > 64
                    || windows.stream().anyMatch(Objects::isNull)) {
                throw CLI.invalid();
            }
            windows = List.copyOf(windows);
        }
    }

    record Prediction(int window, PartitionTriage.Result decision, Long assessmentMicros) {}
    record Report(String mode, String implementation, String inputSha256, int engineCalls, int failedCalls,
                  List<Prediction> predictions) implements TelemetryCli.Report {}

    private PartitionReplay() {}

    static void run(String[] args) throws IOException {
        CLI.run(args, PartitionReplay::observe, PartitionReplay::evaluate);
    }

    static Report observe(byte[] bytes, TriageService service, Clock clock) {
        var capture = CLI.parse(bytes, Capture.class);
        if (capture.windows().size() != 1) throw CLI.invalid();
        var policy = new PartitionTriage(service);
        return classify(capture, service, "LIVE", bytes, window -> policy.assess(window, clock));
    }

    static Report evaluate(byte[] bytes, TriageService service) {
        var capture = CLI.parse(bytes, Capture.class);
        return classify(capture, service, "CAPTURE_REPLAY", bytes, new PartitionTriage(service)::assess);
    }

    private static Report classify(Capture capture, TriageService service, String mode, byte[] bytes,
                                   Function<PartitionTriage.Window, PartitionTriage.Result> assess) {
        var results = new ArrayList<Prediction>();
        int calls = 0;
        int failures = 0;
        for (var window : capture.windows()) {
            long start = System.nanoTime();
            var decision = assess.apply(window);
            long elapsed = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start);
            if (decision.routed()) calls++;
            if (new Decision(decision.runbook(), decision.reason()).failed()) failures++;
            results.add(new Prediction(results.size() + 1, decision, decision.routed() ? elapsed : null));
        }
        return new Report(mode, service.engine().implementation(), TelemetryCli.digest(bytes),
                calls, failures, List.copyOf(results));
    }
}
