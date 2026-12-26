# Kafka partition incidents with Spring AI

[Português (Brasil)](README.pt-BR.md) · [Kafka measurements](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/tree/84a377a8135ea6ec07c3b56ee39000baf279f660/docs/partitions) · [Offset policy](../../src/main/java/dev/pedro/triage/PartitionTriage.java) · [Runbook](../runbooks.md#queue_backlog-on-the-input-topic)

**The model receives a symptom only after Java has checked the offsets.** A local Kafka worker can stop while a second one keeps processing other partitions. A single group total hides which partitions are affected. In two measured incidents, local Qwen3 suggested the backlog checklist for human review. Rules reached the same decisions on the archived cases.

## Two live inputs

| Worker exit | Affected partitions | Prometheus identified both | Local Java assessment via Spring AI | Recommendation |
| --- | --- | ---: | ---: | --- |
| A | [P0, P1](live-1.json) | 10.367 s | [6.045 s](live-1-qwen3.json) | `QUEUE_BACKLOG` |
| B | [P2, P3](live-2.json) | 14.927 s | [7.306 s](live-2-qwen3.json) | `QUEUE_BACKLOG` |

The [Kafka lab](https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab/blob/84a377a8135ea6ec07c3b56ee39000baf279f660/docs/partitions/README.md) measured the first joint Prometheus firing after Docker recorded each exit, with continuous traffic and a single broker. The collector waited for an active warning consistent with the newest observations and requested one decision per crash. Java checked sample age against the host clock before and after the engine call. The assessment column measures that Java call including inference. It excludes JVM startup. Neither column measures end-to-end paging latency.

## What the seven-window replay proves

| Window | Situation | Affected set | Call to each engine | Suggestion |
| --- | --- | --- | --- | --- |
| 1 | Healthy control A | Empty | No | `REVIEW` |
| 2 | First eligible window after A exited | P0, P1 | Yes | `QUEUE_BACKLOG` |
| 3 | Recovered after A | Empty | No | `REVIEW` |
| 4 | Healthy control B | Empty | No | `REVIEW` |
| 5 | First eligible window after B exited | P2, P3 | Yes | `QUEUE_BACKLOG` |
| 6 | Recovered after B | Empty | No | `REVIEW` |
| 7 | Three-second processing pause | Empty | No | `REVIEW` |

[Inputs](windows.json) · [Expected partitions and live timings](summary.json) · [Rules report](rules.json) · [Qwen3 report](qwen3.json) · [Evidence tests](../../src/test/java/dev/pedro/triage/PublishedPartitionsTest.java)

Both engines saw the same input bytes. The two routed windows describe the same kind of incident, using the same fixed sentence. For these windows **the rules were sufficient**. This is a test of the decision boundary, data minimization and integration. It cannot establish model accuracy or a benefit over rules. The [40-case benchmark](../../README.md#what-the-text-benchmark-shows) addresses a different question. A quiet window has `signal=NO_SIGNAL` and `routed=false`. Its `REVIEW` value withholds a specific recommendation and does not page anyone.

## Read the policy

```mermaid
flowchart LR
    O["Input offsets · three scrapes"] --> P["Validate timing and all four partitions"]
    P -->|invalid or quiet| D["REVIEW · no engine call"]
    P -->|stalled| S["One fixed symptom per window"]
    S --> R["Rules or Spring AI + local Qwen3"]
    R --> C{"Recent, supported backlog suggestion?"}
    C -->|yes| H["QUEUE_BACKLOG · human review"]
    C -->|no| V["REVIEW · preserve affected set"]
```

* **Input.** `version=2` carries 1–64 windows in at most 64 KiB, or exactly one window for live stdin. Each window has `capturedAt` and three `samples`. Each sample uses epoch seconds `at`, boolean `up`, and exactly four `end` and `committed` positions indexed by partition. The [strict decoder](../../src/main/java/dev/pedro/triage/TelemetryCli.java) rejects duplicate fields, unknown properties, trailing data and type coercion. The [v1 worker counters](../telemetry/README.md) have a separate command.
* **Eligibility.** Any missing offset, failed observation, offset regression or impossible position invalidates the whole window. Consecutive samples must be 4–6 seconds apart. On each affected partition, the log end grows in both intervals, commits stay flat and the last lag is at least ten records. The engine sees no raw offset, partition, owner, alert, incident label or Kafka record.
* **Decision.** Java retains the affected partitions. [Spring AI](../../src/main/java/dev/pedro/triage/OllamaRouter.java) targets a loopback Ollama instance. The measurement used `qwen3:4b-instruct`, temperature 0, seed 42 and structured output. The recorded model digest was `0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0`. A different tag resolution or machine can change results. Disagreement, invalid output, provider failure or expiry leaves the decision at `REVIEW`. There is no automatic fallback to another engine.
* **Clocks.** `partitions` replays each window as of its recorded capture time. `observe-partitions` uses the host clock. A sample more than ten seconds old cannot authorize a recommendation. Replaying an old file on stdin as a live observation therefore defers. The CLI signals a provider failure with a nonzero exit.
* **Limits.** Long batches can look like stalled commits. A slow consumer that keeps committing, or an idle partition, can escape the rule. A human must compare actual service impact and downstream progress. No suggestion executes a repair.

## Reproduce without a model

Install Git, JDK 21, Maven 3.9+ and PowerShell 7.4+. The initial build downloads dependencies. Start in a new workspace.

```sh
git clone https://github.com/PedroOliveira15/incident-triage-evals-lab.git
cd incident-triage-evals-lab
mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
pwsh -NoProfile -File ./scripts/verify-partitions.ps1
```

Expect **85 tests**, `BUILD SUCCESS` and `7 windows | 2 calls | human review required`. Inspect `target/partitions-rules.json`. Without PowerShell, run `java -jar target/triage-lab.jar partitions rules docs/partitions/windows.json`. The verification script additionally compares the report with the reference after classification.

### Run Qwen3 locally

Start a local Ollama server, then run the following commands. No cloud credentials or AWS services are involved. If using a custom port, set `TRIAGE_OLLAMA_PORT` to the local server port.

```sh
ollama pull qwen3:4b-instruct
pwsh -NoProfile -File ./scripts/verify-partitions.ps1 -Engine qwen3
```

Read `target/partitions-qwen3.json`. Check the input digest, calls, affected partitions and human-review flag. The script requires agreement with the published decisions. It fails if the engine is unavailable or produces a different answer. Cold start can exceed the useful life of a live snapshot. Use the replay to warm the model before a live run.

### Observe a new control and crash

Start Docker with Linux containers and Compose v2. Install Python 3.10+. Run from this project's root after building the JAR. Use a fresh checkout under `target` for the pinned worker. A later `mvn clean` removes that disposable checkout.

```sh
git clone https://github.com/PedroOliveira15/ecs-kafka-enrichment-lab.git target/worker
git -C target/worker checkout --detach 84a377a8135ea6ec07c3b56ee39000baf279f660
pwsh -NoProfile -File ./target/worker/scripts/partitions.ps1 -Worker worker-b -SkipPause -TriageJar ./target/triage-lab.jar
```

The script sends 90 seconds of synthetic traffic per run and stops only the verified disposable publisher. Expect 721 effects per run, a `Live` decision and a verified result path. To use a warm model, append `-TriageEngine qwen3` to the last command. The default is rules. From PowerShell, replay the newest successful capture from this fresh checkout.

```powershell
$run = Get-ChildItem -LiteralPath ./target/worker/target -Directory -Filter 'partitions-*' |
    Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'results.json') } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (!$run) { throw 'No verified partition run' }
pwsh -NoProfile -File ./scripts/verify-partitions.ps1 -Capture (Join-Path $run.FullName 'windows.json')
```

Expect `3 windows | 1 call` for this one pair. For the full series omit `-Worker worker-b -SkipPause`. [CI](../../.github/workflows/ci.yml) checks exact copies of the saved windows, summaries and live reports in both repositories, runs a fresh Kafka exercise with rules and uses a local stub for the model adapter. The real Qwen3 measurements came from the local trial.
