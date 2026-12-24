# Toolkit Assets and Evidence

Reviewed: 2026-12-22 (`v1.7.0`).

The toolkit compiles DMN 1.3 / 1.5 / 1.6 XML and `.decision` DSL models through parsing, semantic analysis, static optimization, Runtime IR, and portable `DMNIR v1.0`, targeting JVM interpretation, generated Java, Apache Spark SQL, Apache Flink SQL, Microsoft KQL, DuckDB SQL, Apache Kafka Streams `4.x`, gRPC, standalone Rust / Arrow FFI, and WebAssembly (`wasm32`), plus optional formal verification via Google OR-Tools CP-SAT. This page summarizes concrete assets and links their authoritative evidence records; it does not claim measured superiority over other DMN products.

## Modules and build

The default Maven reactor contains **21 modules** and requires **JDK 25 and Maven 3.9+**. Standalone Rust/WebAssembly generation lives in the zero-dependency Rust crate `dmn-generator-rust` (Rust 2024), and editor/agent tooling lives under `editors/vscode` and `editors/mcp-app`. The [module catalog](../modules.md) lists the authoritative reactor membership and responsibilities. TCK, benchmark, and reference model modules are enabled through opt-in Maven profiles; the parent POM is build configuration, not a separate runtime module.

| Asset | Purpose | Evidence / boundary |
| --- | --- | --- |
| XML & `.decision` DSL frontends, FEEL parser | Read DMN 1.3/1.5/1.6 XML (`dmn-frontend-xml`) and `.decision` DSL (`dmn-frontend-dsl`) into the semantic model and parse FEEL (`dmn-feel-parser`). | Supported-subset contracts, comment-safe formatter, and parser fuzzing (`FeelContinuousFuzzTest`); see [modules](../modules.md). |
| Semantic analysis, Optimizer & Runtime IR | Resolve cross-file dependencies, infer types, optimize IR (`dmn-optimizer`), and lower to immutable `RuntimeModel` (`dmn-runtime-ir`). | Shared model/IR contracts; compilation diagnostics remain distinct from execution results. |
| Portable `DMNIR v1.0` & XML export | Serialize verified portable `.dmnir` Protobuf artifacts (`dmn-ir-protobuf`, `dmn-ir-codec`) with canonical-wire SHA-256 parity and lossless DMN 1.3/1.5/1.6 XML export. | Frozen `v1.0` contract ([ADR-0027](adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)); `10,317 / 10,317` XML round-trip executions. |
| Java interpreter & Java generator | Evaluate Runtime IR on the JVM (`dmn-runtime`, including optional `evaluateWithTrace`) or emit zero-reflection Java source (`dmn-generator-java`). | `3,439 / 3,439` TCK on interpreter, direct Java, and portable DMNIR Java; [backend matrix](backend-parity-matrix.md). |
| Apache Spark SQL generator | Generate pure-CTE Spark SQL (`dmn-generator-sparksql`, 0 UDFs) with capability checks and optional fallback. | `3,439 / 3,439` pinned official TCK cases passed natively (`0` fallback) on Spark 4.2.0; broader deployment parity remains bounded. |
| Apache Flink SQL generator | Generate pure-CTE Flink SQL (`dmn-generator-flinksql`, 0 UDFs) for batch and append-only streaming enrichment. | `3,439 / 3,439` pinned official TCK cases passed natively (`0` fallback) on Flink 2.3.1, gated in `publish-release.yml`. |
| Microsoft KQL & DuckDB SQL generators | Generate native zero-UDF KQL (`dmn-generator-kql`) for ADX/Fabric/Sentinel and native DuckDB SQL (`dmn-generator-duckdb`) for embedded local Parquet/JSONL replay. | `3,439 / 3,439` (`100.00%`) native lowering on both KQL (`-Ptck,tck-kql` + live Docker Kustainer parity) and DuckDB (`-Ptck,tck-duckdb` + live embedded `jdbc:duckdb:` tests). |
| Apache Kafka Streams `4.x` integration | In-process `FixedKeyProcessorSupplier` (`dmn-integration-kafka-streams`) with lossless JSON/Protobuf/Avro serdes and `dmn.outcome/1` DLQ headers. | `3,439 / 3,439` TCK verified (`-Ptck,tck-kafka`). |
| Optional OR-Tools CP-SAT Formal Verifier | Prove decision-table completeness/disjointness/reachability, solve counterfactuals, and calibrate fraud thresholds (`dmn-verifier-ortools`). | Exact CP-SAT proofs with runtime-verified counterexamples; zero compile/runtime impact on `dmn-runtime` ([ADR-0030](adr/adr-0030-ortools-cpsat-formal-verifier.md)). |
| Standalone Rust, Arrow FFI & WebAssembly | Compile `.dmnir` directly to zero-JVM, zero-crate Rust (`dmn-generator-rust`), `pub mod typed`, Apache Arrow C Data Interface (`arrow_ffi`), and `wasm32` (`--target wasm`). | `3,439 / 3,439` Rust TCK (`evaluate(&BTreeMap)`), `1k`/`10k` typed & Arrow parity gates, mandatory Node.js `wasm_abi` CI & Playwright browser E2E. |
| gRPC & GraalVM Native Image | Generate generic & strongly-typed Protobuf/gRPC services (`dmn-grpc`) plus native `dmnc`, `dmn-lsp`, and `dmn-grpc-native` binaries. | `3,439 / 3,439` TCK on both generic and typed gRPC; 3-OS native CLI parity CI (`native-cli.yml`). |
| LSP, VS Code Extension & Bounded MCP Server | Provide IDE authoring (`dmn-lsp`, `editors/vscode`), scenario synthesis & load generation (`dmnc synthesize`, `dmnc loadgen`), KQL-to-DMN lifting (`dmnc import --from kql`), policy diff (`dmnc diff`), and a workspace-sandboxed **17-tool** MCP server with DMN Workbench (`editors/mcp-app`). | `DmnLspServerTest`, `DmnMcpServerTest`, `DmnMcpGoldenContractTest`, live stdio harness (`tools/test_mcp_stdio.mjs`), Playwright E2E, and VSIX packaging gate in CI/release. |
| TCK, benchmarks & smoke tests | Record conformance outcomes (`dmn-tck-runner`), run cross-provider benchmarks (`dmn-benchmarks`), and verify consumer isolation (`dmn-smoke-test`). | Correctness and performance require separate measurements; see [TCK conformance](../tck-conformance.md) and [Performance & Benchmarks](../guides/performance-and-benchmarks.md). |

## Execution boundaries

Generated Java separates compilation from model evaluation and uses generated
control flow and indexed bindings. This does not mean all evaluation is allocation
free: decimals, lists, contexts, closures and helper calls can allocate objects.
Generated code uses toolkit runtime helpers where required; it is not guaranteed
to depend exclusively on the JDK.

Comparator dispatch uses generated typed calls. Model-defined external Java calls
retain an explicit, default-deny runtime policy and can use reflection when the
host permits the exact target. Spark temporal SQL uses generator-selected JDK
factories through Spark built-ins. See the [backend matrix](backend-parity-matrix.md)
and `DmnRuntimeAndBackendConcurrencyTest` for verified isolation boundaries. There is
no blanket reflection-free-runtime claim.

GraalVM/native-image deployment (`dmnc` CLI), Databricks/Photon execution and streaming
performance need their own compatibility tests and measurements. Java source
generation alone does not establish those deployment properties.

## Verified conformance

All **11 execution backends** — Java interpreter, generated Java, portable DMNIR Java, standalone Rust, Spark SQL, Flink SQL, Microsoft KQL, DuckDB SQL, Apache Kafka Streams `4.x`, generic gRPC, and typed gRPC — are verified against the **3,439 pinned official OMG DMN TCK cases (100.00%)** on pinned revision `83608b156ec261462f55d9826ea11bc44f3d9c7d`.

See the authoritative [public conformance record](../tck-conformance.md) and [capability maturity matrix](../capabilities.md) for per-backend verification scope, retained per-case ledgers, and offline reproduction commands.

## Performance claims

AOT source generation, indexed bindings, and pure-CTE SQL lowering are implementation
choices that can be measured. They do not establish latency, throughput, memory,
GC, or dependency-size advantages over another engine without a controlled,
reproducible comparison. See the [Performance & Benchmarks Guide](../guides/performance-and-benchmarks.md)
for measured host configurations, methodology, and interface-overhead boundaries.
