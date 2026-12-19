# Apache Flink Append-Only Streaming Enrichment Example (`R16-09`)

This example demonstrates compiling a multi-decision `.decision` model (`payment-enrichment-v1.decision`) into **100% native pure-CTE Apache Flink SQL (`2.3.1`, zero UDFs)** and executing it in Flink's append-only streaming mode (`EnvironmentSettings.inStreamingMode()`).

## What It Demonstrates

1. **Deterministic Streaming Enrichment:** Evaluates `InputStatus`, `RiskTier`, and `ReleaseAction` over an append-only event stream while preserving pass-through columns (`event_id`, `model_version`).
2. **Null Handling:** Records with `NULL` `Amount`, `Currency`, or `Channel` never crash the pipeline; they route deterministically to `MISSING_AMOUNT` / `MISSING_CURRENCY` / `MISSING_CHANNEL` and `QUARANTINE`.
3. **Malformed Input Handling:** Negative/zero amounts or unknown channels/currencies route deterministically to `MALFORMED_AMOUNT` / `MALFORMED_CHANNEL` / `UNSUPPORTED_CURRENCY` and `QUARANTINE`.
4. **Caller-Supplied Model-Version Pass-Through:** The generated SQL preserves the caller-supplied `model_version` pass-through column (e.g., `payment-enrichment/1.0.0`) on every enriched output row across the bounded streaming test table. The generated SQL does not automatically stamp or verify model versions; upstream producers or the enclosing job DDL must supply the version identifier matching the deployed model.

## Deployment Guidance (Not Exercised by the Unit Test)

When upgrading a policy in production (`v1` → `v2`), deploy the new generated SQL as a separate versioned Flink job or perform a savepoint-bounded cutover so historical output rows remain auditable against the `model_version` supplied for that job. The CI test verifies deterministic single-version pass-through over a bounded streaming table and does not execute a live multi-version savepoint cutover.

## Running the CI-Verified Test

```bash
mvn -pl dmn-generator-flinksql -am -Dtest=FlinkStreamingEnrichmentExampleTest test
```
