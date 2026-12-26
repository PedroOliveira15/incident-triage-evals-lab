# Operator runbooks

A route is a starting point for a human reviewer. Confirm the affected service, time window and user impact before drawing conclusions. Use synthetic data with this lab. In a real incident keep sensitive identifiers in the authorized incident system.

| Runbook | First read-only check | Evidence that changes the recommendation |
| --- | --- | --- |
| `DB_POOL` | Compare active, idle and pending connections against the pool limit. Inspect checkout time and transaction duration. | If a small number of transactions is blocking writers, also investigate `DB_LOCKS`. |
| `DB_LOCKS` | Check lock waits, transaction age and conflicting writes for the affected interval. | If requests are waiting for a connection before running SQL, inspect the pool. |
| `QUEUE_BACKLOG` | Compare input rate, consumption rate and oldest pending event by partition. | A small set of events repeatedly failing validation points to the dead-letter path. |
| `DEAD_LETTER` | Inspect aggregate retry counts and failure reasons for parked events. Verify the consumer's idempotency contract before considering a replay. | A growing queue with successful processing but low throughput points to a backlog. |
| `UPSTREAM_TIMEOUT` | Compare the caller's deadline with dependency latency and timeout counts. Check whether other callers are affected. | Explicit quota rejections or a Retry-After header suggest rate limiting. |
| `RATE_LIMIT` | Check the provider's quota window, HTTP 429 counts and request rate by integration. | Generic timeouts alone require separate latency evidence. |
| `BAD_RELEASE` | Compare error rates between versions over the same time window and traffic cohort. | Failures confined to one environment with the same build suggest configuration drift. |
| `CONFIG_DRIFT` | Compare configuration versions, required key presence and environment references across replicas. Avoid recording values. | A failure that consistently follows one binary across environments suggests a release issue. |

## QUEUE_BACKLOG on the input topic

The [partition policy](partitions/README.md) identifies a lack of commit progress during active input. Check each affected partition against a healthy one. Compare the last three end and committed positions, the most recent business effects and normal batch duration. Confirm whether a member left or the group is rebalancing. Verify that the offset source is fresh. A recovering consumer can resume commits before the queue drains.

A single idle, missing or inconsistent series cannot establish a stall. In the local exercise, verify zero final lag and one effect per ID before closing the incident. No suggestion authorizes replay, offset reset, a timeout change or automatic scaling.

## REVIEW

Ask for an affected component, a time window, the current symptom and one independent observation. Guarded input should be rewritten as a synthetic summary. For a busy or unavailable local model, check the model process and retry only when it is ready. A model failure describes the availability of the classifier.
