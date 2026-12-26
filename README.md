# Incident Triage & Evals Lab

[![Incident Triage CI](https://github.com/PedroOliveira15/incident-triage-evals-lab/actions/workflows/ci.yml/badge.svg?branch=main&event=push)](https://github.com/PedroOliveira15/incident-triage-evals-lab/actions/workflows/ci.yml)

**When should an incident report go straight to a human?** This Java 21 and Spring Boot API recommends one of eight [operator runbooks](docs/runbooks.md) or returns `REVIEW`. The lab compares keyword rules with two local language models through Spring AI, using the same 40 synthetic incidents. The API suggests a checklist. It never runs a command or changes a system.

## Which Kafka partitions need attention?

**Two live incidents, one call each.** When a Kotlin worker exited during continuous traffic, an independent observer detected P0 and P1. The other exit affected P2 and P3. Java verified the offsets before Spring AI sent a fixed symptom to local Qwen3. Both suggestions were `QUEUE_BACKLOG`. The model saw no Kafka messages or partition numbers.

On [seven saved windows](docs/partitions/windows.json), Java bypassed inference for both controls, both recoveries and a three-second pause. Rules and Qwen3 agreed on the two eligible windows. The measured detection times belong to Prometheus. The engine only suggests a checklist.

[Read the partition study](docs/partitions/README.md) · [Guia em português](docs/partitions/README.pt-BR.md) · [Run the replay](#replay-the-partition-study) · [View the Kafka measurements](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/tree/main/docs/partitions)

## From Prometheus to a runbook

[Engineering notes and results](docs/telemetry/README.md) · [Passo a passo em português](docs/telemetry/README.pt-BR.md) · [Kotlin worker](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab) · [Recorded Qwen3 decisions](docs/telemetry/qwen3.json)

**Six windows, two model calls, four deferrals before inference.** A local Kafka worker exposed real Prometheus metrics during a synthetic incident. The policy sent an isolated quarantine increase and a directory timeout to Qwen3 through Spring AI. It deferred on quiet windows, a failed SQL confirmation and overlapping signals. The local rules reached the same decisions on this small exercise.

A separate [live observation](docs/telemetry/live-qwen3.json) checked the host clock and suggested `DEAD_LETTER` in **5.124 s**. The same observation expires after ten seconds. Every suggestion requires a person to review it. The worker keeps processing without waiting for the model.

## What the text benchmark shows

| Engine and predictions | Exact runbook | Correct deferral | Category macro-F1 | p95 latency |
| --- | ---: | ---: | ---: | ---: |
| [Keyword rules](docs/results/rules.json) | 17/32 | 7/8 | 0.637 | 0.334 ms |
| [Qwen2.5 1.5B](docs/results/qwen2.5-1.5b.json) | 16/32 | 0/8 | 0.431 | 3.00 s |
| [Qwen3 4B Instruct](docs/results/qwen3-4b.json) | 32/32 | 7/8 | 0.975 | 5.30 s |

Qwen3 matched all 32 specific runbooks. The rules deferred 15 of those cases but answered in a fraction of a millisecond at p95. The smaller model suggested a runbook for every case, including all eight that needed more context.

**One disagreement matters.** A [billing incident](src/main/resources/eval/holdout.jsonl#L15) reported both a gateway timeout and a database deadlock. Qwen3 chose `DB_LOCKS`. The rules returned `REVIEW`. Neither symptom had been isolated, so the operator still needed evidence to choose a direction.

These are local CPU measurements on a small synthetic dataset. See the [evaluation method, model versions and error analysis](docs/evaluation.md).

## 1. Get the project

Install a [JDK 21](https://adoptium.net/temurin/releases/?version=21) and [Maven 3.9+](https://maven.apache.org/install.html). The Maven tests and archived replay run without an API key, Docker or a model download. The live worker exercise uses Docker. The first build needs internet access for Maven dependencies.

**With Git**, open a terminal or PowerShell and run each line.

```sh
git clone https://github.com/PedroOliveira15/incident-triage-evals-lab.git
cd incident-triage-evals-lab
```

**With a ZIP**, [download the source](https://github.com/PedroOliveira15/incident-triage-evals-lab/archive/refs/heads/main.zip), extract it and open the `incident-triage-evals-lab-main` folder in a terminal.

## 2. Build and run the evaluation

Run these commands in the folder containing `pom.xml`. Check that both version commands report Java 21.

```sh
java -version
mvn -version
mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
java -jar target/triage-lab.jar eval
```

Expect **85 passing tests** and `BUILD SUCCESS`, then `cases=40`, `failedCalls=0` and `exactRunbooks=17`. Open `target/holdout-rules.json` to inspect each expected label, recommendation and latency. Use `eval --dev` for a quick run on ten development cases. The CLI exits after writing the report.

### Check the packaged JAR (optional)

The [GitHub Actions workflow](.github/workflows/ci.yml) runs on pushes and pull requests to `main`. You can also run it manually. The build fails if Maven finds no tests. After the build, use **PowerShell 7.4 or later** to repeat the package check.

```sh
pwsh -NoProfile -NonInteractive -File ./scripts/verify-package.ps1
```

The [script](scripts/verify-package.ps1) compares all 40 predictions and the scores with the [published rules baseline](docs/results/rules.json), excluding timings. It starts the API on a random loopback port and checks a rate limit, an ambiguous incident, and an input containing a synthetic email address. Each response must require human review.

Expect `PASS` for the baseline and the three HTTP checks. CI uses a local stub for the Spring AI adapter tests. It does not download or run Qwen. On `main`, the [workflow runs](https://github.com/PedroOliveira15/incident-triage-evals-lab/actions/workflows/ci.yml) retain the synthetic predictions and Maven test summaries for 14 days.

### Replay the partition study

After building, use PowerShell 7.4+ from the repository root. This command requires neither a model nor Docker.

```sh
pwsh -NoProfile -File ./scripts/verify-partitions.ps1
```

Expect `7 windows | 2 calls | human review required`. Open `target/partitions-rules.json`. The [walkthrough](docs/partitions/README.md) shows how to run Qwen3, send a fresh window and compare the saved results. For v1 worker counters, use the separate replay below.

### Replay a Prometheus capture

After the build, use PowerShell 7.4+ to replay the [saved windows](docs/telemetry/windows.json). This works without Docker or a model.

```sh
pwsh -NoProfile -NonInteractive -File ./scripts/verify-metrics.ps1
```

Expect `6 windows | 2 engine calls | 4 guarded | human review required`. Inspect `target/metrics-rules.json`. To run Qwen3, start Ollama, pull the model as described in section 4 and add `-Engine qwen3`. The [live walkthrough](docs/telemetry/README.md#capture-a-new-incident) starts the network worker, produces a new capture and runs a real-time observation.

CI also builds the pinned worker, checks the live input and replays its new Prometheus windows with rules. It checks the committed local Qwen3 evidence independently of the model adapter stub.

## 3. Try the HTTP API

Start the default rules engine in the first terminal. Wait for `Started IncidentLab`.

```sh
java -jar target/triage-lab.jar
```

In a second terminal, submit a synthetic incident. On **Windows PowerShell** run the following command.

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8086/api/triage -ContentType 'application/json' -Body '{"summary":"Partner returned HTTP 429."}'
```

On **macOS or Linux** use curl.

```sh
curl -fsS http://127.0.0.1:8086/api/triage \
  -H 'Content-Type: application/json' \
  -d '{"summary":"Partner returned HTTP 429."}'
```

The API returns HTTP 200 with the following fields. PowerShell displays them as properties.

```json
{
  "engine": "RULES",
  "category": "DEPENDENCY",
  "runbook": "RATE_LIMIT",
  "reason": "SUGGESTED",
  "humanReviewRequired": true
}
```

Replace the summary with `The customer reports an issue.` to get `REVIEW` and `NEEDS_CONTEXT`. Press **Ctrl+C** in the first terminal to stop the API.

## 4. Compare with a local model

This step is optional. Install [Ollama](https://ollama.com/download) and start the app, or run `ollama serve` in a separate terminal if the server is not already running. The lab connects to `127.0.0.1:11434` by default. Check the connection with `ollama list`.

Choose one of the following experiments. The development command warms up the model before the full run. CPU inference can take several minutes.

**Qwen3 4B Instruct** (about 2.5 GB)

```sh
ollama pull qwen3:4b-instruct
java -jar target/triage-lab.jar eval qwen3 --dev
java -jar target/triage-lab.jar eval qwen3
```

**Qwen2.5 1.5B** (about 1 GB)

```sh
ollama pull qwen2.5:1.5b
java -jar target/triage-lab.jar eval qwen25 --dev
java -jar target/triage-lab.jar eval qwen25
```

Compare `target/holdout-qwen3.json` or `target/holdout-qwen25.json` with the baseline. To try the same HTTP request with Spring AI, stop the previous API and run `java -jar target/triage-lab.jar --triage.engine=QWEN3` or use `QWEN25`. Stop the API with **Ctrl+C**. To free model memory, use `ollama stop qwen3:4b-instruct` or `ollama stop qwen2.5:1.5b` for the model you ran.

## Design and safety

```mermaid
flowchart LR
    Input[Incident summary] --> Checks[Size and input checks]
    Checks -->|Accepted| Router[Rules or local Spring AI]
    Router --> Policy[Validate runbook ID]
    Policy --> Result[Runbook or REVIEW]
    Checks -->|Guarded| Review[REVIEW]
    Result --> Operator[Human decision]
    Review --> Operator
```

- **Input.** The [HTTP boundary](src/main/java/dev/pedro/triage/TriageController.java) accepts one UTF-8 JSON field, `summary`. A single line may contain up to 600 UTF-16 code units. The body limit is 4 KiB, including chunked requests. Extra fields, duplicate keys and trailing JSON are rejected.
- **Privacy.** Use synthetic summaries. The [input guard](src/main/java/dev/pedro/triage/TriageService.java) defers recognized secrets, email patterns and common instruction overrides before model invocation. These checks are heuristic and can miss sensitive text. Reports store IDs, labels, reasons and timings.
- **Model boundary.** The [adapter](src/main/java/dev/pedro/triage/OllamaRouter.java) separates system instructions from incident data, requests a JSON schema and validates the result against the local catalog. The model has no execution tools. Inference accepts one in-flight call per process, with a two-second connection timeout, a 30-second read timeout and no automatic retry.
- **Evaluation.** Both the REST API and [benchmark](src/main/java/dev/pedro/triage/eval/Benchmark.java) use the same triage logic. Predictions use only the summary. The scorer reads the reference label separately. [PublishedResultsTest](src/test/java/dev/pedro/triage/eval/PublishedResultsTest.java) recomputes the metrics for all three saved reports and checks the case IDs and reference labels.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Maven uses a different JDK | Set `JAVA_HOME` to JDK 21, reopen the terminal and check `mvn -version`. |
| Port 8086 is busy | Add `--server.port=8087` to the API command and use 8087 in the request. |
| HTTP 400, 413 or 415 | Check the JSON shape, request size and `Content-Type: application/json`. |
| `MODEL_UNAVAILABLE` | Check `ollama list`, the exact model tag and the local port. Set `$env:TRIAGE_OLLAMA_PORT='11439'` in PowerShell or `export TRIAGE_OLLAMA_PORT=11439` in Bash if your instance uses that port. |
| `BUSY` or `INVALID_MODEL_OUTPUT` | Review the incident manually. Retry a busy request after the current inference finishes. An invalid answer failed the output contract. |

The API binds to loopback by default and is intended for a single local user. Public deployment would require authentication, transport security, access controls and operational monitoring.
