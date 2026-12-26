# From a Kafka incident to a human decision

[Português (Brasil)](README.pt-BR.md) · [Network worker](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/tree/119d87d65c4d476b6d837aa654c8e4f10277ac97) · [Scrapes](windows.json) · [Rules](rules.json) · [Qwen3](qwen3.json) · [Live observation](live-qwen3.json)

A reading can reach Kafka even when PostgreSQL fails to mark it as published. Does the operator have enough evidence to investigate a database lock? Here the answer is **no**. A dedicated confirmation failure counter changes even when the worker recovers before the next scrape. The policy passes that case to a person without asking a language model to guess the cause.

## What ran locally

On 26 Dec 2026 UTC, a real Kafka broker, a Kotlin worker, PostgreSQL and Prometheus ran on a private Docker network. The readings and HTTP faults were synthetic. The [collector](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/blob/119d87d65c4d476b6d837aa654c8e4f10277ac97/scripts/prometheus_windows.py) selected six overlapping windows from **12 distinct scrapes**. Each contains three observations of one worker.

| Window | Evidence in the saved capture | Final decision | Asked the model? |
| --- | --- | --- | --- |
| 1 · Quiet | Quarantine total 1 → 1 → 1, no new failures | `REVIEW` | No |
| 2 · SQL confirmation | Confirmation failures 0 → 0 → 1, pending rows already zero | `REVIEW` | No |
| 3 · Quarantine | Quarantine total 1 → 3 → 6 | `DEAD_LETTER` | Yes |
| 4 · Quiet again | Quarantine total 13 → 13 → 13 | `REVIEW` | No |
| 5 · Directory timeout | Client timeouts 0 → 0 → 2, all new HTTP failures are timeouts | `UPSTREAM_TIMEOUT` | Yes |
| 6 · Overlapping signals | Client timeouts 0 → 2 → 3 and quarantine 13 → 13 → 14 | `REVIEW` | No |

**Two calls, zero provider failures.** During the recorded replay, the two routed assessments took 16.209 s and 4.175 s with Qwen3, including client overhead and model loading on the first request. The same two paths took 4.626 ms and 0.731 ms with [keyword rules](rules.json). The other four decisions came from deterministic checks. Both engines agreed on the two eligible windows. This tiny, deliberately selected scenario demonstrates integration and abstention. It cannot establish an accuracy advantage or estimate production latency.

**Separate live observation.** In another local run, the [current window](live-window.json) showed 1 → 2 → 5 quarantines. The Java process checked its own clock, called Qwen3 once and suggested `DEAD_LETTER` in **5.124 s**. The [recorded response](live-qwen3.json) requires human review. Feeding this window to the live command later yields `STALE` with zero engine calls. The stored [verification test](../../src/test/java/dev/pedro/triage/PublishedMetricsTest.java) also checks the original input digest, including the Windows stdin line ending.

The local model was `qwen3:4b-instruct`, Q4_K_M, digest `0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0`. Ollama 0.40.25 ran with cloud features disabled and a four-CPU, 5 GiB limit. Spring AI used [the existing adapter](../../src/main/java/dev/pedro/triage/OllamaRouter.java) with a constrained JSON response and no tools. The [40-incident text benchmark](../evaluation.md) uses separate inputs and scoring.

## Decision boundary

```mermaid
flowchart LR
    W[Kafka worker] --> P[Prometheus]
    P --> C[Three aligned scrapes]
    C --> G[Time, health and counter checks]
    G -->|Insufficient evidence| H[Human review]
    G -->|One supported signal| E[Rules or Spring AI]
    E --> V[Check the proposed runbook]
    V --> H
```

1. **Input.** [Version 1](../../src/main/java/dev/pedro/triage/MetricsReplay.java) accepts a JSON object containing `version` and `windows`. Each window has `capturedAt` and exactly three `samples`. Each sample carries `at`, `up`, `snapshotUp`, `pending`, `oldestSeconds`, `directoryFailures`, `directoryTimeouts`, `quarantined` and `confirmationFailures`. Times are epoch seconds. Extra keys, coercions, duplicate fields and inputs above 32 KiB fail before inference. Replay allows one to twelve windows.
2. **Freshness.** [The policy](../../src/main/java/dev/pedro/triage/MetricTriage.java) checks intervals of four to six seconds, maximum sample age of ten seconds, scrape health, monotonic counters and consistent deltas. Live mode checks the host clock before assessment. Offline replay evaluates each window relative to its recorded capture time.
3. **Routing.** Only a new quarantine or a clear client timeout in the last interval is eligible. A timeout is a subset of directory failures. HTTP 503 alone, pending outbox rows, confirmation failures, resets and conflicting evidence defer. Pending outbox rows do not measure input consumer lag. A timeout and a quarantine may share one cause after retries are exhausted.
4. **Model call.** The adapter receives a fixed sentence about the observed symptom, its delta and elapsed seconds. No free-form logs, series labels, device IDs, message bodies or expected answers enter that sentence. The model suggests one entry from the catalog. Only a compatible answer can become a specific suggestion. A disagreement, invalid output or unavailable provider returns `REVIEW`. Provider failures yield a nonzero command exit. Every decision requires human review.

## Replay the evidence

With Git, JDK 21, Maven 3.9+ and PowerShell 7.4+, run these commands from a directory for your projects.

```sh
git clone https://github.com/PedroOliveira15/incident-triage-evals-lab.git
cd incident-triage-evals-lab
mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
pwsh -NoProfile -NonInteractive -File ./scripts/verify-metrics.ps1
```

Expect `6 windows | 2 engine calls | 4 guarded | human review required` and `target/metrics-rules.json`. With [Ollama running locally](../../README.md#4-compare-with-a-local-model), use the following commands to run the model.

```sh
ollama pull qwen3:4b-instruct
pwsh -NoProfile -NonInteractive -File ./scripts/verify-metrics.ps1 -Engine qwen3
```

The report goes to `target/metrics-qwen3.json`. To inspect any valid capture without the six-case assertions, run `java -jar target/triage-lab.jar metrics rules docs/telemetry/windows.json`. Only explicitly selected Qwen3 runs use a local model. A provider outage never substitutes a rules result.

## Capture a new incident

Install Docker with Linux containers and Compose. From the triage project after the previous build, run the following commands. Use the checkout command only in the new clone.

```sh
git clone https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab.git ../ecs-kafka-enrichment-lab
git -C ../ecs-kafka-enrichment-lab checkout --detach 119d87d65c4d476b6d837aa654c8e4f10277ac97
pwsh -NoProfile -NonInteractive -File ../ecs-kafka-enrichment-lab/scripts/verify.ps1 -Monitoring Check -TriageJar ./target/triage-lab.jar
pwsh -NoProfile -NonInteractive -File ./scripts/verify-metrics.ps1 -Capture ../ecs-kafka-enrichment-lab/target/triage-windows.json
```

During the exercise the collector sends one current window to `java -jar target/triage-lab.jar observe rules` over stdin. To use the local model, append `-TriageEngine qwen3` to the worker command and `-Engine qwen3` to the replay command. Inspect `target/observation-qwen3.json` in the worker folder. For interactive observations use [Explore mode](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/blob/119d87d65c4d476b6d837aa654c8e4f10277ac97/docs/telemetry.md#interactive-observation).

The [CI workflow](../../.github/workflows/ci.yml) checks the saved reports, runs the packaged rules engine, starts the pinned worker and verifies both live observation and replay on fresh Prometheus data. It exercises the Spring AI adapter with a local stub. The real Qwen3 measurements above were collected separately on the local machine. No AWS account, paid inference service or deployment is needed.
