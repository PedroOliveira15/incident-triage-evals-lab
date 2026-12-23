package dev.pedro.triage.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import dev.pedro.triage.Decision;
import dev.pedro.triage.Runbook;
import dev.pedro.triage.TriageService;
import dev.pedro.triage.TriageService.Engine;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class PublishedResultsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @ParameterizedTest
    @CsvSource({"RULES,rules.json", "QWEN25,qwen2.5-1.5b.json", "QWEN3,qwen3-4b.json"})
    void publishedResultsMatchTheFixturesAndRescoreExactly(Engine engine, String file) throws IOException {
        var saved = Files.readString(Path.of("docs", "results", file));
        var report = JSON.readValue(saved, Benchmark.Report.class);
        var examples = Benchmark.examples("holdout");
        assertThat(report.split()).isEqualTo("holdout");
        assertThat(report.implementation()).isEqualTo(engine.implementation());
        assertThat(report.predictions()).hasSameSizeAs(examples);
        assertThat(report.scores().failedCalls()).isZero();
        assertThat(Scorecard.from(report.predictions())).isEqualTo(report.scores());

        var baseline = TriageService.create(Engine.RULES, null);
        for (int i = 0; i < examples.size(); i++) {
            var example = examples.get(i);
            var row = report.predictions().get(i);
            assertThat(row.id()).isEqualTo(example.id());
            assertThat(row.expected()).isEqualTo(example.expected());
            assertThat(row.micros()).isNotNegative();
            assertThat(row.decision().runbook()).isNotNull();
            assertThat(row.decision().reason()).isEqualTo(row.decision().runbook() == Runbook.REVIEW
                    ? Decision.Reason.NEEDS_CONTEXT : Decision.Reason.SUGGESTED);
            if (engine == Engine.RULES) {
                assertThat(row.decision()).isEqualTo(baseline.assess(example.summary()));
            }
        }
    }
}
