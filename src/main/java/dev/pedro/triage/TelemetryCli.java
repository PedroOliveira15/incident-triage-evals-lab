package dev.pedro.triage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** Common byte limits, strict decoding and output handling for the two independent telemetry schemas. */
record TelemetryCli(String label, String replayCommand, String liveCommand, int version, int maxBytes) {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    interface Report {
        String implementation();
        int engineCalls();
        int failedCalls();
        List<?> predictions();
    }

    @FunctionalInterface
    interface Observation {
        Report observe(byte[] bytes, TriageService service, Clock clock);
    }

    void run(String[] args, Observation observation, BiFunction<byte[], TriageService, Report> replay)
            throws IOException {
        boolean live = args.length > 0 && liveCommand.equals(args[0]);
        if (args.length != (live ? 2 : 3) || (!live && !replayCommand.equals(args[0]))
                || !(args[1].equals("rules") || args[1].equals("qwen3"))) {
            throw new IllegalArgumentException("Use " + liveCommand + " <engine> on stdin or "
                    + replayCommand + " <engine> <file>.");
        }
        var engine = TriageService.Engine.valueOf(args[1].toUpperCase(Locale.ROOT));
        byte[] bytes;
        if (live) {
            bytes = System.in.readNBytes(maxBytes + 1);
        } else {
            var input = Path.of(args[2]);
            if (!Files.isRegularFile(input)) throw new IllegalArgumentException("Expected a local capture file.");
            try (var stream = Files.newInputStream(input)) {
                bytes = stream.readNBytes(maxBytes + 1);
            }
        }
        var service = TriageService.create(engine, System.getenv("TRIAGE_OLLAMA_PORT"));
        if (live) {
            // No file or network side effects beyond the optional local inference call.
            var report = observation.observe(bytes, service, Clock.systemUTC());
            System.out.println(JSON.writeValueAsString(report));
            if (report.failedCalls() > 0) throw new IllegalStateException("Live provider failure.");
            return;
        }
        var report = replay.apply(bytes, service);
        var output = Path.of("target", replayCommand + "-" + args[1] + ".json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        System.out.printf("%s replay | %s | windows=%d | engineCalls=%d | failedCalls=%d | %s%n",
                label, report.implementation(), report.predictions().size(), report.engineCalls(),
                report.failedCalls(), output);
        if (report.failedCalls() > 0) {
            throw new IllegalStateException("Provider failure. Inspect the report before using the results.");
        }
    }

    <T> T parse(byte[] bytes, Class<T> type) {
        if (bytes.length == 0 || bytes.length > maxBytes) throw invalid();
        try {
            T capture = JSON.readValue(bytes, type);
            if (capture != null) return capture;
        } catch (JacksonException | IllegalArgumentException failure) {
            // Parser exceptions may include arbitrary input. Do not echo the original body.
            throw invalid();
        }
        throw invalid();
    }

    IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid " + label.toLowerCase(Locale.ROOT)
                + " capture. Expected the bounded version " + version + " schema.");
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
