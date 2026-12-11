# DMN Compiler Toolkit

[![Maven Central](https://img.shields.io/maven-central/v/io.finmsg.dmn/dmn-compiler.svg?color=blue)](https://central.sonatype.com/artifact/io.finmsg.dmn/dmn-compiler)
[![Docs](https://img.shields.io/badge/Docs-MkDocs-blue.svg)](https://finmsg-io.github.io/dmn-compiler-toolkit/)
[![Live WASM Playground](https://img.shields.io/badge/Playground-WASM_Live-teal.svg)](https://finmsg-io.github.io/dmn-compiler-toolkit/playground/)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![TCK Conformance](https://img.shields.io/badge/OMG%20DMN%201.5%20TCK-100%25-brightgreen.svg)](docs/tck-conformance.md)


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

- **100.00% self-verified conformance across all 7 execution backends** (**3,437 / 3,437** pinned official OMG DMN TCK cases each on revision `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`, zero failures, errors, or compilation blocks); see the [TCK conformance record](docs/tck-conformance.md):
  - **Portable DMNIR Java (`dmnir -> java`)**: **3,437 / 3,437 (100.00%)** via 172 deduplicated `.dmnir` Protobuf artifacts + batch `javac`
  - **Standalone Rust (`dmnir -> rust`)**: **3,437 / 3,437 (100.00%)** directly from `.dmnir` with zero JVM runtime dependency
  - **Java Interpreter (`optimized-interpreter`)** & **Direct Generated Java (`optimized-generated-java`)**: **3,437 / 3,437 (100.00%)** each
  - **Spark SQL (`optimized-generated-sparksql-hybrid`)**: **3,437 / 3,437 native (100.00%, 0 fallback)**
  - **Generic gRPC (`optimized-generated-grpc`)**: **3,437 / 3,437 (100.00%)** over real HTTP/2 and binary Protobuf
  - **Model-specific Typed gRPC (`optimized-generated-typed-grpc`)**: **3,437 / 3,437 (100.00%)** across 3,540 completed typed RPCs
- **Verified Cross-Provider Benchmarks (Java, Rust & Spark SQL)** — fastest among the tested configurations on the measured 4-core host and 3-model corpus; see the [Performance & Benchmarks Guide](docs/guides/performance-and-benchmarks.md) (including methodology & interface-overhead boundaries) and [Executive PDF Report](docs/reports/dmn-compiler-toolkit-performance-executive-report.pdf):
  - **Generated Java (`dmn-generator-java`, `JAVA-OPT-02`, Forked JMH `1.37`)**: **13.70M ops/s** (Small), **3.44M ops/s** (Medium `abigone`), and **209.5k ops/s** (Big OMG Ch. 11) — ~**3.4×–5.2×** faster than our earlier Java baseline, ~**10× Small / ~52× Medium** vs. tested Goldman Sachs jDMN AOT `10.2.0`, and ~**185×–552×** vs. tested Apache KIE `10.2.0`
  - **Standalone Rust (`dmn-generator-rust` `pub mod typed`, 0 JVM, 0 crates)**: **68.99M ops/s** (`0.014 µs` amortized) on Small, **263.22M ops/s** (`0.004 µs` amortized batch) on Medium, and **1.21M full / 1.38M routing ops/s** (`0.825 / 0.722 µs` amortized; **495k ops/s** on 100k unique worst-case payloads) on Big OMG Ch. 11 (1 thread), plus zero-copy **Apache Arrow FFI** (`757k` Big rows/s) and **WebAssembly (`--target wasm`)**
  - **Pure-CTE Spark SQL `4.2.0` (0 UDFs)**: **946k rows/s** (Small), **358k rows/s** (Medium), and **52k rows/s** (Big OMG Ch. 11) with **600/600 exact parity**
- **DMNIR → DMN 1.3 / 1.5 / 1.6 XML regeneration**: **3,437 / 3,437 (100.00%)** round-trip parity on each of DMN 1.3, 1.5, and 1.6 (172 / 172 artifacts) plus multi-file `dmn-models` suites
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
| `dmn-generator-sparksql` | Spark SQL CTE generator with verified native execution of all 3,437 pinned official TCK cases |
| `dmn-grpc` | Generic and strongly-typed Protobuf schema & gRPC service adapter generator |
| `dmn-smoke-test` | Downstream consumer integration smoke tests |
| `dmn-generator-rust` | Standalone Rust crate generating zero-JVM Rust code directly from `.dmnir` (3,437/3,437 TCK cases) with canonical SHA-256 parity |
| `dmn-tck` / `dmn-tck-runner` | Opt-in pre-compiled `v1.0` `.dmnir` archive (172 artifacts) and OMG DMN TCK runner across all 7 backends (3,437 cases) |
| `dmn-benchmarks` | Opt-in JMH microbenchmarks & DataFaker reference model workloads |
| `dmn-models` | Opt-in benchmark models and streaming ingestion fixtures |

Planned modules include Go and C++ code generators.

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
mvn -Ptck verify          # optimized interpreter, generated Java and Spark SQL TCK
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
    <version>1.5.0</version>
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
## Continuous Integration

GitHub Actions performs the following operations:

```mermaid
flowchart LR
    feature["Feature branch push"] --> featureBuild["Build and test"]
    featureBuild --> snapshot["Publish branch SNAPSHOT"]
    pullRequest["Pull request"] --> prBuild["Build and test"]
    main["Main branch push"] --> mainBuild["Build and test"]
    mainBuild --> release["Publish release version"]
```

Feature branch versions use a branch-specific suffix, for example:

```text
1.0.0-feature-initiate-SNAPSHOT
```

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

The published MkDocs documentation site is available at **[https://finmsg-io.github.io/dmn-compiler-toolkit/](https://finmsg-io.github.io/dmn-compiler-toolkit/)** (including the **[Live WebAssembly Playground](https://finmsg-io.github.io/dmn-compiler-toolkit/playground/)**). Sources live in the `docs` directory.

Key references are the [architecture overview](docs/architecture.md), the normative
[architecture specification](docs/architecture/architecture-spec.md), the
[ADR index](docs/architecture/adr/generall-adr.md), and the project
[glossary](docs/glossary.md).

For commercial strategy, market sizing, and the Strategyzer Business Model Canvas (v2.0), see [`dmn-compiler-toolkit-business-model-canvas`](https://github.com/finmsg-io/dmn-compiler-toolkit-business-model-canvas). For incubation tracks and research proposals, see [`dmn-compiler-toolkit-ideation`](https://github.com/finmsg-io/dmn-compiler-toolkit-ideation).

Install MkDocs:

```bash
pip install mkdocs mkdocs-material
```

Run locally:

```bash
mkdocs serve
```

Build the static site:

```bash
mkdocs build
```

<a id="contents-section-12"></a>
- [x] Add compiler facade and import model resolver (`dmn-compiler`)
- [x] Lower FEEL expressions and decision tables into Runtime IR instructions (`dmn-runtime-ir`)
- [x] Implement static optimizer passes (`dmn-optimizer`)
- [x] Generate optimized Java code (`dmn-generator-java`)
- [x] Add performance benchmarks & DataFaker realistic workloads (`dmn-benchmarks`)
- [x] Generate pure Spark / Databricks SQL CTE queries (`dmn-generator-sparksql`)
- [x] Generate dynamic and strongly-typed gRPC services (`dmn-grpc`)
- [x] Add multi-file DMN sample suites and Java streaming ingestion API (`dmn-models`)
- [x] Add portable Protobuf DMNIR (`dmn-ir-protobuf`, `dmn-ir-codec`), DMN 1.3/1.5/1.6 XML regeneration, and standalone Rust generator (`dmn-generator-rust`, 3,407/3,407 TCK cases)
- [x] Add `.decision` Authoring DSL (`dmn-frontend-dsl`), inline tests, and standalone CLI (`dmn-compiler-1.2.0-cli.jar`)
- [ ] Add additional native language backends (Go, C++) and IDE/LSP plugins

<a id="contents-section-13"></a>
## License

This project is licensed under the [Apache License 2.0](LICENSE).

<a id="contents-section-14"></a>
## Project

Developed under the `finmsg.io` GitHub organization.

- **Commercial Strategy & Business Model Canvas:** [`dmn-compiler-toolkit-business-model-canvas`](https://github.com/finmsg-io/dmn-compiler-toolkit-business-model-canvas)
- **Product Ideation & Research Proposals:** [`dmn-compiler-toolkit-ideation`](https://github.com/finmsg-io/dmn-compiler-toolkit-ideation)
