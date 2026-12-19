# Chapter 9 — Public API [IMPLEMENTATION-ALIGNED]

<!-- generated-toc:start -->
## Table of contents

- [9.1 Purpose](#contents-section-1)
- [9.2 API Design Principles](#contents-section-2)
- [9.3 Public API Modules](#contents-section-3)
- [9.4 Compiler API](#contents-section-4)
- [9.5 Compiler Options](#contents-section-5)
- [9.6 Compilation Result](#contents-section-6)
- [9.7 Diagnostics API](#contents-section-7)
- [9.8 Compiled Model API](#contents-section-8)
- [9.9 Decision Execution API](#contents-section-9)
- [9.10 Input API](#contents-section-10)
- [9.11 Result API](#contents-section-11)
- [9.12 Backend Generators](#contents-section-12)
- [9.13 Compilation Pipeline API [PROPOSED]](#contents-section-13)
- [9.14 Streaming Compilation API [PROPOSED]](#contents-section-14)
- [9.15 Incremental Compilation API [PROPOSED]](#contents-section-15)
- [9.16 Maven Plugin API [PROPOSED]](#contents-section-16)
- [9.17 CLI API (`dmnc`)](#contents-section-17)
- [9.18 IDE Integration](#contents-section-18)
- [9.19 Versioning Strategy](#contents-section-19)
- [9.20 API Compatibility Rules](#contents-section-20)
- [9.21 Example Complete Application](#contents-section-21)
- [9.22 Public API Summary](#contents-section-22)
<!-- generated-toc:end -->

> **Implementation Alignment Note:** Sections `9.1–9.12`, `9.17`, `9.18` (`dmn-lsp`), and `9.21` reflect the currently implemented Java and CLI APIs (`DmnCompiler`, `DmnCompiledModel`, `DmnRuntime`, `DmnDslCli`). Sections marked **`[PROPOSED]`** (`9.13–9.16`) describe planned future extensions that are not yet implemented in the repository.

<a id="contents-section-1"></a>
## 9.1 Purpose

The Public API defines the stable, zero-reflection integration boundary between host applications and the DMN Compiler Toolkit. Orchestrated via `io.finmsg.dmn.compiler.DmnCompiler`, `io.finmsg.dmn.compiler.DmnCompiledModel`, and `io.finmsg.dmn.runtime.DmnRuntime`, the public interface shields callers from compiler internals (VTD-XML parsing, ANTLR token trees, lowering passes, and AST optimizations).

The architecture separates:

-   internal compiler implementation (XML/DSL frontends, semantic passes, optimizer passes, Runtime IR lowering)
-   public developer-facing contracts (`DmnCompiler`, `DmnCompilerOptions`, `DmnCompilationResult`, `DmnCompiledModel`, `DmnRuntime`, `DmnEvaluationResult`)

The public API provides a simple abstraction:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Model["DMN / .decision Source"] --> API["DmnCompiler"] --> Exec["DmnCompiledModel / RuntimeOptimizedModel"]
```

------------------------------------------------------------------------

<a id="contents-section-2"></a>
## 9.2 API Design Principles

### 9.2.1 API-001 --- Simple Entry Point

The common use case requires minimal code using the implemented `DmnCompiler` facade:

```java
DmnSource source = new DmnSource(
    DmnSourceId.of(path.toUri().toString()),
    Files.readAllBytes(path)
);

DmnCompilationResult result = new DmnCompiler().compile(
    source,
    new FilesystemDmnModelResolver(path.getParent()),
    DmnCompilerOptions.optimized()
);

DmnCompiledModel model = result.compiledModel().orElseThrow();
```

------------------------------------------------------------------------
### 9.2.2 API-002 --- Hide Compiler Internals

Application code should never need to orchestrate internal stages directly:

```text
DmnModelLoader
DmnModelSetSemanticAnalyzer
RuntimeIrLowerer
DmnOptimizer
RuntimeIrOptimizer
```

Instead, `DmnCompiler` is the single-call public facade.

------------------------------------------------------------------------
### 9.2.3 API-003 --- Stable Contracts

Public interfaces evolve conservatively. Internal modules may change:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TB
    current["VTD-XML"] --> replacement["Different XML parser"]
```

without affecting host applications consuming `DmnCompiler`, `DmnCompiledModel`, or `DmnRuntime`.

------------------------------------------------------------------------
<a id="contents-section-3"></a>
## 9.3 Public API Modules

Implemented Maven modules exposing the public Java APIs:

-   `dmn-compiler` (`io.finmsg.dmn.compiler.*`): `DmnCompiler`, `DmnSource`, `DmnSourceId`, `DmnModelResolver`, `DmnCompilerOptions`, `DmnCompilationResult`, `DmnCompiledModel`, `DmnCompilerDiagnostic`, and the `dmnc` CLI (`io.finmsg.dmn.compiler.cli.DmnDslCli`).
-   `dmn-runtime` (`io.finmsg.dmn.runtime.*`): `DmnRuntime`, `DmnEvaluationResult`, `DmnTracedEvaluationResult`, `ExternalJavaPolicy`.
-   `dmn-runtime-ir` (`io.finmsg.dmn.ir.*`): Immutable `RuntimeModel`, `RuntimeOptimizedModel`, `RuntimeType`.
-   `dmn-ir-codec`: Portable DMNIR v1.0 serialization/deserialization (`DmnIrArtifactReader`).
-   Backend generator modules: `dmn-generator-java`, `dmn-generator-sparksql`, `dmn-generator-flinksql`, `dmn-generator-rust`, `dmn-grpc`.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Compiler["io.finmsg.dmn.compiler"] --> C1["DmnCompiler"]
    Compiler --> C2["DmnCompilerOptions"]
    Compiler --> C3["DmnCompilationResult"]
    Compiler --> C4["DmnCompiledModel"]
    Compiler --> C5["DmnCompilerDiagnostic"]
    Runtime["io.finmsg.dmn.runtime"] --> R1["DmnRuntime"]
    Runtime --> R2["DmnEvaluationResult"]
    Runtime --> R3["DmnTracedEvaluationResult"]
```

*(Note: A standalone `dmn-api` facade artifact decoupled from compiler implementation dependencies is a future packaging consideration, not a current module.)*

------------------------------------------------------------------------

<a id="contents-section-4"></a>
## 9.4 Compiler API

Main entry point (`io.finmsg.dmn.compiler.DmnCompiler`):

```java
public final class DmnCompiler {
    public DmnCompiler();

    public DmnCompilationResult compile(DmnSource root);
    public DmnCompilationResult compile(DmnSource root, DmnModelResolver resolver);
    public DmnCompilationResult compile(
        DmnSource root,
        DmnModelResolver resolver,
        DmnCompilerOptions options
    );
}
```

Example:

```java
DmnSource root = new DmnSource(
    DmnSourceId.of(modelPath.toUri().toString()),
    Files.readAllBytes(modelPath)
);

DmnCompilationResult result = new DmnCompiler().compile(
    root,
    new FilesystemDmnModelResolver(modelPath.getParent()),
    DmnCompilerOptions.optimized()
);
```

------------------------------------------------------------------------

<a id="contents-section-5"></a>
## 9.5 Compiler Options

Configuration is passed explicitly via the immutable `DmnCompilerOptions` record:

```java
public record DmnCompilerOptions(
    DmnModelLoadOptions modelLoadOptions,
    RuntimeModelMode runtimeModelMode
) {
    public static DmnCompilerOptions defaults();  // same as optimized()
    public static DmnCompilerOptions optimized(); // RuntimeModelMode.OPTIMIZED
    public static DmnCompilerOptions lowered();   // RuntimeModelMode.LOWERED
}
```

Example:

```java
DmnCompilerOptions options = DmnCompilerOptions.optimized();
```

------------------------------------------------------------------------

<a id="contents-section-6"></a>
## 9.6 Compilation Result

Compilation returns an immutable `DmnCompilationResult` record:

```java
public record DmnCompilationResult(
    DmnSourceId rootId,
    DmnModelLoadResult loadedModels,
    DmnModelSetSemanticResult semanticResult,
    Optional<RuntimeOptimizedModel> optimizedRuntimeModel,
    List<DmnCompilerDiagnostic> diagnostics
) {
    public boolean isSuccess();
    public boolean hasErrors();
    public Optional<DmnCompiledModel> compiledModel();
}
```

Usage:

```java
if (result.isSuccess()) {
    DmnCompiledModel model = result.compiledModel().orElseThrow();
    RuntimeOptimizedModel runtimeIr = result.optimizedRuntimeModel().orElseThrow();
}
```

------------------------------------------------------------------------

<a id="contents-section-7"></a>
## 9.7 Diagnostics API

Compiler diagnostics are structured, sorted records (`DmnCompilerDiagnostic`) carrying severity (`DmnDiagnosticSeverity`), compilation phase (`DmnCompilerPhase`), diagnostic code, message, origin (`DmnDiagnosticOrigin`), and optional source location.

```java
for (DmnCompilerDiagnostic diag : result.diagnostics()) {
    System.err.printf(
        "%s [%s] (%s): %s%n",
        diag.severity(),
        diag.code(),
        diag.phase(),
        diag.message()
    );
}
```

------------------------------------------------------------------------

<a id="contents-section-8"></a>
## 9.8 Compiled Model API

`DmnCompiledModel` is an immutable, thread-safe facade exposing model metadata, slot mappings, and name-based or Protobuf-native evaluation:

```java
public final class DmnCompiledModel {
    public String namespace();
    public String modelName();
    public CompiledModelMetadata metadata();
    public RuntimeOptimizedModel optimizedModel();
    public Map<String, Integer> inputSlots();
    public Map<String, Integer> decisionSlots();
    public Map<String, RuntimeType> inputTypes();
    public Map<String, RuntimeType> decisionTypes();

    public EvaluationResponse evaluate(EvaluationRequest request);
    public EvaluationResponse evaluateInputs(Map<String, Object> namedInputs);
    public Object evaluateDecision(String decisionName, Map<String, Object> namedInputs);
    public DmnNamedTracedResult evaluateWithTrace(Map<String, Object> namedInputs);
}
```

------------------------------------------------------------------------

<a id="contents-section-9"></a>
## 9.9 Decision Execution API

Two execution levels are provided:

1. **Named / Protobuf Facade (`DmnCompiledModel`)** — resolves input and decision names to slots automatically.
2. **Low-Level Slot Interpreter (`DmnRuntime`)** — executes `RuntimeModel` directly using integer value slots (with `ExternalJavaPolicy.denyAll()` by default):

```java
DmnRuntime runtime = new DmnRuntime();
DmnEvaluationResult eval = runtime.evaluate(runtimeModel, slotInputs);
DmnTracedEvaluationResult traced = runtime.evaluateWithTrace(runtimeModel, slotInputs);
```

Generated Java classes implement `io.finmsg.dmn.generator.java.GeneratedDecisionEngine`, exposing slot-indexed `Object[] evaluate(Object[] inputSlots)` and demand-driven `Object evaluateDecision(int resultSlot, Object[] inputSlots)`.

------------------------------------------------------------------------

<a id="contents-section-10"></a>
## 9.10 Input API

### 9.10.1 Named Map / Protobuf Inputs (`DmnCompiledModel`)

```java
Map<String, Object> inputs = Map.of(
    "Payment", Map.of(
        "Amount", new BigDecimal("150000"),
        "Currency", "USD"
    )
);
Object decisionValue = model.evaluateDecision("ReleaseAction", inputs);
```

### 9.10.2 Slot-Indexed Inputs (`DmnRuntime` & `GeneratedDecisionEngine`)

For minimal overhead, map input names to integer slots once via `model.inputSlots()`:

```java
int paymentSlot = model.inputSlots().get("Payment");
Object[] slots = new Object[model.optimizedModel().model().valueSlotCount()];
slots[paymentSlot] = paymentMap;
Object[] out = generatedEngine.evaluate(slots);
```

------------------------------------------------------------------------

<a id="contents-section-11"></a>
## 9.11 Result API

-   `DmnCompiledModel.evaluateInputs(...)` returns a Protobuf `EvaluationResponse` with named decision results and `executionTimeNanos`.
-   `DmnCompiledModel.evaluateWithTrace(...)` returns `DmnNamedTracedResult` with per-decision matched/selected rules and evaluated dependencies.
-   `DmnRuntime.evaluate(...)` returns `DmnEvaluationResult`:

```java
public record DmnEvaluationResult(RuntimeModel model, List<Object> slotValues) {
    public Object value(int slot);
    public Object decisionValue(int decisionId);
}
```

------------------------------------------------------------------------

<a id="contents-section-12"></a>
## 9.12 Backend Generators

Backends are invoked as dedicated generator modules consuming `RuntimeOptimizedModel` (or portable `.dmnir` v1.0 artifacts):

| Target | Module | Primary Entry Point |
| :--- | :--- | :--- |
| **Generated Java** | `dmn-generator-java` | `new DmnJavaGenerator().generate(optimizedModel, options)` |
| **Apache Spark SQL** | `dmn-generator-sparksql` | `new DmnSparkSqlGenerator().generate(optimizedModel, options)` |
| **Apache Flink SQL** | `dmn-generator-flinksql` | `new DmnFlinkSqlGenerator().generate(optimizedModel, options)` |
| **Rust / Arrow FFI / Wasm** | `dmn-generator-rust` | Rust CLI / generator crate consuming `.dmnir` |
| **gRPC Service** | `dmn-grpc` | Generic and typed gRPC decision serving |

------------------------------------------------------------------------

<a id="contents-section-13"></a>
## 9.13 Compilation Pipeline API [PROPOSED]

> **Status: Proposed / Not Implemented.** Currently, `DmnCompiler` runs the fixed load → semantic → lower → optimize pipeline; custom pluggable pipeline builders are a future extension.

Planned concept for advanced users needing custom pass composition:

```java
// Proposed future API (not implemented)
CompilerPipeline pipeline = PipelineBuilder.create()
    .xmlFrontend()
    .feelParser()
    .optimizer()
    .runtimeBuilder()
    .build();
```

------------------------------------------------------------------------

<a id="contents-section-14"></a>
## 9.14 Streaming Compilation API [PROPOSED]

> **Status: Proposed / Not Implemented.** Currently, `DmnSource` accepts in-memory `byte[]` payloads.

A future streaming overload (`InputStream`) is contemplated for large repository scanning and memory-bounded CI pipelines.

------------------------------------------------------------------------

<a id="contents-section-15"></a>
## 9.15 Incremental Compilation API [PROPOSED]

> **Status: Proposed / Not Implemented.** Currently, each `DmnCompiler.compile(...)` call compiles the root model and its resolved imports without a persistent cross-invocation cache.

A future `CompilationCache` / incremental compilation API is planned for large multi-model enterprise repositories.

------------------------------------------------------------------------

<a id="contents-section-16"></a>
## 9.16 Maven Plugin API [PROPOSED]

> **Status: Proposed / Not Implemented.** Currently, build-time code generation is invoked via the `dmnc` CLI or direct Java generator invocation in build/test steps; a dedicated `dmn-maven-plugin` artifact is not yet published.

Planned Maven integration:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Files["DMN / .decision Files"] --> Comp["DmnCompiler"] --> Java["DmnJavaGenerator"] --> Javac["javac"] --> App["Application"]
```

------------------------------------------------------------------------

<a id="contents-section-17"></a>
## 9.17 CLI API (`dmnc`)

The implemented CLI is `io.finmsg.dmn.compiler.cli.DmnDslCli` (packaged as the shaded `dmn-compiler-*-cli.jar`, usage name `dmnc`):

```bash
CLI="dmn-compiler/target/dmn-compiler-1.5.2-cli.jar"

java -jar "$CLI" check      model.decision [--strict] [--format text|json]
java -jar "$CLI" format     model.decision [--write|--check]
java -jar "$CLI" test       model.decision [--format text|json]
java -jar "$CLI" synthesize model.decision
java -jar "$CLI" inspect    model.decision|model.dmn|model.dmnir
java -jar "$CLI" eval       model.decision --input <json|@file> [--trace] [--format text|json]
java -jar "$CLI" diff       v1.decision v2.decision --dataset dataset.json [--format text|json]
java -jar "$CLI" compile    model.decision --out target/model.dmnir [--format text|json]
java -jar "$CLI" export     model.dmnir|model.decision --out target/xml [--dmn-version 1.6|1.5|1.3]
```

Common flags: `--format text|json`, `-I / --import-path <dir>`, `-V / --version`, `-h / --help`.

------------------------------------------------------------------------

<a id="contents-section-18"></a>
## 9.18 IDE Integration

-   **Implemented:** `dmn-lsp` provides a Language Server Protocol implementation for `.decision` models (diagnostics, hover, formatting, and schema tooling).
-   **Future:** Packaged IntelliJ plugin and VS Code marketplace extension built on top of `dmn-lsp` and `DmnCompiler` diagnostics.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    Editor["Editor"] --> LSP["dmn-lsp"] --> Comp["DmnCompiler & Diagnostics"]
```

------------------------------------------------------------------------

<a id="contents-section-19"></a>
## 9.19 Versioning Strategy

Public API follows semantic versioning (`MAJOR.MINOR.PATCH`):

-   **Major**: breaking changes
-   **Minor**: backward-compatible new features
-   **Patch**: bug fixes

------------------------------------------------------------------------

<a id="contents-section-20"></a>
## 9.20 API Compatibility Rules

Allowed in minor/patch releases:

-   Add new methods or overloads
-   Add new generator backends
-   Add new diagnostic codes

Breaking (major release only):

-   Remove public types or methods
-   Change method signatures
-   Change evaluation result semantics

------------------------------------------------------------------------

<a id="contents-section-21"></a>
## 9.21 Example Complete Application

```java
import io.finmsg.dmn.compiler.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class Application {
    public static void main(String[] args) throws Exception {
        Path modelPath = Path.of("examples/adoption-walkthrough/payment-release-v2.decision");
        DmnSource source = new DmnSource(
            DmnSourceId.of(modelPath.toUri().toString()),
            Files.readAllBytes(modelPath)
        );

        DmnCompilationResult result = new DmnCompiler().compile(
            source,
            new FilesystemDmnModelResolver(modelPath.getParent()),
            DmnCompilerOptions.optimized()
        );
        if (!result.isSuccess()) {
            throw new IllegalStateException("Compilation failed: " + result.diagnostics());
        }

        DmnCompiledModel model = result.compiledModel().orElseThrow();
        Object action = model.evaluateDecision("ReleaseAction", Map.of(
            "Payment", Map.of(
                "Amount", new BigDecimal("150000"),
                "Currency", "USD",
                "Channel", "INSTANT",
                "CountryRisk", "HIGH",
                "Sanctioned", false
            )
        ));
        System.out.println(action);
    }
}
```

------------------------------------------------------------------------

<a id="contents-section-22"></a>
## 9.22 Public API Summary

The public API provides:

-   single-call compiler facade (`DmnCompiler`)
-   immutable compilation results and structured diagnostics (`DmnCompilationResult`, `DmnCompilerDiagnostic`)
-   name-based, Protobuf-native, and slot-indexed execution (`DmnCompiledModel`, `DmnRuntime`, `GeneratedDecisionEngine`)
-   dedicated backend generators (Java, Spark SQL, Flink SQL, Rust/Wasm, gRPC)
-   `dmnc` CLI and `dmn-lsp` language server

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    File["DMN / .decision File"] --> API["DmnCompiler"] --> Res["DmnCompiledModel / Generators"]
```

The internal compiler remains free to evolve behind these contracts.

------------------------------------------------------------------------
