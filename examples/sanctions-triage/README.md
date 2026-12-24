# Real-Time Payment Sanctions Screening & Compliance Triage (`IDEA-019`)

Turnkey ISO 20022 (`pacs.008`) payment sanctions triage showcase demonstrating the full `v1.7.0` DMN Compiler Toolkit workflow — from `.decision` authoring and OR-Tools CP-SAT counterfactuals to multi-target compilation (DMNIR, Microsoft KQL, Apache Spark SQL, Apache Flink SQL, DuckDB SQL) and performance load generation.

## 1. Validate & Execute Inline Tests

```bash
dmnc check examples/sanctions-triage/sanctions-triage.decision
dmnc test  examples/sanctions-triage/sanctions-triage.decision
```

## 2. Counterfactual Explanation ("Why was this payment escalated?")

```bash
dmnc counterfactual examples/sanctions-triage/sanctions-triage.decision \
  --decision ComplianceAction \
  --target '"STP_RELEASE"' \
  --input '{"NameMatchScore":90,"CorridorCountry":"DE","SettlementAmountUsd":75000,"IsPoliticallyExposed":false,"WatchlistRegime":"EU_CFSP"}' \
  --immutable CorridorCountry,IsPoliticallyExposed
```

## 3. Compile to Multiple Backends (Zero Regeneration at Runtime)

```bash
# Portable DMNIR v1.0 (Kafka Streams / Java / Rust / WASM)
dmnc compile examples/sanctions-triage/sanctions-triage.decision --target dmnir --out target/sanctions.dmnir

# Microsoft KQL (Azure Data Explorer / Fabric / Sentinel)
dmnc compile examples/sanctions-triage/sanctions-triage.decision --target kql --out target/sanctions.kql

# Native DuckDB SQL (local Parquet/JSONL replay)
dmnc compile examples/sanctions-triage/sanctions-triage.decision --target duckdb --out target/sanctions-duckdb.sql

# Standards-conforming DMN 1.6 XML
dmnc export examples/sanctions-triage/sanctions-triage.decision --out target/dmn-xml --dmn-version 1.6
```

## 4. Generate Deterministic Performance Load Fixtures

```bash
# Kafka Streams keyed JSON
dmnc loadgen examples/sanctions-triage/sanctions-triage.decision --target kafka --rows 100000 --distribution boundary --seed 42 --out target/sanctions-kafka.txt

# DuckDB / Spark SQL JSONL
dmnc loadgen examples/sanctions-triage/sanctions-triage.decision --target spark --rows 100000 --distribution boundary --seed 42 --out target/sanctions-events.jsonl

# ADX / KQL typed CSV
dmnc loadgen examples/sanctions-triage/sanctions-triage.decision --target kql --rows 100000 --distribution boundary --seed 42 --out target/sanctions-adx.csv
```
