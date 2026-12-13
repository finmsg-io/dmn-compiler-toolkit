# Chapter 7 — Maven Modules [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [7.1 Current project structure](#contents-section-1)
- [7.2 `dmn-protobuf`](#contents-section-2)
- [7.2a `dmn-ir-protobuf`](#portable-dmnir)
- [7.2b `dmn-ir-codec`](#portable-dmnir-codec)
- [7.3 `dmn-frontend-xml`](#contents-section-3)
- [7.4 `dmn-feel-parser`](#contents-section-4)
- [7.5 `dmn-semantic-analysis`](#contents-section-5)
- [7.6 `dmn-runtime-ir`](#contents-section-6)
- [7.7 `dmn-runtime`](#contents-section-7)
- [7.8 `dmn-compiler`](#contents-section-8)
- [7.9 Target modules](#contents-section-9)
- [7.10 Module rules](#contents-section-10)
<!-- generated-toc:end -->


<a id="contents-section-1"></a>
## 7.1 Current project structure

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    Root["dmn-compiler-toolkit (17 reactor modules)"] --> Core
    Root --> Backends
    Root --> Tooling

    subgraph Core["Core Pipeline & IR"]
        Proto["dmn-protobuf"]
        Portable["dmn-ir-protobuf (DMNIR v1.0)"]
        Codec["dmn-ir-codec (SHA-256 & verification)"]
        FrontXml["dmn-frontend-xml"]
        FrontDsl["dmn-frontend-dsl"]
        Feel["dmn-feel-parser"]
        Sem["dmn-semantic-analysis"]
        IR["dmn-runtime-ir"]
        Runtime["dmn-runtime"]
        Opt["dmn-optimizer"]
        Comp["dmn-compiler"]
    end

    subgraph Backends["Execution Backends"]
        JavaGen["dmn-generator-java"]
        SparkGen["dmn-generator-sparksql"]
        FlinkGen["dmn-generator-flinksql"]
        Grpc["dmn-grpc"]
        RustGen["dmn-generator-rust (standalone Rust crate)"]
    end

    subgraph Tooling["IDE, MCP & Verification"]
        Lsp["dmn-lsp (LSP + 12-tool MCP)"]
        Smoke["dmn-smoke-test"]
        TCK["dmn-tck / dmn-tck-runner (opt-in)"]
        Bench["dmn-benchmarks / dmn-models (opt-in)"]
    end
```

All Maven modules use:

```text
groupId: io.finmsg.dmn
version: 1.5.1 (released) / 1.6.0 (active)
Java:    25
```

<a id="contents-section-2"></a>
## 7.2 `dmn-protobuf`

Defines generated contracts in `io.finmsg.dmn.model`.

```text
common.proto
core.proto
types.proto
feel_text.proto
feel_parsed.proto
feel.proto
decision_table.proto
drg.proto
model.proto
```

The text schema does not depend on the parsed schema. `feel.proto` composes both through replaceable wrapper messages.

<a id="portable-dmnir"></a>
## 7.2a `dmn-ir-protobuf`

Frozen portable **`DMNIR v1.0`** Protobuf schema ([ADR-0026](../adr/adr-0026-structured-portable-dmnir.md), [ADR-0027](../adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)) with retained backward-compatible decoding for `v0` (`0.0`–`0.11`) artifacts. Production depends only on `protobuf-java`. Covers full DMN 1.3/1.5/1.6 semantics across all 3,437 pinned official TCK cases. Generated bindings do not establish artifact validity; `dmn-ir-codec` validates wire bounds, capability gates, and semantic invariants.

<a id="portable-dmnir-codec"></a>
## 7.2b `dmn-ir-codec`

Owns allocation-bounded wire decoding, canonical-wire SHA-256 digesting (`DmnIrCanonicalizer`), fail-closed capability negotiation, and semantic graph validation. Production dependencies are `dmn-ir-protobuf` and `protobuf-java`; no compiler, semantic model, or runtime dependencies are introduced. See the [DMNIR guide](../../dmnir.md) for policy and API details.

<a id="contents-section-3"></a>
## 7.3 `dmn-frontend-xml`

Production dependencies:

```text
dmn-protobuf
vtd-xml
slf4j-api
```

Responsibilities:

- DMN version detection
- XML cursor abstraction
- element-specific readers
- semantic protobuf construction
- semantic DMN XML writing for the current protobuf-supported subset
- structured read diagnostics, bounded input, and opt-in source locations
- namespace/version preservation and prefixed-DMN output

<a id="contents-section-4"></a>
## 7.4 `dmn-feel-parser`

Production dependencies:

```text
dmn-protobuf
antlr4-runtime
```

Responsibilities:

- FEEL grammar
- parse-tree creation
- protobuf AST construction
- depth-first semantic-model parsing pass
- strict and diagnostic parsing APIs

`dmn-frontend-xml` is test-scoped for the Traffic Violation integration test.

<a id="contents-section-5"></a>
## 7.5 `dmn-semantic-analysis`

Production dependency:

```text
dmn-protobuf
```

Responsibilities currently implemented:

- declaration collection
- requirement-aware scopes
- FEEL name and property resolution
- semantic diagnostics
- named-type resolution and declared-type validation
- FEEL and boxed-expression type inference
- operator and built-in function validation
- decision-table, BKM, item-definition, and decision-service validation
- DRG dependency validation, cycle detection, and deterministic compilation order
- unified pass orchestration
- persisted/exposed symbol and named-type bindings
- namespace-indexed cross-model import/reference linking and dependency ordering

`dmn-feel-parser` and `dmn-frontend-xml` are test-scoped dependencies only.

<a id="contents-section-6"></a>
## 7.6 `dmn-runtime-ir`

Production dependency:

```text
dmn-semantic-analysis
```

Implemented baseline responsibilities:

- immutable, protobuf-free runtime contracts
- deterministic integer node IDs and value slots
- structural runtime-type lowering
- integer dependency references and evaluation order
- rejection of unsuccessful semantic-analysis results

Typed constants, bound global and lexical-local references, recursive unary/binary operators,
conditional expressions, list and context literals, named function calls, path/property access,
ranges, filters, comparison/test expressions, iteration, quantification, function definitions,
static/dynamic invocation, descendant access, and boxed decision tables are implemented. All
protobuf FEEL AST variants now lower. Decision logic also covers recursive boxed
contexts/relations/lists/functions and DMN invocations. BKM slots contain executable typed
function bodies with preserved function kind. Decisions and nested functions persist isolated
lexical frame sizes, and closure captures carry lexical depth. Declared and expression-derived
references drive deterministic runtime scheduling. Context types retain indexed field layouts,
and statically known path and descendant access is resolved to those indices. Linked semantic
models lower into one namespace-free slot space. Typed constant pools and stable built-in IDs are
provided by a separate optimization pass.

<a id="contents-section-7"></a>
## 7.7 `dmn-runtime`

Production dependency: `dmn-runtime-ir`.

The process-local interpreter executes aggregate evaluation order, global value slots, lexical
frames and closures, core FEEL expressions, contexts and relations, iterations and quantified
expressions, built-ins, invocations, unary tests, and decision tables. External JAVA/PMML
functions require a future host-binding boundary.

<a id="contents-section-8"></a>
## 7.8 `dmn-compiler`

Owns public compiler orchestration (`DmnCompiler`, `DmnCompiledModel`), resolver-independent model-source loading (`FilesystemDmnModelResolver`, `ClasspathDmnModelResolver`, `InMemoryDmnModelResolver`), whole-model-set semantic analysis, inline `test` execution (`DmnDslTestRunner`), Decision Scenario Synthesis (`DmnScenarioSynthesizer`), bounded policy replay diff (`DmnPolicyDiff`), the standalone `dmnc` CLI (JVM and GraalVM Native Image), and the `DMNIR v1.0` compiler bridge (`DmnIrScalarProducer`, `DmnIrRuntimeAdapter`, `DmnIrScalarDmnExporter`). Dependency direction remains downward: neither `dmn-runtime` nor `dmn-runtime-ir` depends on portable DMNIR or compiler contracts.

<a id="contents-section-9"></a>
## 7.9 Additional reactor & standalone modules

- **Reactor generators & tooling:** `dmn-frontend-dsl` (`.decision` DSL), `dmn-optimizer`, `dmn-generator-java`, `dmn-generator-sparksql`, `dmn-generator-flinksql`, `dmn-grpc` (+ `dmn-grpc-native`), `dmn-lsp` (LSP 3.17 + 12-tool MCP server), and `dmn-smoke-test`.
- **Opt-in profiles:** `dmn-tck`, `dmn-tck-runner`, `dmn-benchmarks`, `dmn-models`.
- **Standalone non-JVM crate:** `dmn-generator-rust` (native Rust, `pub mod typed`, Apache Arrow C Data Interface, and `--target wasm`).
- See the [authoritative module catalog](../../modules.md) for full details.

<a id="contents-section-10"></a>
## 7.10 Module rules

1. One architectural responsibility per module.
2. Production dependencies point toward lower-level contracts.
3. Protobuf schemas contain no compiler logic.
4. XML and ANTLR types never cross into later compiler or runtime APIs.
5. Cross-module integration dependencies may remain test-scoped.
