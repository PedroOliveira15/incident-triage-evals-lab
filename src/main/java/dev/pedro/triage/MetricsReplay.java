package dev.pedro.triage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** Classify one live window on stdin or replay a bounded file as of its recorded capture times. */
final class MetricsReplay {
    private static final int MAX_BYTES = 32 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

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
                  List<Prediction> predictions) {}

    private MetricsReplay() {}

    static void run(String[] args) throws IOException {
        boolean live = args[0].equals("observe");
        if (args.length != (live ? 2 : 3) || !(args[1].equals("rules") || args[1].equals("qwen3"))) {
            throw new IllegalArgumentException("Use observe <engine> on stdin or metrics <engine> <file>.");
        }
        var engine = TriageService.Engine.valueOf(args[1].toUpperCase(Locale.ROOT));
        byte[] bytes;
        if (live) {
            bytes = System.in.readNBytes(MAX_BYTES + 1);
        } else {
            var input = Path.of(args[2]);
            if (!Files.isRegularFile(input)) throw new IllegalArgumentException("Expected a local capture file.");
            try (var stream = Files.newInputStream(input)) {
                bytes = stream.readNBytes(MAX_BYTES + 1);
            }
        }
        var service = TriageService.create(engine, System.getenv("TRIAGE_OLLAMA_PORT"));
        var report = live ? observe(bytes, service, Clock.systemUTC()) : evaluate(bytes, service);
        if (live) {
            // No file or network side effects beyond the optional local inference call.
            System.out.println(JSON.writeValueAsString(report));
            if (report.failedCalls() > 0) throw new IllegalStateException("Live provider failure.");
            return;
        }
        var output = Path.of("target", "metrics-" + args[1] + ".json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        System.out.printf("Metric replay | %s | windows=%d | engineCalls=%d | failedCalls=%d | %s%n",
                report.implementation(), report.predictions().size(), report.engineCalls(), report.failedCalls(), output);
        if (report.failedCalls() > 0) {
            throw new IllegalStateException("Provider failure. Inspect the report before using the results.");
        }
    }

    static Report observe(byte[] bytes, TriageService service, Clock clock) {
        var capture = parse(bytes);
        if (capture.windows().size() != 1) throw invalid();
        var input = capture.windows().getFirst();
        long now = clock.instant().getEpochSecond();
        if (input.capturedAt() > now + 1 || input.capturedAt() < input.samples().getLast().at()) throw invalid();
        // A historical file cannot make itself fresh by claiming a different capture time.
        var current = new MetricTriage.Window(now, input.samples());
        return classify(List.of(current), service, "LIVE", bytes);
    }

    static Report evaluate(byte[] bytes, TriageService service) {
        return classify(parse(bytes).windows(), service, "CAPTURE_REPLAY", bytes);
    }

    private static Capture parse(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw invalid();
        Capture capture;
        try {
            capture = JSON.readValue(bytes, Capture.class);
        } catch (JacksonException | IllegalArgumentException failure) {
            // Parser exceptions may include arbitrary input. Do not echo the original body.
            throw invalid();
        }
        if (capture == null) throw invalid();
        return capture;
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
        return new Report(mode, service.engine().implementation(), digest(bytes),
                calls, failures, List.copyOf(results));
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid metric capture. Expected the bounded version 1 schema.");
    }
}
