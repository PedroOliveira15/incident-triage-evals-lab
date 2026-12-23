package dev.pedro.triage.eval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import dev.pedro.triage.Decision;
import dev.pedro.triage.Runbook;
import dev.pedro.triage.TriageService;
import dev.pedro.triage.TriageService.Engine;
import dev.pedro.triage.eval.Scorecard.Observation;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

public final class Benchmark {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Example(String id, String summary, Runbook expected) {}
    record Report(String split, String implementation, Scorecard scores, List<Observation> predictions) {}

    private Benchmark() {}

    public static void run(String[] args) throws IOException {
        boolean dev = args[args.length - 1].equals("--dev");
        int argumentCount = args.length - (dev ? 1 : 0);
        if (argumentCount > 2) {
            throw new IllegalArgumentException("Usage: eval [rules|qwen25|qwen3] [--dev]");
        }
        var engine = argumentCount == 2 ? Engine.valueOf(args[1].toUpperCase(Locale.ROOT)) : Engine.RULES;
        String split = dev ? "dev" : "holdout";
        var service = TriageService.create(engine, System.getenv("TRIAGE_OLLAMA_PORT"));
        Report report = measure(split, service);
        Path output = Path.of("target", split + "-" + engine.name().toLowerCase(Locale.ROOT) + ".json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n");
        System.out.println(service.engine().implementation() + " / " + split + " / " + report.scores());
        System.out.println("Predictions saved to " + output);
        if (report.scores().failedCalls() > 0) {
            throw new IllegalStateException("Provider failures detected. Inspect the report before comparing scores.");
        }
    }

    static List<Example> examples(String split) throws IOException {
        var resource = new ClassPathResource("eval/" + split + ".jsonl");
        return resource.getContentAsString(StandardCharsets.UTF_8).lines()
                .map(line -> JSON.readValue(line, Example.class))
                .toList();
    }

    static Report measure(String split, TriageService service) throws IOException {
        List<Observation> rows = new ArrayList<>();
        for (var example : examples(split)) {
            long start = System.nanoTime();
            var decision = service.assess(example.summary());
            long micros = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start);
            if (decision.reason() == Decision.Reason.MODEL_UNAVAILABLE) {
                throw new IllegalStateException("Evaluation stopped at " + example.id()
                        + ". Check local Ollama, TRIAGE_OLLAMA_PORT and 'ollama list' for "
                        + service.engine().implementation() + ". No new score was written.");
            }
            rows.add(new Observation(example.id(), example.expected(), decision, micros));
        }
        return new Report(split, service.engine().implementation(), Scorecard.from(rows), rows);
    }
}
