# `dmn-compiler`

Public compiler facade and resolver-independent model loading boundary for the DMN Compiler Toolkit.

## Key Assets

- **`DmnCompiler`**: Supported one-call facade executing the complete compilation pipeline: XML reading, FEEL parsing, semantic analysis, diagnostic aggregation, and Runtime IR lowering/optimization.
- **`DmnModelResolver`**: Transitive model loader (`InMemoryDmnModelResolver`) resolving cross-model XML imports by namespace and location.
- **`DmnCompilerDiagnostic`**: Structured, phase-aware diagnostic contract aggregating errors and warnings across all stages.

## Usage

```java
DmnSource source = new DmnSource(new DmnSourceId(URI.create("urn:model")), xmlBytes);
DmnCompilationResult result = new DmnCompiler().compile(source);
RuntimeModel model = result.optimizedRuntimeModel().orElseThrow().model();
```

## Standalone CLI (`DmnDslCli`) & GraalVM Native Image (`dmnc`)

Building `dmn-compiler` produces a runnable shaded CLI JAR at `dmn-compiler/target/dmn-compiler-<version>-cli.jar` supporting `check`, `format`, `test`, `compile`, and `export` (`--format text|json`).

To compile the CLI into a zero-JDK native executable (`dmnc` / `dmnc.exe`) with GraalVM CE JDK 25+:

```bash
mvn -pl dmn-compiler -am -Pnative-cli -DskipTests package
python tools/verify_dmnc_parity.py --dmnc dmn-compiler/target/dmnc --zero-jdk
```

`dmn-compiler` packages `META-INF/native-image/io.finmsg.dmn/dmn-compiler/` metadata enforcing `--no-fallback` (verified by `DmncNativeMetadataTest`). See the [GraalVM Native Image & `dmnc` CLI Guide](../docs/guides/graalvm-native-guide.md) for prerequisites, direct `native-image` flags, and 3-OS CI builds.
