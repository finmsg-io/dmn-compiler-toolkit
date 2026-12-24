# TCK Conformance Record

Last reviewed: 2026-12-23 (`v1.7.0`)

This page records the current, self-verified OMG DMN Technology Compatibility Kit (TCK) conformance status of the DMN Compiler Toolkit across all execution backends.

## TCK suite version

| Field | Value |
| --- | --- |
| **Repository** | [https://github.com/dmn-tck/tck](https://github.com/dmn-tck/tck) |
| **Pinned TCK commit** | `83608b156ec261462f55d9826ea11bc44f3d9c7d` |
| **Decoded CL2/CL3 cases** | **3,439** |
| **Submodule location** | `dmn-tck-runner/src/test/resources/tck-official` |

The submodule is initialized automatically on CI via `submodules: recursive`. Locally:

```bash
git submodule update --init --recursive
```

---

## Current 11-backend conformance status

To keep conformance claims precise, this table separates **Generation / Lowering coverage** (a native target artifact was produced with `0` fallback), **Execution coverage** (the target engine executed the artifact), and **Result parity** (observed results matched expected TCK results):

- **10 backends with full live execution parity:** `3,439 / 3,439` (`100.00%`) each (`34,390 / 34,390` live execution outcomes, `0` failures, `0` skipped, `0` exclusions) — including DuckDB SQL live on embedded `jdbc:duckdb:`.
> [!NOTE]
> **Evidence note (2026-12-24):** the first `v1.7.0` Linux release run reached `3,438 / 3,439` live DuckDB parity: `distinct values` returned the right elements in non-first-occurrence order (`LIST_DISTINCT` does not guarantee order). Fixed in commit `98ca5e43` (first-occurrence order, `null` preserved, regression test `distinctValuesPreservesFirstOccurrenceOrderAndNulls`). The `3,439 / 3,439` DuckDB figure below was reproduced on a local Windows run with that fix; treat it as the current result only for commits that contain `98ca5e43` **and** have a green Linux `-Ptck,tck-duckdb` CI run.

- **Microsoft KQL:** `3,439 / 3,439` (`100.00%`) pure KQL generation (`KqlTckExecutionTest`) plus live Docker Kustainer forward and round-trip parity tests (`DmnKqlKustainerParityTest`, `DmnKqlRoundTripKustainerTest`).

| Backend | Runner / Profile | Generation / Lowering | Live Execution Coverage | Result Parity | Notes |
| --- | --- | ---: | ---: | ---: | --- |
| **Java Interpreter** | `optimized-interpreter` | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | Process-local Runtime IR interpreter |
| **Direct Generated Java** | `optimized-generated-java` | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | Generated zero-reflection Java classes |
| **Portable DMNIR Java** | `optimized-generated-portable-java` | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | `172` deduplicated `.dmnir` v1.0 artifacts + batch `javac` |
| **Standalone Rust** | `dmn-generator-rust` (`evaluate(&BTreeMap)`) | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | `172` deduplicated `.dmnir` v1.0 artifacts, zero JVM, zero external crates |
| **Apache Spark SQL** | `optimized-generated-sparksql-hybrid` (`-Ptck-spark`) | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | `0` fallback on Spark 4.2.0 |
| **Apache Flink SQL** | `optimized-generated-flinksql-hybrid` (`-Ptck-flink`) | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | `0` fallback, gated in `publish-release.yml` |
| **Apache Kafka Streams `4.x`** | `KafkaStreamsTckExecutionTest` (`-Ptck,tck-kafka`) | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | Lossless JSON + `dmn.outcome/1` envelope & headers |
| **Generic gRPC** | `optimized-generated-grpc` (`-Ptck-grpc`) | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | `3,439` completed Netty HTTP/2 Protobuf RPCs |
| **Typed gRPC** | `optimized-generated-typed-grpc` (`-Ptck-typed-grpc`) | 3,439 / 3,439 | 3,439 / 3,439 | **3,439 / 3,439 (100.00%)** | `3,542` completed typed HTTP/2 Protobuf RPCs, `0` unsupported |
| **DuckDB SQL** | `DuckDbTckExecutionTest` (`-Ptck,tck-duckdb`) | **3,439 / 3,439 (100.00%)** | 3,439 / 3,439 (`jdbc:duckdb:`) | **3,439 / 3,439 (100.00%)** | `0` fallback, `0` skipped; live embedded `jdbc:duckdb:` execution across all CL2/CL3 cases. Local run with `98ca5e43`; Linux CI confirmation pending (see evidence note) |
| **Microsoft KQL** | `KqlTckExecutionTest` (`-Ptck,tck-kql`) | **3,439 / 3,439 (100.00%)** | Targeted (Docker Kustainer) | Targeted (`DmnRuntime` parity) | `0` fallback; live Kustainer forward + round-trip tests in CI |

### Native Spark SQL

Retained ledger: `docs/assets/tck-accounting-sparksql-native.json` (verified in CI by `tools/verify_documentation.py`):

| Result | Cases | Rate of all 3,439 cases |
| --- | ---: | ---: |
| Native passed | **3,439** | **100.00%** |
| Fallback passed | **0** | **0.00%** |
| Failed | 0 | 0.00% |
| Compilation blocked | 0 | 0.00% |
| Execution / compilation errors | 0 | 0.00% |
| Unknown routes | 0 | 0.00% |

Configuration: `optimized-generated-sparksql-hybrid`, Spark 4.2.0 (`NO_CODEGEN`), JDK 25, 120-second per-case timeout.

---

## Additional conformance & parity surfaces

To keep conformance claims exact, secondary surfaces that use targeted parity gates instead of full 3,439-case TCK execution are reported separately:

- **DMNIR → DMN XML Round-Trip (`1.3` / `1.5` / `1.6`):** `3,439 / 3,439` passing round-trip executions on each of DMN `1.3`, `1.5`, and `1.6` (`10,317 / 10,317` total) regenerated from the `172` `.dmnir` artifacts.
- **Rust Typed API (`pub mod typed`) & Arrow FFI (`pub mod arrow_ffi`):** `1,000`-case (`typed`) and `10,000`-case (`arrow_ffi`) exact parity gates against `evaluate(&BTreeMap)` across benchmark tiers.
- **WebAssembly (`wasm_abi` JSON C-ABI):** Targeted conformance fixtures (`0001`, `0087`, `0014` covering strings, nulls, nested records, booleans, exact `DECIMAL128`, lists, and error envelopes) verified under mandatory Node.js `WebAssembly.instantiate` CI (`rust-ci.yml`) and Playwright browser E2E.

---

## Reproducing offline

Run individual JVM, Spark, Flink, and gRPC TCK profiles via `dmn-tck-runner`:

```bash
mvn -o -Ptck -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -DfailIfNoTests=false -Dtck.backend=interpreter test
mvn -o -Ptck -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -DfailIfNoTests=false -Dtck.backend=generated-java test
mvn -o -Ptck -Ptck-spark -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -DfailIfNoTests=false test
mvn -o -Ptck -Ptck-flink -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -DfailIfNoTests=false -Dtck.requireFull=true test
mvn -o -Ptck -Ptck-grpc -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -DfailIfNoTests=false test
mvn -o -Ptck -Ptck-typed-grpc -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -DfailIfNoTests=false test
mvn -o -Ptck,tck-kafka -pl dmn-tck-runner -Dtest=KafkaStreamsTckExecutionTest -DfailIfNoTests=false test
```

Run the standalone Rust TCK audit:

```bash
mvn -o -Ptck -pl dmn-tck,dmn-tck-runner test -Dtest=TckRustAuditExporterTest -DfailIfNoTests=false -Dtck.exportRustAudit=true
cargo build --manifest-path dmn-generator-rust/Cargo.toml --locked --offline --bins
dmn-generator-rust/target/debug/dmn-rust-tck-runner target/rust-tck-3437
```

---

## Exclusions & terminology

- **Exclusions:** `0` — no official CL2/CL3 test cases are excluded or silently skipped. A compilation rejection, missing output, or timeout never counts as a pass.
- **Self-verified TCK conformance:** Results produced by running the pinned official OMG DMN TCK suite in this repository's CI and release verification workflows. This is distinct from a formal submission published on the external `dmn-tck.github.io` leaderboard.
