# Chapter 20 — Testing Strategy [NORMATIVE]

<!-- generated-toc:start -->
## Table of contents

- [20.1 Current test layers](#contents-section-1)
- [20.2 Traffic Violation pipeline](#contents-section-2)
- [20.3 Diagnostic tests](#contents-section-3)
- [20.4 Official OMG DMN 1.5 TCK Conformance Suite](#contents-section-4)
<!-- generated-toc:end -->


<a id="contents-section-1"></a>
## 20.1 Current test layers

1. FEEL grammar conformance tests
2. `FeelParserFacade` tests
3. `FeelAstBuilder` structure tests
4. `DmnFeelParser` traversal and idempotency tests
5. Model-aware multi-error diagnostic tests
6. XML semantic round-trip tests
7. XML multi-version, namespace, malformed-input, DTD/XXE, and depth-limit tests
8. Traffic Violation XML-to-FEEL integration test
9. Semantic-analysis unit and cross-model tests
10. Traffic Violation full frontend-to-semantic-analysis test
11. Structural Runtime IR lowering tests

<a id="contents-section-2"></a>
## 20.2 Traffic Violation pipeline

The representative integration path is:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    A["TrafficViolation.dmn"] --> B["DmnXmlReader"]
    B --> C["Semantic Definitions with text"]
    C --> D["DmnFeelParser"]
    D --> E["Parsed Definitions"]
    E --> F["DmnSemanticAnalyzer"]
    F --> G["Successful semantic result"]
```

Assertions cover input-model immutability, decision-table expressions, unary tests, type constraints, boxed context expressions, AST structure, name resolution, property resolution, and parser idempotency.

<a id="contents-section-3"></a>
## 20.3 Diagnostic tests

FEEL diagnostic tests verify:

- collection of multiple independent syntax errors
- precise semantic-model paths
- preservation of invalid text branches
- continued parsing of valid branches
- strict API exception behavior

Semantic-analysis tests verify:

- unknown names
- names unavailable through requirements
- duplicate global declarations
- invalid structured properties
- successful Traffic Violation resolution

<a id="contents-section-4"></a>
## 20.4 Official OMG DMN TCK Conformance Suite

The primary correctness oracle for the entire toolkit is the pinned official OMG DMN TCK suite (`83608b156ec261462f55d9826ea11bc44f3d9c7d`, **3,439 CL2/CL3 cases**) executed by `dmn-tck-runner` and `dmn-generator-rust`:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Root["Official OMG DMN TCK Suite (3,439 cases)"] --> CL2["Compliance Level 2 official test models (CL2)"]
    Root --> CL3["Compliance Level 3 official test models (CL3)"]
    Root --> Parity["100.00% 11-backend value parity<br/>(Interpreter, Direct/Portable Java, Rust, Spark SQL, Flink SQL, DuckDB SQL, Microsoft KQL, Kafka Streams, Generic & Typed gRPC)"]
```

- **11-backend TCK pass rate:** **3,439 / 3,439 (100.00%)** live execution across 10 backends (`34,390 / 34,390` passing outcomes, including DuckDB SQL live on embedded `jdbc:duckdb:`) plus **3,439 / 3,439 (100.00%)** native pure KQL lowering with live Docker Kustainer parity (`0` failures, `0` errors, `0` skipped, `0` SQL/KQL fallbacks), locked by `tools/verify_tck_ratchet.py`, `-Ptck,tck-flink`, `-Ptck,tck-kafka`, `-Ptck,tck-kql`, and `-Ptck,tck-duckdb`.
- **Additional verification layers:** `10,317 / 10,317` DMNIR → DMN `1.3`/`1.5`/`1.6` XML round-trip executions, mandatory Node.js `wasm_abi` CI & Playwright browser E2E, `FeelContinuousFuzzTest`, 16-thread concurrency & `ExternalJavaPolicy` isolation tests, calibrated JaCoCo coverage floors, live MCP stdio harness, and CI-tested adoption/Flink streaming examples. See the [TCK conformance record](../../tck-conformance.md).
