package dev.pedro.triage;

import dev.pedro.triage.eval.Benchmark;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class IncidentLab {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("eval")) {
            Benchmark.run(args);
            return;
        }
        if (args.length > 0 && (args[0].equals("metrics") || args[0].equals("observe"))) {
            MetricsReplay.run(args);
            return;
        }
        if (args.length > 0 && (args[0].equals("partitions") || args[0].equals("observe-partitions"))) {
            PartitionReplay.run(args);
            return;
        }
        SpringApplication.run(IncidentLab.class, args);
    }

    @Bean
    TriageService triageService(@Value("${triage.engine:rules}") TriageService.Engine engine,
                                @Value("${triage.ollama-port:11434}") String port) {
        return TriageService.create(engine, port);
    }
}
