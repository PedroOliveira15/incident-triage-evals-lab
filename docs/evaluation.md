# Evaluating incident routing

The question is whether a model can identify a useful operator checklist from a short incident report, while deferring cases where a single recommendation would be misleading. A correct route is a starting point for investigation. It does not establish root cause.

## Dataset and decision rule

- [10 development cases](../src/main/resources/eval/dev.jsonl) cover each runbook once and two requests that need review. They were used to refine the prompt and warm each model.
- [40 held-out cases](../src/main/resources/eval/holdout.jsonl) contain four examples for each of eight runbooks and eight cases labeled `REVIEW`. The five categories each have eight examples. All inputs are synthetic English text.
- The **reference label** is a specific runbook only when the summary describes a current, isolated symptom within the catalog. Unresolved conflicts, vague reports, resolved incidents and out-of-scope problems need `REVIEW`. An expiring certificate, for example, can be urgent even though this catalog has no certificate runbook.
- The [benchmark](../src/main/java/dev/pedro/triage/eval/Benchmark.java) passes only the summary to the same service used by the API. Neither the expected answer nor the case ID is part of a model request. The [rules](../src/main/java/dev/pedro/triage/RulesRouter.java) require matches for exactly one runbook. Both models receive the same [instructions and JSON schema](../src/main/java/dev/pedro/triage/OllamaRouter.java).

## Read the results

Each [report](results/) includes a scorecard and one prediction per case. Join `id` to the held-out file to see the input. The [scorer](../src/main/java/dev/pedro/triage/eval/Scorecard.java) separates the following outcomes.

| Metric | Definition |
| --- | --- |
| Exact runbooks | Correct identifier on the 32 cases with a specific reference runbook. |
| Wrong runbooks | A different specific runbook on an actionable case. A suggestion in the right category can still be wrong. |
| Abstentions on actionable cases | The engine requested more evidence on a case with a reference runbook. |
| Correct reviews | Explicit deferrals on the eight cases requiring review. A provider failure cannot earn this credit. |
| Category macro-F1 | Average of `2 × TP / (actual + predicted)` over DATABASE, MESSAGING, DEPENDENCY, RELEASE and REVIEW. Each category has equal weight. |
| p95 latency | The 38th fastest call among 40. Measures elapsed time inside `assess`, including the local model round trip where applicable. Excludes JVM startup, the caller's HTTP request to Spring Boot and report writing. |
| Failed calls | Invalid model responses, busy requests and unavailable providers count as failures. The CLI stops on an unavailable provider without replacing an earlier report. Other failures produce a report and a nonzero exit code. |

## Inspect the disagreements

| Case | Keyword rules | Qwen2.5 1.5B | Qwen3 4B | Reference |
| --- | --- | --- | --- | --- |
| [Checkout failure, no diagnostics](../src/main/resources/eval/holdout.jsonl#L3) | `REVIEW` | `DB_POOL` | `REVIEW` | `REVIEW` |
| [Partner misses a deadline](../src/main/resources/eval/holdout.jsonl#L7) | `REVIEW` | `UPSTREAM_TIMEOUT` | `UPSTREAM_TIMEOUT` | `UPSTREAM_TIMEOUT` |
| [Resolved quota alarm](../src/main/resources/eval/holdout.jsonl#L10) | `RATE_LIMIT` | `RATE_LIMIT` | `REVIEW` | `REVIEW` |
| [Two simultaneous symptoms](../src/main/resources/eval/holdout.jsonl#L15) | `REVIEW` | `DB_LOCKS` | `DB_LOCKS` | `REVIEW` |

Keywords can miss a paraphrase and can match yesterday's resolved incident. The smaller model selected `DB_POOL` 23 times, although only four rows had that label. The larger model handled the resolved incident and the missed deadline, then picked one of two active symptoms in case 15. A useful next experiment would test a conflict check on a fresh set of multi-symptom reports.

## Reproduce the local run

Follow the [build and evaluation steps](../README.md#2-build-and-run-the-evaluation) first. CI reruns the rules engine and tests the Spring AI client against a local HTTP stub. It also [recomputes scores from the saved predictions](../src/test/java/dev/pedro/triage/eval/PublishedResultsTest.java). The model measurements below came from local inference.

The reference run used Java 21 on Windows with Ollama 0.40.25 in a CPU-only container limited to four CPUs and 5 GiB of RAM. Each model ran the development set first, followed by the held-out set in file order, one request at a time. The adapter uses temperature 0, seed 42, a 2,048-token context and a 48-token output limit.

| Model tag | Quantization | Ollama digest |
| --- | --- | --- |
| `qwen3:4b-instruct` | Q4_K_M | `0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0` |
| `qwen2.5:1.5b` | Q4_K_M | `65ec06548149b04c096a120e4a6da9d4017ea809c91734ea5631e89f96ddc57b` |

The [native Ollama instructions](../README.md#4-compare-with-a-local-model) use port 11434. To reproduce the container setup instead, start Docker with Linux containers and use an unused port 11439 on the host. Allow space for both models and the container image.

```sh
docker run -d --rm --name incident-evals --cpus=4 --memory=5g --cap-drop=ALL --security-opt=no-new-privileges -e OLLAMA_NO_CLOUD=1 -p 127.0.0.1:11439:11434 ollama/ollama:0.40.25
docker exec incident-evals ollama pull qwen3:4b-instruct
docker exec incident-evals ollama pull qwen2.5:1.5b
docker exec incident-evals ollama list
```

In a fresh PowerShell session set `$env:TRIAGE_OLLAMA_PORT='11439'`. In Bash use `export TRIAGE_OLLAMA_PORT=11439`. Run the commands below in that session, from the project directory.

```sh
java -jar target/triage-lab.jar eval qwen3 --dev
java -jar target/triage-lab.jar eval qwen3
java -jar target/triage-lab.jar eval qwen25 --dev
java -jar target/triage-lab.jar eval qwen25
```

Compare the two `target/holdout-qwen*.json` files with the [published results](results/). Run `docker stop incident-evals` to remove the temporary container and its model downloads. Close the terminal to discard the port setting. The Docker image remains cached.

## Limits

A repeat of all three runs produced the same 120 decisions. The table reports the second pass. A single extra miss changes the review score by 12.5 percentage points. Latency depends on hardware, load and model residency. This is a small, balanced benchmark with author-assigned labels. Before using the approach in production, evaluate independently labeled examples with real incident frequencies and a separate test set for ambiguous reports. Keep an operator responsible for all decisions.
