# DMN Compiler Toolkit

[![Maven Central](https://img.shields.io/maven-central/v/io.finmsg.dmn/dmn-compiler.svg?color=0284c7&label=Maven%20Central)](https://central.sonatype.com/artifact/io.finmsg.dmn/dmn-compiler)
[![Maven CI](https://github.com/finmsg-io/dmn-compiler-toolkit/actions/workflows/ci.yml/badge.svg)](https://github.com/finmsg-io/dmn-compiler-toolkit/actions/workflows/ci.yml)
[![Rust & WASM CI](https://github.com/finmsg-io/dmn-compiler-toolkit/actions/workflows/rust-ci.yml/badge.svg)](https://github.com/finmsg-io/dmn-compiler-toolkit/actions/workflows/rust-ci.yml)
[![TCK Conformance](https://img.shields.io/badge/OMG%20DMN%20TCK-Self--Verified%20100%25%20(11%20Backends)-16a34a)](docs/tck-conformance.md)
[![High Performance](https://img.shields.io/badge/Performance-69M%2B%20ops%2Fs%20Rust%20%7C%2013.7M%20Java-0ea5e9)](docs/guides/performance-and-benchmarks.md)
[![Java](https://img.shields.io/badge/Java-25%2B-f89820?logo=openjdk&logoColor=white)](docs/guides/developer-guide.md)
[![Rust](https://img.shields.io/badge/Rust-Zero--Crate%20%2B%20WASM-dea584?logo=rust&logoColor=black)](docs/guides/rust-generator-guide.md)
[![Apache Kafka Streams](https://img.shields.io/badge/Apache%20Kafka%20Streams%204.x-100%25%20TCK-231f20?logo=apachekafka&logoColor=white)](docs/guides/kafka-streams-developer-guide.md)
[![Apache Flink SQL](https://img.shields.io/badge/Apache%20Flink%20SQL-100%25%20Native-e6526f?logo=apacheflink&logoColor=white)](docs/guides/flink-sql-developer-guide.md)
[![Apache Spark SQL](https://img.shields.io/badge/Apache%20Spark%20SQL-100%25%20Native-e25a1c?logo=apachespark&logoColor=white)](docs/guides/spark-sql-developer-guide.md)
[![Microsoft KQL](https://img.shields.io/badge/Microsoft%20KQL-100%25%20Native-0078d4?logo=microsoftazure&logoColor=white)](docs/guides/kql-developer-guide.md)
[![DuckDB SQL](https://img.shields.io/badge/DuckDB%20SQL-100%25%20Native-fff000?logo=duckdb&logoColor=black)](docs/guides/duckdb-sql-developer-guide.md)
[![gRPC](https://img.shields.io/badge/gRPC-Generic%20%26%20Typed-244c5a?logo=grpc&logoColor=white)](docs/architecture/backend-parity-matrix.md)
[![Docs](https://img.shields.io/badge/Docs-Astro_Starlight-blue.svg)](https://finmsg-io.github.io/dmn-compiler-toolkit/)
[![Live WASM Playground](https://img.shields.io/badge/Playground-WASM_Live-teal.svg)](https://finmsg-io.github.io/dmn-compiler-toolkit/playground/)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)


High-performance compiler infrastructure for Decision Model and Notation (DMN).

The project compiles DMN models into an internal semantic representation that can later be validated, optimized, and translated into efficient runtime code.

**Documentation:** [https://finmsg-io.github.io/dmn-compiler-toolkit/](https://finmsg-io.github.io/dmn-compiler-toolkit/) · **Live WebAssembly Playground:** [https://finmsg-io.github.io/dmn-compiler-toolkit/playground/](https://finmsg-io.github.io/dmn-compiler-toolkit/playground/)

<a id="contents-section-1"></a>
## Status

<!-- generated-toc:start -->
## Table of contents

- [Architecture](#contents-section-2)
- [Modules](#contents-section-3)
- [Requirements](#contents-section-4)
- [Build](#contents-section-5)
- [Generate FEEL parser sources](#contents-section-6)
- [Use a single module](#contents-section-7)
- [GitHub Packages](#contents-section-8)
- [Continuous Integration](#contents-section-9)
- [Design principles](#contents-section-10)
- [Documentation](#contents-section-11)
- [Roadmap](#contents-section-12)
- [License](#contents-section-13)
- [Project](#contents-section-14)
<!-- generated-toc:end -->

The project is a feature-rich DMN 1.3 / 1.5 / 1.6 compiler platform with a portable Protobuf middle-end IR (`DMNIR`) and concise `.decision` authoring DSL.

Current status & focus:

- **100.00% self-verified conformance across all 11 backends** (**3,439 / 3,439** pinned official OMG DMN TCK cases each — **37,829 / 37,829** total outcomes on revision `83608b156ec261462f55d9826ea11bc44f3d9c7d`, zero failures, errors, or compilation blocks); see the [TCK conformance record](docs/tck-conformance.md):
  - **Portable DMNIR Java (`dmnir -> java`)**: **3,439 / 3,439 (100.00%)** via 172 deduplicated `.dmnir` Protobuf artifacts + batch `javac`
  - **Standalone Rust (`dmnir -> rust`)**: **3,439 / 3,439 (100.00%)** directly from `.dmnir` with zero JVM runtime dependency (plus `--target wasm` and Linux `x86_64`/`aarch64` `--target cdylib`)
  - **Java Interpreter (`optimized-interpreter`)** & **Direct Generated Java (`optimized-generated-java`)**: **3,439 / 3,439 (100.00%)** each
  - **Apache Spark SQL (`optimized-generated-sparksql-hybrid`)**: **3,439 / 3,439 native (100.00%, 0 fallback)**
  - **Apache Flink SQL (`optimized-generated-flinksql-hybrid`)**: **3,439 / 3,439 native (100.00%, 0 fallback)**
  - **Apache Kafka Streams `4.x` (`dmn-integration-kafka-streams`, `-Ptck,tck-kafka`)**: **3,439 / 3,439 (100.00%)** in-process with Lossless JSON, Protobuf & Avro (`logicalType: decimal`) codecs, `dmn.outcome/1` DLQ routing, atomic hot-reload, Chicory WASM & Linux Panama FFM Rust `cdylib`
  - **Microsoft KQL (`dmn-generator-kql`, `-Ptck,tck-kql`)**: **3,439 / 3,439 native pure KQL lowering (100.00%, 0 fallback)** for Azure Data Explorer, Microsoft Fabric RTI & Sentinel (zero Azure SDK deps, exact 128-bit `decimal`) + live Docker Kustainer execution parity in CI + KQL-to-DMN reverse lifting (`dmnc import --from kql --verify-cpsat`)
  - **DuckDB SQL (`dmn-generator-duckdb`, `-Ptck,tck-duckdb`)**: **3,439 / 3,439 native pure DuckDB SQL lowering (100.00%, 0 fallback, 21.81 s)** for embedded local batch evaluation & Parquet/JSONL replay (`read_json_auto`, zero compile-time DuckDB deps) + live embedded `jdbc:duckdb:` tests
  - **Generic gRPC (`optimized-generated-grpc`)**: **3,439 / 3,439 (100.00%)** over real HTTP/2 and binary Protobuf
  - **Model-specific Typed gRPC (`optimized-generated-typed-grpc`)**: **3,439 / 3,439 (100.00%)** across 3,542 completed typed RPCs
- **Verified Cross-Provider Benchmarks (Java, Rust, Spark SQL, Flink SQL, Kafka Streams & KQL)** — fastest among the tested configurations on the measured 4-core host and 3-model corpus; see the [Performance & Benchmarks Guide](docs/guides/performance-and-benchmarks.md) (including methodology & interface-overhead boundaries):
  - **Generated Java (`dmn-generator-java`, `JAVA-OPT-02`, Forked JMH `1.37`)**: **13.70M ops/s** (Small), **3.44M ops/s** (Medium `abigone`), and **209.5k ops/s** (Big OMG Ch. 11) — ~**3.4×–5.2×** faster than our earlier Java baseline, ~**10× Small / ~52× Medium** vs. tested Goldman Sachs jDMN AOT `10.2.0`, and ~**185×–552×** vs. tested Apache KIE `10.2.0`
  - **Standalone Rust (`dmn-generator-rust` `pub mod typed`, 0 JVM, 0 crates)**: **68.99M ops/s** (`0.014 µs` amortized) on Small, **263.22M ops/s** (`0.004 µs` amortized batch) on Medium, and **1.21M full / 1.38M routing ops/s** (`0.825 / 0.722 µs` amortized; **495k ops/s** on 100k unique worst-case payloads) on Big OMG Ch. 11 (1 thread), plus zero-copy **Apache Arrow FFI** (`757k` Big rows/s) and **WebAssembly (`--target wasm`)**
  - **Pure-CTE Spark SQL `4.2.0` (0 UDFs)**: **946k rows/s** (Small), **358k rows/s** (Medium), and **52k rows/s** (Big OMG Ch. 11) with **600/600 exact parity**
  - **Apache Kafka Streams `4.x` (`dmn-integration-kafka-streams`)**: **9,446 records/s** (`105.9 µs/record`) Generated Java vs. **3,513 records/s** (`284.7 µs/record`) `DmnRuntime` end-to-end (50k Small records, 1 thread, including `TopologyTestDriver` + Lossless JSON + `dmn.outcome/1` envelope)
- **DMNIR → DMN 1.3 / 1.5 / 1.6 XML regeneration**: **3,439 / 3,439 (100.00%)** round-trip parity on each of DMN 1.3, 1.5, and 1.6 (172 / 172 artifacts) plus multi-file `dmn-models` suites
- **`.decision` Authoring DSL, CLI, Scenario Synthesizer, LSP/VS Code & MCP Server**: ANTLR4 grammar (`DecisionDsl.g4`), canonical formatter, inline `test` blocks, `check` / `format` / `test` / `synthesize` / `compile` / `export` CLI (`dmn-compiler-*-cli.jar` and GraalVM `dmnc` native CLI), bounded sandboxed MCP server (`dmn-lsp-*-server.jar --mcp`), and composable pattern catalog (`examples/pattern-catalog/`); see the [Authoring DSL guide](docs/dsl.md), [LSP, VS Code & MCP guide](docs/guides/lsp-and-vscode-guide.md), and [WebAssembly usage guide](docs/guides/webassembly-guide.md)
- Static optimization passes (`dmn-optimizer`) enabled by default through `DmnCompiler`
- TCK and benchmarks isolated behind opt-in verification profiles to preserve fast builds

<a id="contents-section-2"></a>
## Architecture

```mermaid
flowchart TB
    xml["DMN XML"] --> frontend["XML Frontend"]
    frontend --> semantic["Semantic Model"]
    semantic --> feel["FEEL Parser"]
    feel --> analysis["Semantic Analysis"]
    analysis --> optimizer["Optimizer"]
    optimizer --> ir["Runtime IR"]
    ir --> generators["Code Generators"]
    generators --> runtime["Optimized Runtime"]
```

The architecture separates parsing, semantic analysis, optimization, and runtime generation. Runtime execution is intentionally independent from the original DMN XML representation.

<a id="contents-section-3"></a>
## Modules

| Module | Description |
|---|---|
| `dmn-protobuf` | Protobuf definitions and generated Java classes for the semantic model |
| `dmn-ir-protobuf` | Portable structured DMNIR Protobuf schema (`v1.0` + legacy `v0` `0.0`–`0.11`) and generated Java bindings |
| `dmn-ir-codec` | Bounded wire decoding, canonical-wire SHA-256 digesting, and semantic graph verification for portable DMNIR artifacts |
| `dmn-frontend-xml` | Namespace-aware DMN 1.3/1.5/1.6 XML reader and semantic round-trip writer based on VTD-XML |
| `dmn-frontend-dsl` | ANTLR4-backed `.decision` authoring DSL parser (`DecisionDsl.g4`), UTF-16 `SourceSpan` / `FeelSourceMap`, comment-preserving canonical formatter, and DMN 1.6 protobuf lowerer |
| `dmn-feel-parser` | ANTLR4 parser for DMN FEEL expressions |
| `dmn-semantic-analysis` | Reference resolution, type analysis, DMN validation, and dependency ordering |
| `dmn-runtime-ir` | Immutable Runtime IR with structural, constant, and value-reference lowering |
| `dmn-runtime` | Deterministic interpreter for executable Runtime IR |
| `dmn-optimizer` | Constant folding, algebraic simplification, and rule pruning passes |
| `dmn-compiler` | Compiler orchestration, DMNIR producer/adapter/XML exporter, inline test runner, and standalone CLI (`dmn-compiler-*-cli.jar`) |
| `dmn-lsp` | Pure-Java LSP 3.17 language server (`dmn-lsp-*-server.jar`) powering the bounded VS Code extension (`editors/vscode`) |
| `dmn-generator-java` | High-performance Java source code generator directly from Runtime IR |
| `dmn-generator-sparksql` | Spark SQL CTE generator with verified native execution of all 3,439 pinned official TCK cases |
| `dmn-generator-flinksql` | Apache Flink SQL pure-CTE generator with verified native execution of all 3,439 pinned official TCK cases |
| `dmn-generator-kql` | Microsoft KQL pure generator (ADX / Fabric / Sentinel) with 3,439/3,439 native TCK lowering and live Kustainer parity |
| `dmn-generator-duckdb` | Native DuckDB SQL pure-CTE generator with 3,439/3,439 native TCK lowering and live embedded `jdbc:duckdb:` replay |
| `dmn-verifier-ortools` | Optional Google OR-Tools CP-SAT formal verifier, counterfactual solver, and threshold calibrator (zero impact on `dmn-runtime`) |
| `dmn-grpc` | Generic and strongly-typed Protobuf schema & gRPC service adapter generator |
| `dmn-integration-kafka-streams` | In-process Apache Kafka Streams `4.x` `FixedKeyProcessorSupplier` with lossless JSON/Protobuf/Avro serde, `dmn.outcome/1` envelope, and pluggable runtimes (Generated Java, hot-reload `DmnRuntime`, WASM, Linux Panama FFM Rust) |
| `dmn-smoke-test` | Downstream consumer integration smoke tests |
| `dmn-generator-rust` | Standalone Rust & WebAssembly (`wasm32`) crate generating zero-JVM code directly from `.dmnir` (3,439/3,439 TCK cases) with canonical SHA-256 parity |
| `dmn-tck` / `dmn-tck-runner` | Opt-in pre-compiled `v1.0` `.dmnir` archive (172 artifacts) and OMG DMN TCK runner across all 11 backends (3,439 cases each, 37,829 total) |
| `dmn-benchmarks` | Opt-in JMH microbenchmarks & DataFaker reference model workloads |
| `dmn-models` | Opt-in benchmark models and streaming ingestion fixtures |

<a id="contents-section-4"></a>
## Requirements

- JDK 25
- Maven 3.9 or later

<a id="contents-section-5"></a>
## Build

```bash
mvn clean verify
```

The command builds the default reactor and runs its unit/integration tests. Additional gates are
explicit:

```bash
mvn -Ptck -Dtck.backend=all -Dtck.requireFull=true verify # all configured TCK backends
mvn -Ptck -Dtck.backend=grpc -Dtck.timeoutSeconds=120 verify # generic gRPC TCK
mvn -Pbenchmarks verify   # benchmark support modules
```

<a id="contents-section-6"></a>
## Generate FEEL parser sources

The FEEL parser module generates Java sources from ANTLR grammars.

```bash
mvn -Pgenerate-code clean verify
```

<a id="contents-section-7"></a>
## Use a single module

Example:

```bash
mvn -pl dmn-feel-parser -am test
```

`-am` also builds required upstream modules.

<a id="contents-section-8"></a>
## GitHub Packages

Snapshot and release artifacts are published to GitHub Packages.

Repository:

```text
https://maven.pkg.github.com/finmsg-io/dmn-compiler-toolkit
```

Example Maven repository configuration:

```xml
<repositories>
    <repository>
        <id>github</id>
        <url>https://maven.pkg.github.com/finmsg-io/dmn-compiler-toolkit</url>
    </repository>
</repositories>
```

Example dependency:

```xml
<dependency>
    <groupId>io.finmsg.dmn</groupId>
    <artifactId>dmn-compiler</artifactId>
    <version>1.6.0</version>
</dependency>
```

GitHub Packages requires authentication. Add credentials to `~/.m2/settings.xml`:

```xml
<settings>
    <servers>
        <server>
            <id>github</id>
            <username>YOUR_GITHUB_USERNAME</username>
            <password>YOUR_GITHUB_TOKEN</password>
        </server>
    </servers>
</settings>
```

The token requires package read permission. Published releases on Maven Central require no configuration or authentication.

<a id="contents-section-9"></a>
## Continuous Integration & Release Governance

Releases are strictly **tag-gated** (`v*.*.*` via [`.github/workflows/publish-release.yml`](.github/workflows/publish-release.yml)); pushes to `main` never publish to Maven Central automatically.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    pr["PR / Push to main"] --> ci["Maven CI + Rust/WASM CI\n(Spotless, JaCoCo Floors, Doc/Link Verify)"]
    tag["SemVer Tag (v*.*.*)"] --> verify["verify-release Gate\n(Full Reactor, TCK -Dtck.requireFull=true,\nFlink/Kafka TCK, VSIX + Checksums)"]
    verify --> publish["Publish to Maven Central\n& GitHub Releases"]
```

Quality & conformance guardrails enforced in CI:
- **TCK non-skipping ratchet:** `-Dtck.requireFull=true` + [`tools/verify_tck_ratchet.py`](tools/verify_tck_ratchet.py) locking all `3,439` pinned official OMG DMN TCK cases.
- **Per-module JaCoCo coverage floors:** [`tools/verify_coverage_floors.py`](tools/verify_coverage_floors.py) calibrated in [`docs/assets/coverage-floors-1.4.json`](docs/assets/coverage-floors-1.4.json).
- **Documentation & link verification:** [`tools/verify_documentation.py`](tools/verify_documentation.py) plus downstream external consumer isolation checks ([`tools/verify_external_consumer.py`](tools/verify_external_consumer.py)).

<a id="contents-section-10"></a>
## Design principles

- Semantic model instead of an XML-shaped runtime model
- Compilation before execution
- Runtime independence from XML parsing
- Explicit compiler stages
- Extensible code-generation backends
- Protobuf-based stable model contracts
- Performance as a primary design goal
- Small, independently testable modules

<a id="contents-section-11"></a>
## Documentation

The documentation site is built with Astro Starlight and published at **[https://finmsg-io.github.io/dmn-compiler-toolkit/](https://finmsg-io.github.io/dmn-compiler-toolkit/)** (including the **[Live WebAssembly Playground](https://finmsg-io.github.io/dmn-compiler-toolkit/playground/)**). Canonical Markdown sources live in `docs/`.

Key entry points:
- [Getting Started](docs/getting-started.md) and [User Manual](docs/guides/user-manual.md)
- [Architecture Overview](docs/architecture.md), [Architecture Specification](docs/architecture/architecture-spec.md), and [ADR Index](docs/architecture/adr/generall-adr.md)
- [TCK Conformance](docs/tck-conformance.md), [Performance & Benchmarks](docs/guides/performance-and-benchmarks.md), and [Glossary](docs/glossary.md)

Run the documentation site locally:

```bash
npm --prefix docs-site ci
npm --prefix docs-site run dev
```

Build the static site and verify documentation links/facts:

```bash
python tools/verify_documentation.py
npm --prefix docs-site run build
```

<a id="contents-section-12"></a>
## Roadmap highlights

- [x] Compiler facade and multi-file model resolver (`dmn-compiler`)
- [x] Runtime IR lowering (`dmn-runtime-ir`) and static optimization (`dmn-optimizer`)
- [x] Optimized Java code generation (`dmn-generator-java`) and JMH benchmarks (`dmn-benchmarks`)
- [x] Pure-CTE Apache Spark SQL (`dmn-generator-sparksql`) and Apache Flink SQL (`dmn-generator-flinksql`) generators
- [x] Dynamic and strongly-typed gRPC services (`dmn-grpc`)
- [x] Portable Protobuf DMNIR v1.0 (`dmn-ir-protobuf`, `dmn-ir-codec`) and DMN 1.3 / 1.5 / 1.6 XML export
- [x] Standalone zero-JVM Rust & WebAssembly generator (`dmn-generator-rust`, `wasm32`)
- [x] `.decision` Authoring DSL (`dmn-frontend-dsl`), `dmnc` CLI, VS Code extension (`dmn-lsp`), and bounded MCP server + Workbench
- [x] Interpreter tracing & explainability, bounded policy replay diff, and end-to-end adoption walkthrough (`v1.5.2`)
- [x] Apache Kafka Streams `4.x` integration (`dmn-integration-kafka-streams`: lossless JSON/Protobuf/Avro codecs, `dmn.outcome/1` DLQ, hot-reload, WASM, Linux Panama FFM Rust `cdylib`) and OMG DMN TCK upgrade to `3,439 / 3,439` across all 9 backends (`v1.6.0`) — see [CHANGELOG.md](CHANGELOG.md) and [docs/roadmap.md](docs/roadmap.md)

<a id="contents-section-13"></a>
## License

This project is licensed under the [Apache License 2.0](LICENSE).

<a id="contents-section-14"></a>
## Project

Maintained under the `finmsg-io` GitHub organization.
