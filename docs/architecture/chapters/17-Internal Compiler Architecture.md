# Chapter 17 — Internal Compiler Architecture [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [17.1 Purpose](#contents-section-1)
- [17.2 Compiler Overview](#contents-section-2)
- [17.3 Compiler Context](#contents-section-3)
- [17.4 Compiler Pipeline](#contents-section-4)
- [17.5 Compiler Pass](#contents-section-5)
- [17.6 Pass Categories](#contents-section-6)
- [17.7 Pass Manager](#contents-section-7)
- [17.8 Pass Scheduling](#contents-section-8)
- [17.9 Pass Dependencies](#contents-section-9)
- [17.10 Compiler Phases](#contents-section-10)
- [17.11 Intermediate Representations](#contents-section-11)
- [17.12 Diagnostics Propagation](#contents-section-12)
- [17.13 Incremental Compilation](#contents-section-13)
- [17.14 Parallel Compilation](#contents-section-14)
- [17.15 Pass Metrics](#contents-section-15)
- [17.16 Pipeline Visualization](#contents-section-16)
- [17.17 Extension Points](#contents-section-17)
- [17.18 Failure Handling](#contents-section-18)
- [17.19 Compiler Observability](#contents-section-19)
- [17.20 Reference Pipeline](#contents-section-20)
- [17.21 Internal Package Layout](#contents-section-21)
- [17.22 Summary](#contents-section-22)
<!-- generated-toc:end -->

> **Implementation & Evolution Baseline:** The multi-pass pipeline (DMN XML & `.decision` DSL frontends, FEEL AST construction, whole-model semantic analysis, Runtime IR lowering, static optimization, portable `DMNIR v1.0`, interpreter tracing, policy diff, and Java/Spark SQL/Flink SQL/gRPC/LSP backends) is implemented across the **17 default Maven reactor modules** orchestrated by `dmn-compiler`, plus the standalone Rust/WebAssembly crate `dmn-generator-rust`. Advanced infrastructure features (dynamic external plugin passes and distributed compilation caches) remain future extensions.


<a id="contents-section-1"></a>
## 17.1 Purpose

The previous chapters describe the logical architecture of the DMN
Compiler Toolkit.

This chapter proposes internal compiler infrastructure that could implement that
architecture as the compiler facade and backend ecosystem mature.

The compiler is built as a configurable pipeline of independent compiler
passes. Each pass transforms one intermediate representation into
another or enriches an existing representation.

The goals of the internal architecture are:

-   modularity
-   deterministic execution
-   extensibility
-   incremental compilation
-   parallel execution
-   comprehensive diagnostics
-   observability
-   testability

------------------------------------------------------------------------

<a id="contents-section-2"></a>
## 17.2 Compiler Overview

The compiler is organized as a pipeline.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    xml["DMN XML"] --> frontend["XML Frontend"]
    frontend --> semantic["Semantic Model"]
    semantic --> pm["Compiler Pass Manager"]
    pm --> p1["Pass 1"]
    pm --> p2["Pass 2"]
    pm --> pn["Pass N"]
    p1 --> ir["Runtime IR"]
    p2 --> ir
    pn --> ir
    ir --> codegen["Code Generator"]
```

The **Pass Manager** orchestrates the complete compilation process.

------------------------------------------------------------------------

<a id="contents-section-3"></a>
## 17.3 Compiler Context

Compilation state is maintained in a single immutable context.

```java
public interface CompilerContext {
    SemanticModel semanticModel();
    FeelAstRepository astRepository();
    RuntimeModel runtimeModel();
    DiagnosticCollector diagnostics();
    CompilerConfiguration configuration();
}
```

The context is passed to compiler passes.

Compiler passes must never access global state.

------------------------------------------------------------------------
### 17.3.1 Why a Compiler Context?

Without a context:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    cp["CompilerPass"] --> gv["Global Variables"]
    gv --> st["Singletons"]
    st --> hd["Hidden Dependencies"]
```

With a context:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    ctx["CompilerContext"] --> ed["Explicit Dependencies"]
    ed --> de["Deterministic Execution"]
```

------------------------------------------------------------------------

<a id="contents-section-4"></a>
## 17.4 Compiler Pipeline

The compiler executes a sequence of passes.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    xml["XML Reader"] --> val["Validate Model"]
    val --> feel["Parse FEEL"]
    feel --> types["Resolve Types"]
    types --> refs["Resolve References"]
    refs --> dep["Dependency Graph"]
    dep --> fold["Constant Folding"]
    fold --> inline["Inlining"]
    inline --> rt["Runtime Builder"]
    rt --> gen["Java Generator"]
```

Each stage has exactly one responsibility.

------------------------------------------------------------------------

<a id="contents-section-5"></a>
## 17.5 Compiler Pass

Every compiler pass implements a common interface.

```java
public interface CompilerPass {
    String name();
    CompilerPhase phase();

    void execute(
        CompilerContext context
    );
}
```

Characteristics:
-   stateless
-   deterministic
-   independently testable
-   reusable
------------------------------------------------------------------------

<a id="contents-section-6"></a>
## 17.6 Pass Categories

Compiler passes fall into several categories.

### Validation
Examples:
-   duplicate IDs
-   duplicate names
-   XML consistency
------------------------------------------------------------------------
### Analysis
Examples:
-   type inference
-   dependency graph
-   symbol resolution
------------------------------------------------------------------------
### Optimization
Examples:
-   constant folding
-   inlining
-   dead decision elimination

------------------------------------------------------------------------
### Transformation
Examples:
-   Runtime IR generation
-   Java generation
-   Rust generation
------------------------------------------------------------------------
<a id="contents-section-7"></a>
## 17.7 Pass Manager

The Pass Manager coordinates execution.

```java
public interface PassManager {
    void register(
        CompilerPass pass
    );

    void execute(
        CompilerContext context
    );
}
```

Responsibilities:
-   ordering
-   diagnostics
-   timing
-   metrics
-   dependency checking
------------------------------------------------------------------------
<a id="contents-section-8"></a>
## 17.8 Pass Scheduling

Passes execute in dependency order.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    rt["Resolve Types"] --> cf["Constant Folding"]
    cf --> inl["Inlining"]
```

Invalid ordering:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    inl["Inlining"] --> rt["Resolve Types"]
```

because type information is required first.

The Pass Manager validates scheduling rules.

------------------------------------------------------------------------

<a id="contents-section-9"></a>
## 17.9 Pass Dependencies

Each pass declares its prerequisites.

Example:

```java
public interface CompilerPass {
    Set<Class<?>> requires();
}
```

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    inl["Inlining"] -- requires --> cf["Constant Folding"]
```

The Pass Manager constructs a dependency graph.

------------------------------------------------------------------------

<a id="contents-section-10"></a>
## 17.10 Compiler Phases

The compiler groups passes into phases.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    fe["Frontend"] --> val["Validation"]
    val --> an["Analysis"]
    an --> opt["Optimization"]
    opt --> low["Lowering"]
    low --> gen["Generation"]
```

Phases simplify diagnostics and tooling.

------------------------------------------------------------------------

<a id="contents-section-11"></a>
## 17.11 Intermediate Representations

The compiler operates on three primary representations.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    sm["Semantic Model"] --> feel["FEEL AST"]
    feel --> ir["Runtime IR"]
```

Each representation is immutable.

Compiler passes replace representations rather than mutating them.

------------------------------------------------------------------------

<a id="contents-section-12"></a>
## 17.12 Diagnostics Propagation

Compiler passes report diagnostics through the context.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    p["Compiler Pass"] --> dc["Diagnostic Collector"]
    dc --> cr["Compilation Result"]
```

Passes never print directly to the console.

------------------------------------------------------------------------

<a id="contents-section-13"></a>
## 17.13 Incremental Compilation

Large repositories benefit from incremental builds.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    dmn["Traffic.dmn"] -- changed --> comp["Compile"]
    comp --> ir["Runtime IR"]
```

Unchanged models reuse cached artifacts.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    dmn["Customer.dmn"] -- unchanged --> cache["Cache"]
    cache --> reuse["Reuse (Artifacts)"]
```

The Pass Manager determines which passes must be rerun.

------------------------------------------------------------------------

<a id="contents-section-14"></a>
## 17.14 Parallel Compilation

Independent models can compile simultaneously.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    ma["Model A"] --> t1["Thread 1"]
    mb["Model B"] --> t2["Thread 2"]
    mc["Model C"] --> t3["Thread 3"]
```

Compiler passes remain thread-safe by avoiding mutable shared state.

------------------------------------------------------------------------

<a id="contents-section-15"></a>
## 17.15 Pass Metrics

Each pass records execution statistics.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    pass["Pass: Resolve Types"]
    pass --> m1["Time: 12 ms"]
    pass --> m2["Diagnostics: 0"]
    pass --> m3["Objects Allocated: 2,300"]
```

Metrics help identify performance bottlenecks.

------------------------------------------------------------------------

<a id="contents-section-16"></a>
## 17.16 Pipeline Visualization

The compiler can expose its execution graph.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    val["Validate"] --> feel["Parse FEEL"]
    feel --> types["Resolve Types"]
    types --> opt["Optimize"]
    opt --> rt["Runtime Builder"]
    rt --> gen["Java Generator"]
```

Useful for:
-   debugging
-   documentation
-   IDE integration
------------------------------------------------------------------------
<a id="contents-section-17"></a>
## 17.17 Extension Points

New compiler passes can be added without modifying existing code.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    ep["Existing Pipeline"] --> inp["Insert New Pass (Extension)"]
    inp --> cp["Continue Pipeline"]
```

Typical extensions:
-   custom optimization
-   static analysis
-   code quality checks
-   company-specific validations
------------------------------------------------------------------------
<a id="contents-section-18"></a>
## 17.18 Failure Handling

Compilation stops when a phase produces fatal diagnostics.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    rt["Resolve Types"] --> err["Fatal Diagnostic (ERROR)"]
    err --> stop["Compilation Stops"]
```

Warnings and informational diagnostics do not stop compilation.

------------------------------------------------------------------------

<a id="contents-section-19"></a>
## 17.19 Compiler Observability

The compiler emits structured events during execution.

Example:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    ps["PassStarted"] --> pf["PassFinished"]
    pf --> oa["OptimizationApplied"]
    oa --> cf["CompilationFinished"]
```

These events can feed logging, profiling, or IDE integrations without
coupling the compiler to a specific logging framework.

------------------------------------------------------------------------

<a id="contents-section-20"></a>
## 17.20 Reference Pipeline

The default pipeline for Version 1.0 is:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    xml["XML Reader"] --> sv["Structural Validation"]
    sv --> smc["Semantic Model Construction"]
    smc --> fp["FEEL Parsing"]
    fp --> rr["Reference Resolution"]
    rr --> ti["Type Inference"]
    ti --> dgc["Dependency Graph Construction"]
    dgc --> dtv["Decision Table Validation"]
    dtv --> cf["Constant Folding"]
    cf --> es["Expression Simplification"]
    es --> dde["Dead Decision Elimination"]
    dde --> di["Decision Inlining"]
    di --> rir["Runtime IR Generation"]
    rir --> bg["Backend Generation"]
```

Future releases may add passes, but existing pass contracts should
remain stable.
------------------------------------------------------------------------

<a id="contents-section-21"></a>
## 17.21 Internal Package Layout

A recommended package organization is:

```text
io.finmsg.dmn.compiler
    Compiler
    CompilerContext
    CompilerConfiguration
    PassManager
    CompilerPass
    CompilerPhase
    CompilerPipeline
    CompilerMetrics
    DiagnosticCollector
    pipeline/
    pass/
        validation/
        analysis/
        optimization/
        lowering/
        generation/
    context/
    metrics/
    diagnostics/
```

This mirrors the logical architecture while keeping the implementation
modular.

------------------------------------------------------------------------

<a id="contents-section-22"></a>
## 17.22 Summary

The internal compiler architecture provides:

-   a deterministic execution pipeline
-   explicit pass dependencies
-   immutable intermediate representations
-   incremental and parallel compilation
-   extensible compiler passes
-   comprehensive diagnostics
-   structured observability

The result is a compiler framework that can evolve over time without
disrupting existing functionality or backend generators.

------------------------------------------------------------------------
