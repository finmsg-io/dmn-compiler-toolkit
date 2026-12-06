# Glossary [NORMATIVE]

<!-- generated-toc:start -->
## Table of contents

- [Terms and definitions](#contents-section-1)
<!-- generated-toc:end -->

Accepted design decisions are indexed in the
[ADR guide](architecture/adr/generall-adr.md); they are not duplicated here. Module dependency
rules are defined by [Chapter 7](architecture/chapters/07-Maven%20Modules.md) and contributor
conventions by the [style guide](dev/style.md).

<a id="contents-section-1"></a>
## Terms and definitions

<a id="contents-section-2"></a>
### Purpose

This glossary defines the terminology used throughout the DMN Compiler Toolkit.

The definitions are normative for this project and may differ from informal usage in compiler literature.

---

<a id="contents-section-3"></a>
### A

#### Abstract Syntax Tree (AST)

A tree representation of a parsed FEEL expression.

The AST represents the syntactic structure of an expression while removing the concrete grammar syntax.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Plus["Binary(+)"] --> A["Variable(a)"]
    Plus --> Mult["Binary(*)"]
    Mult --> B["Variable(b)"]
    Mult --> C["Variable(c)"]
```

---

<a id="contents-section-4"></a>
### B

#### Backend

A component that transforms the Runtime IR into an executable target.

Examples:

* Java
* Rust
* Go
* Spark SQL
* LLVM
* WebAssembly

---

#### BKM (Business Knowledge Model)

A reusable decision logic component defined by the DMN specification.

A BKM behaves similarly to a function.

---

<a id="contents-section-5"></a>
### C

#### Canonical Representation

The authoritative internal representation used by the compiler.

For this project:

```text
Semantic Model
```

is the canonical representation of a DMN model.

---

#### Code Generation

The compiler stage that converts Runtime IR into executable artifacts.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    ir["Runtime IR"] --> java["Java Source"]
```

---

#### Compilation

The complete transformation from DMN XML into executable output.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    xml["DMN XML"] --> pipeline["Compiler Pipeline"]
    pipeline --> ir["Runtime IR"]
    ir --> java["Generated Java"]
```

---

#### Compiler Facade

The public one-call compiler orchestration API (`DmnCompiler`) that loads model source graphs, drives parsing, semantic analysis, and lowers models into executable Runtime IR (`DmnCompiledModel`).

---

#### Compiler Pass

An isolated transformation or analysis step within the compiler.

Each pass has exactly one responsibility.

Examples:

* Type Resolution
* Constant Folding
* Runtime IR Generation

---

#### Compiler Pipeline

The ordered sequence of compiler passes executed during compilation.

---

#### Constant Folding

An optimization that evaluates constant expressions during compilation.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    expression["10 + 20"] --> result["30"]
```

---

<a id="contents-section-6"></a>
### D

#### Decision

A unit of executable business logic defined by DMN.

---

#### Decision Graph

The directed dependency graph connecting decisions, input data, and BKMs.

Also known as the Decision Requirements Graph (DRG).

---

#### Decision Table

A tabular representation of business rules consisting of:

* inputs
* outputs
* rules
* hit policy

---

#### Diagnostic

A structured message produced during compilation.

Categories include:

* Error
* Warning
* Information
* Hint

---

#### DRG (Decision Requirements Graph)

The dependency graph defined by the DMN specification.

---

<a id="contents-section-7"></a>
### E

#### Execution Graph

The optimized runtime dependency graph stored inside Runtime IR.

Unlike the DRG, it contains only executable runtime information.

---

#### Extension Point

A stable interface intended for future compiler extensions.

Examples:

* Compiler passes
* Code generators
* Custom functions

---

<a id="contents-section-8"></a>
### F

#### FEEL

Friendly Enough Expression Language.

The expression language defined by the OMG DMN specification.

---

#### FEEL AST

The Abstract Syntax Tree produced from FEEL expressions.

All compiler analysis operates on the AST rather than source text.

---

#### Frontend

The compiler component responsible for reading DMN XML.

Responsibilities include:

* XML parsing
* namespace handling
* diagnostics

---

<a id="contents-section-9"></a>
### I

#### Immutable

An object whose state cannot change after creation.

The Semantic Model, FEEL AST, and Runtime IR are immutable.

---

#### Intermediate Representation (IR)

A representation used internally by the compiler between stages.

Examples:

* Semantic Model
* Runtime IR

---

#### ISV (Independent Software Vendor)

An organization or third-party company that develops and sells software applications (e.g., Core Banking, payment orchestration, TMS, or AML platforms) that can embed or integrate the DMN engine and compiler toolkit.

---

<a id="contents-section-10"></a>
### J

#### Java Generator

The backend that produces Java source code from Runtime IR.

---

<a id="contents-section-11"></a>
### L

#### Lowering

The process of transforming a high-level representation into a lower-level representation suitable for execution.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    semantic["Semantic Model"] --> ir["Runtime IR"]
```

---

<a id="contents-section-12"></a>
### M

#### Model Validator

A compiler component responsible for structural validation.

It performs checks before semantic analysis.

---

<a id="contents-section-13"></a>
### O

#### Optimization

A compiler transformation that improves performance without changing observable behavior.

Examples:

* Constant Folding
* Inlining
* Dead Decision Elimination

---

<a id="contents-section-14"></a>
### P

#### Pass

See **Compiler Pass**.

---

#### Pass Manager

The compiler component responsible for scheduling and executing compiler passes.

---

#### Pipeline

The ordered sequence of compiler stages.

---

#### Protobuf

Protocol Buffers.

The schema language used for the Semantic Model.

---

<a id="contents-section-15"></a>
### R

#### Reference Resolution

The compiler process that connects symbolic references with their targets.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    decision["Decision A"] --> input["InputData X"]
```

---

#### Runtime

The execution engine responsible for evaluating compiled decisions.

The runtime performs:

* no XML parsing
* no FEEL parsing
* no semantic analysis

---

#### Runtime IR

The Runtime Intermediate Representation.

A compact execution-oriented representation consumed by code generators and interpreters.

Characteristics:

* immutable
* optimized
* XML independent
* FEEL independent

---

<a id="contents-section-16"></a>
### S

#### Semantic Analysis

Compiler phase that verifies semantic correctness.

Examples:

* type checking
* reference resolution
* dependency analysis

---

#### Semantic Model

The compiler's canonical representation of a DMN model.

It contains business semantics but no XML-specific information.

---

#### Source Location

The position of an element within the original DMN source document.

Typically:

* file
* line
* column

Used for diagnostics.

---

#### SSI (Standard Settlement Instructions)

Pre-established agreements specifying the counterparty account and routing details (e.g., BIC, depository accounts, clearing channels) used to settle financial transactions automatically and evaluate decision tables or payment routing policies.

---

<a id="contents-section-17"></a>
### T

#### TCK (Technology Compatibility Kit) Runner

The conformance test execution harness (`dmn-tck-runner`) that verifies DMN specification compliance against standard OMG DMN TCK test cases.

---

#### TCO (Total Cost of Ownership)

The comprehensive financial metric capturing all direct and indirect expenses associated with acquiring, deploying, operating, licensing, and maintaining a software platform and compute infrastructure over its entire operational lifecycle.

---

#### Type Inference

Automatic determination of FEEL expression types.

---

#### Type Resolution

The compiler process of resolving named types into internal representations.

---

<a id="contents-section-18"></a>
### V

#### Validation

The process of checking whether a model satisfies structural and semantic constraints.

Validation occurs in multiple compiler stages.

---

<a id="contents-section-19"></a>
### X

#### XML Frontend

The compiler component responsible for reading and writing DMN XML.

The XML Frontend is not part of the runtime.

---

<a id="contents-section-20"></a>
### Acronyms

| Acronym  | Meaning                             |
| -------- | ----------------------------------- |
| ADR      | Architecture Decision Record        |
| API      | Application Programming Interface   |
| AST      | Abstract Syntax Tree                |
| BKM      | Business Knowledge Model            |
| CI       | Continuous Integration              |
| CLI      | Command Line Interface              |
| DMN      | Decision Model and Notation         |
| DRG      | Decision Requirements Graph         |
| FEEL     | Friendly Enough Expression Language |
| IR       | Intermediate Representation         |
| ISV      | Independent Software Vendor         |
| JVM      | Java Virtual Machine                |
| JIT      | Just-In-Time Compiler               |
| LSP      | Language Server Protocol            |
| OMG      | Object Management Group             |
| POJO     | Plain Old Java Object               |
| protobuf | Protocol Buffers                    |
| SSI      | Standard Settlement Instructions    |
| TCK      | Technology Compatibility Kit        |
| TCO      | Total Cost of Ownership             |

---

<a id="contents-section-21"></a>
### Compiler pipeline terminology

The following terms describe the progression of a DMN model through the compiler.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    XML["DMN XML"] --> Front["XML Frontend"]
    Front --> Sem["Semantic Model"]
    Sem --> AST["FEEL AST"]
    AST --> Ana["Semantic Analysis"]
    Ana --> Opt["Optimization"]
    Opt --> IR["Runtime IR"]
    IR --> Gen["Code Generator"]
    Gen --> Exec["Executable Artifact"]
```

Each stage has a clearly defined input and output, ensuring that responsibilities remain separated and transformations are deterministic.

---

<a id="contents-section-22"></a>
### Naming conventions

Throughout this specification, the following naming conventions are used consistently:

| Term          | Meaning                                                                                       |
| ------------- | --------------------------------------------------------------------------------------------- |
| **Model**     | A high-level representation of DMN semantics (e.g., Semantic Model, Runtime Model).           |
| **IR**        | An intermediate representation optimized for compiler processing or execution.                |
| **Pass**      | A single compiler transformation or analysis step.                                            |
| **Phase**     | A group of related compiler passes (e.g., Semantic Analysis, Optimization).                   |
| **Frontend**  | Components that ingest and parse source artifacts.                                            |
| **Backend**   | Components that generate executable artifacts from the Runtime IR.                            |
| **Runtime**   | Components responsible only for executing compiled models.                                    |
| **Generator** | A backend that emits code or executable artifacts for a specific target language or platform. |

---

<a id="contents-section-22b"></a>
### Platform & Release 1.2–1.5 Terms

| Term | Normative Definition |
| --- | --- |
| **`.decision` Authoring DSL** | Concise, Git-friendly textual DMN syntax (`dmn-frontend-dsl`, ANTLR4 `DecisionDsl.g4`) that lowers into the exact same DMN 1.6 `Definitions` protobuf model as `dmn-frontend-xml` and supports inline `test "..."` blocks. |
| **Apache Arrow C Data Interface FFI (`pub mod arrow_ffi`)** | Zero-dependency columnar ABI emitted by `dmn-generator-rust` (`ArrowSchema`, `ArrowArray`) enabling zero-copy batch evaluation from Python (PyArrow/Polars), DuckDB, Spark, and Java Panama FFM. |
| **Decision Scenario Synthesizer (`DmnScenarioSynthesizer`)** | Compiler analysis tool (`synthesize` CLI and `dmn_synthesize_scenarios` MCP tool) that derives minimal concrete input witnesses covering decision-table rules and emits runnable `.decision` `test "..."` blocks. |
| **DMNIR (`v1.0`)** | Authoritative portable structured Protobuf intermediate representation (`dmn-ir-protobuf`, `dmn-ir-codec`, [ADR-0026](architecture/adr/adr-0026-structured-portable-dmnir.md), [ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)) with canonical-wire SHA-256 digests shared across Java, Rust, WebAssembly, and DMN XML export. |
| **`dmnc` (GraalVM Native CLI)** | Ahead-of-time native executable built from `dmn-compiler` via GraalVM `native-image` (`-Pnative-cli`), providing sub-second cold-start `check`, `format`, `test`, `synthesize`, `compile`, and `export` without a JVM. |
| **LSP (`dmn-lsp`)** | Pure-Java Language Server Protocol 3.17 server (`dmn-lsp-*-server.jar`) providing live diagnostics, formatting, completion, hover, cross-file go-to-definition, and read-only DRG previews (`dmn/drgGraph`) for VS Code and other editors. |
| **MCP Server (`--mcp`)** | Bounded, workspace-sandboxed Model Context Protocol stdio server hosted by `dmn-lsp-*-server.jar --mcp --workspace <dir>`, exposing read-only-by-default compiler tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_drg_graph`, `dmn_synthesize_scenarios`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`) to AI coding agents. |
| **WebAssembly Target (`--target wasm`)** | Zero-dependency `wasm32-unknown-unknown` `cdylib` output emitted by `dmn-generator-rust` (`pub mod wasm_abi` + `dmn_wasm_host.mjs`) for browser, Node.js, edge, and polyglot Wasm runtimes. |

---

<a id="contents-section-23"></a>
### Summary

The glossary establishes a common vocabulary for contributors, reviewers, and users of the DMN Compiler Toolkit. By using these definitions consistently across the architecture specification, source code, API documentation, and ADRs, the project minimizes ambiguity and makes collaboration easier as the codebase and community grow.
