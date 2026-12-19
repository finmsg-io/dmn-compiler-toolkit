# Chapter 26 — Observability and Supportability [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [26.1 Purpose and Observability Philosophy](#contents-section-1)
- [26.2 Compilation Telemetry and Phase Profiling](#contents-section-2)
- [26.3 Runtime Evaluation Tracing and Metrics](#contents-section-3)
- [26.4 Provenance Manifests and Supportability Artifacts](#contents-section-4)
<!-- generated-toc:end -->

<a id="contents-section-1"></a>
## 26.1 Purpose and Observability Philosophy

This chapter defines the observability architecture, performance profiling hooks, audit tracing, and supportability artifacts of the DMN Compiler Toolkit. The design adheres to a **Zero-Overhead Default Principle**: when observability is disabled, execution paths incur zero telemetry allocation or synchronization penalty.

<a id="contents-section-2"></a>
## 26.2 Compilation Telemetry and Phase Profiling

During model compilation, the compiler tracks structured phase timings and model cardinality metrics:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    subgraph CompilationPipeline["Compiler Execution Pipeline"]
        P1["Phase 1: Source Resolution & XML Parsing"]
        P2["Phase 2: FEEL AST Lexing & Parsing"]
        P3["Phase 3: Whole-Model Semantic Analysis"]
        P4["Phase 4: Runtime IR Lowering & Optimization"]
        P5["Phase 5: Java Code Generation"]
    end
    subgraph MetricsCollector["CompilationMetrics Collector"]
        TIME["Phase Duration Timers (Nanoseconds)"]
        COUNTS["Element Counters (Decisions, Rules, AST Nodes)"]
        DIAG["Diagnostic Severity Histogram (Info / Warn / Error)"]
    end
    subgraph ManifestOutput["Compilation Manifest Artifact"]
        REPORT["Machine-Readable Compilation Summary"]
    end
    P1 --> TIME
    P2 --> TIME
    P3 --> TIME
    P4 --> TIME
    P5 --> TIME
    P1 --> COUNTS
    P3 --> COUNTS
    P4 --> COUNTS
    P1 --> DIAG
    P2 --> DIAG
    P3 --> DIAG
    P4 --> DIAG
    P5 --> DIAG
    TIME --> REPORT
    COUNTS --> REPORT
    DIAG --> REPORT
```

### Measured Compilation Metrics
- **Phase Duration**: Wall-clock and CPU time spent in XML extraction, FEEL parsing, semantic analysis, optimizer passes, and code emission.
- **Model Cardinality**: Number of resolved DMN files, decisions, business knowledge models (BKMs), decision tables, input data nodes, and total rule rows.
- **Diagnostic Counts**: Total warnings, errors, and informational notices emitted per phase.

<a id="contents-section-3"></a>
## 26.3 Runtime Evaluation Tracing and Policy Explainability

For decision explainability, auditing, and policy-change verification, `dmn-runtime` and `dmn-compiler` provide opt-in, zero-overhead-when-disabled execution tracing:

- **Runtime Tracing API (`DmnRuntime.evaluateWithTrace`):** Returns `DmnTracedEvaluationResult(result, trace)` preserving the exact result of `DmnRuntime.evaluate(...)`. Each `DmnDecisionTrace` records stable `decisionId`, `result`, `overridden`, **both `matchedRuleIndices` and `selectedRuleIndices`** (distinguishing predicate matches from hit-policy selection under `FIRST` / `PRIORITY`), `usedDefaultOutput`, and **dynamically evaluated dependencies** (distinct from the static DRG).
- **Named Compiler, CLI & MCP Surfaces:** `DmnCompiledModel.evaluateWithTrace(...)` maps traces back to decision names, consumed by `dmnc eval --trace`, MCP `dmn_evaluate(trace=true)`, and bounded policy replay diff (`DmnPolicyDiff`, `dmnc diff`, `dmn_diff_policy`).
- **Zero-Overhead Default:** Normal `DmnRuntime.evaluate(...)` passes a `null` trace collector so disabled tracing incurs zero trace allocation.

<a id="contents-section-4"></a>
## 26.4 Provenance Manifests and Supportability Artifacts

To enable deterministic support and bug reproducibility, compiled models and generated classes embed a provenance metadata block:

1. **Compiler Identification**: Exact version string, commit hash, and build timestamp.
2. **Source Fingerprints**: Cryptographic SHA-256 hashes of all input DMN models.
3. **Compiler Options**: Exact optimization flags, target JDK release, and package configurations used during code generation.
4. **Reproducibility CLI Command**: Exact command-line invocation required to recreate the identical compilation artifact.

