# Apache Flink Append-Only Streaming Enrichment Example (`R16-09`)

This example demonstrates compiling a multi-decision `.decision` model (`payment-enrichment-v1.decision`) into **100% native pure-CTE Apache Flink SQL (`2.3.1`, zero UDFs)** and executing it in Flink's append-only streaming mode (`EnvironmentSettings.inStreamingMode()`).

## What It Demonstrates

1. **Deterministic Streaming Enrichment:** Evaluates `InputStatus`, `RiskTier`, and `ReleaseAction` over an append-only event stream while preserving pass-through columns (`event_id`, `model_version`).
2. **Null Handling:** Records with `NULL` `Amount`, `Currency`, or `Channel` never crash the pipeline; they route deterministically to `MISSING_AMOUNT` / `MISSING_CURRENCY` / `MISSING_CHANNEL` and `QUARANTINE`.
3. **Malformed Input Handling:** Negative/zero amounts or unknown channels/currencies route deterministically to `MALFORMED_AMOUNT` / `MALFORMED_CHANNEL` / `UNSUPPORTED_CURRENCY` and `QUARANTINE`.
4. **Explicit Model-Version Boundary:** Each enriched output row carries the pinned `model_version` pass-through column (e.g., `payment-enrichment/1.0.0`). Policy upgrades (`v1` → `v2`) are deployed as new versioned SQL jobs or savepoint-bounded cutovers so historical rows remain auditable against the exact model version that scored them.

## Running the CI-Verified Test

```bash
mvn -pl dmn-generator-flinksql -am -Dtest=FlinkStreamingEnrichmentExampleTest test
```
