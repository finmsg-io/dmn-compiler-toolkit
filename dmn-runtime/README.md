# `dmn-runtime`

Deterministic process-local interpreter for executable `RuntimeModel` IR.

## Key Assets

- **`DmnRuntime`**: Evaluates slot maps, lexical frames, FEEL built-in functions, and decision table hit policies (`UNIQUE`, `FIRST`, `COLLECT`, `RULE ORDER`, `OUTPUT ORDER`).
- **Zero Framework Dependencies**: Evaluates decisions without dependencies on XML parsers, ANTLR, or Protobuf reflection.
- **Spec Conformance**: Self-verified across all **3,437 / 3,437** pinned official OMG DMN TCK CL2/CL3 cases (100.00%, revision `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`). See the [TCK Conformance Record](../docs/tck-conformance.md).

## Usage

```java
DmnEvaluationResult result = new DmnRuntime().evaluate(runtimeModel, inputs);
Object value = result.value(decision.resultSlot());
```

## External Java execution policy

Model-defined Java calls are denied by default, including calls through the
two-argument `DmnRuntime.invokeExternalJava` helper. Denial throws
`ExternalJavaDeniedException` with an `EXTERNAL_JAVA_DENIED:` diagnostic before
resolving target or parameter classes. This changes the previous unrestricted
default. Hosts must explicitly approve each class and signature they require:

```java
var policy = ExternalJavaPolicy.allowOnly(Set.of(
    new ExternalJavaPolicy.Method("java.lang.Math", "max(double,double)")));
var runtime = new DmnRuntime(policy);
```

Class and signature strings are trimmed; internal signature whitespace remains
significant. `unrestrictedTrustedUse()` is an explicit compatibility option for
trusted models. An approved method has its normal Java effects; this policy does
not sandbox the method's implementation. Policies are immutable and owned by the
runtime instance, with no process-wide mutable authorization state.

See the [cross-backend policy trace](../docs/dev/slices/security-correctness-hardening-task-2026-10-24.md#1-external-java-function-policy-highest-priority)
for generated code, Spark folding, fallback, and gRPC boundaries.

## GraalVM Native Image AOT Metadata

`dmn-runtime` packages `META-INF/native-image/io.finmsg.dmn/dmn-runtime/native-image.properties` and `reachability-metadata.json` (verified by `NativeImageMetadataTest`) so downstream applications embedding `dmn-generator-java` engines compile cleanly with GraalVM `native-image` without manual reflection tracing. See the [GraalVM Native Image & `dmnc` CLI Guide](../docs/guides/graalvm-native-guide.md).
