# GraalVM Native Image & Standalone `dmnc` CLI Guide

This guide covers building, verifying, and using **GraalVM Native Image** binaries with the DMN Compiler Toolkit:

1. **Standalone zero-JDK `dmnc` CLI (`dmn-compiler`, `R14-04`)** — compiles `DmnDslCli` into a single native executable (`dmnc` / `dmnc.exe`) that runs on machines with **no JDK installed**.
2. **Downstream `dmn-generator-java` native executables (`dmn-runtime`, `R14-03`)** — ships built-in `META-INF/native-image/` reachability metadata so Java services embedding compiled DMN engines build cleanly with `native-image` and zero manual reflection tracing.

---

## 1. Architecture & Zero-Reflection Foundation

Per [ADR-0013](../architecture/adr/adr-0013-no-reflection-in-generated-code.md), generated Java engines and core `DmnRuntime` evaluation (FEEL expressions, decision tables, records, collections, temporals) perform **zero reflection**. The only reflective entry point in `dmn-runtime` is opt-in `DmnRuntime.invokeExternalJava`, which is denied by default via `ExternalJavaPolicy.denyAll()`.

Both modules ship standard GraalVM reachability descriptors directly inside their JARs:

| Module | Packaged Metadata | Purpose |
| --- | --- | --- |
| `dmn-runtime` | `META-INF/native-image/io.finmsg.dmn/dmn-runtime/native-image.properties` & `reachability-metadata.json` | Build-time initialization for `io.finmsg.dmn.ir` & `io.finmsg.dmn.runtime`; explicit metadata for `ExternalJavaPolicy`, `RuntimeContextValue`, `RuntimeRangeValue` |
| `dmn-compiler` | `META-INF/native-image/io.finmsg.dmn/dmn-compiler/native-image.properties` & `reachability-metadata.json` | Enforces `--no-fallback`, build-time `org.slf4j` init, and `DmnDslCli` entrypoint reachability |

---

## 2. Prerequisites

### GraalVM CE JDK 25+

Install **GraalVM Community Edition JDK 25** (with `native-image`):

- **Linux / macOS (SDKMAN):**

  ```bash
  sdk install java 25-graalce
  sdk use java 25-graalce
  native-image --version
  ```

- **Windows:**
  1. Download GraalVM CE JDK 25 for Windows `x64` from the GraalVM releases page and set `JAVA_HOME` + `%JAVA_HOME%\bin` on `PATH`.
  2. Install **Visual Studio Build Tools** with the *Desktop development with C++* workload and run `native-image` / Maven from the **x64 Native Tools Command Prompt**.
- **Linux C toolchain:** `gcc`, `glibc-devel` / `libc6-dev`, `zlib1g-dev`.
- **macOS C toolchain:** Xcode Command Line Tools (`xcode-select --install`).

---

## 3. Building Standalone `dmnc` Locally

### Option A — Maven `native-cli` profile (recommended)

```bash
mvn -pl dmn-compiler -am -Pnative-cli -DskipTests package
```

This invokes `org.graalvm.buildtools:native-maven-plugin` with `--no-fallback` and `-O2`, producing `dmn-compiler/target/dmnc` (or `dmn-compiler\target\dmnc.exe` on Windows).

### Option B — Direct `native-image` from the shaded CLI JAR

```bash
# 1. Build the shaded CLI JAR
mvn -pl dmn-compiler -am -DskipTests package

# 2. Compile to a native executable directly
native-image \
  --no-fallback \
  -O2 \
  --initialize-at-build-time=org.slf4j \
  -H:+ReportExceptionStackTraces \
  -jar dmn-compiler/target/dmn-compiler-*-cli.jar \
  -o dmn-compiler/target/dmnc
```

---

## 4. Using `dmnc` (Zero-JDK CLI)

`dmnc` exposes the exact same command surface, JSON schema, and exit codes (`0` = ok, `1` = compile/validation/test failure, `2` = usage error) as `java -jar dmn-compiler-*-cli.jar`:

```bash
# Validate syntax, cross-file imports, types, and embedded FEEL
dmnc check examples/data-quality-adoption/payment-quality-check.decision --format json

# Comment-preserving canonical format (idempotent)
dmnc format examples/data-quality-adoption/payment-quality-check.decision --write

# Execute inline `test "..."` blocks
dmnc test examples/data-quality-adoption/payment-quality-check.decision --format json

# Compile portable DMNIR v1.0 artifact + canonical SHA-256 digest
dmnc compile examples/data-quality-adoption/payment-quality-check.decision \
  --out target/payment-quality.dmnir --format json

# Export standards-conforming DMN 1.6 (or 1.5 / 1.3) XML
dmnc export examples/data-quality-adoption/payment-quality-check.decision \
  --out target/dmn-xml --dmn-version 1.6 --format json
```

---

## 5. Verifying JVM-vs-Native Parity & Zero-JDK Execution

Run the automated 11-command parity & latency verifier (`tools/verify_dmnc_parity.py`):

```bash
python tools/verify_dmnc_parity.py \
  --dmnc dmn-compiler/target/dmnc \
  --zero-jdk \
  --report dmn-compiler/target/dmnc-parity.json \
  --checksums dmn-compiler/target/dmnc.checksums.txt
```

What this verifies:
- `check --format json` produces identical exit code (`0`) and JSON output.
- `format` produces byte-identical stdout.
- `test --format json` produces identical test results (`3/3` on the adoption example).
- `compile` produces **byte-identical `.dmnir` files** and **identical canonical SHA-256 digests**.
- `export --dmn-version 1.6` produces **byte-identical `.dmn` XML files**.
- `synthesize`, `init --target kql`, `lint`, `diff --dataset`, and `counterfactual` produce **identical JSON outputs** and exit codes.
- Unknown commands return exit code `3`; broken models return exit code `2` (`dmn.outcome/1`).
- SHA-256-checksummed 3-OS release archives (`dmnc-linux-x86_64.tar.gz`, `dmnc-macos-arm64.tar.gz`, `dmnc-windows-x86_64.zip`) are built and attached automatically in `publish-release.yml`.
- `--zero-jdk` unsets `JAVA_HOME` and strips all JDK/GraalVM entries from `PATH` when invoking `dmnc`, proving zero host JDK dependency.

*(Without GraalVM installed locally, you can validate the verifier harness itself with `python tools/verify_dmnc_parity.py --self-check`.)*

---

## 5b. Lightweight GraalVM Native gRPC Sidecar (`dmn-grpc-native`, `R15-04b`)

`dmn-grpc` packages a standalone shaded sidecar JAR (`dmn-grpc-<version>-sidecar.jar`, main class `io.finmsg.dmn.grpc.DmnGrpcSidecarMain`) that serves one or more `.decision`, `.dmn`, or portable `.dmnir` models over Netty HTTP/2 gRPC (`DmnEvaluationService`) with default-deny `ExternalJavaPolicy`:

```bash
# 1. Build the shaded sidecar JAR
mvn -pl dmn-grpc -am -DskipTests package

# 2. Run on JVM or collect GraalVM reachability metadata via built-in --self-test
java -agentlib:native-image-agent=config-merge-dir=dmn-grpc/target/native-agent-config \
  -jar dmn-grpc/target/dmn-grpc-1.7.0-sidecar.jar \
  --model examples/pattern-catalog/payment-routing-and-fees.decision \
  --self-test

# 3. Compile the standalone native gRPC sidecar (--no-fallback)
native-image --no-fallback -O2 --initialize-at-build-time=org.slf4j \
  -H:ConfigurationFileDirectories=dmn-grpc/target/native-agent-config \
  -jar dmn-grpc/target/dmn-grpc-1.7.0-sidecar.jar \
  -o dmn-grpc/target/dmn-grpc-native

# 4. Serve a DMN model (or portable .dmnir) with zero JDK
./dmn-grpc-native --model examples/pattern-catalog/payment-routing-and-fees.decision --port 50051
```

`.github/workflows/native-cli.yml` (`build-dmn-grpc-native` job) automates steps 1–3 and verifies zero-JDK loopback HTTP/2 execution (`env -i PATH="/usr/bin:/bin" dmn-grpc-native --model ... --self-test`).

---

## 6. Embedding `dmn-generator-java` Engines in Native Applications

Downstream Spring Boot, Quarkus, Micronaut, or plain Java applications that depend on `io.finmsg.dmn:dmn-runtime` and compile generated Java decision engines with `native-image` automatically pick up `dmn-runtime`'s packaged `META-INF/native-image/` descriptors:

```xml
<dependency>
    <groupId>io.finmsg.dmn</groupId>
    <artifactId>dmn-runtime</artifactId>
    <version>1.7.0</version>
</dependency>
```

- **Default policy (`ExternalJavaPolicy.denyAll()`):** No extra reflection configuration is required.
- **Approved external Java calls:** If your host explicitly approves a target method via `ExternalJavaPolicy.allowOnly(...)`, register that target class and method in your application's own `META-INF/native-image/.../reachability-metadata.json`.

---

## 7. Automated 3-OS CI Builds

The GitHub Actions workflow `.github/workflows/native-cli.yml` builds, parity-verifies (`--zero-jdk`), checksums (`SHA-256` & `SHA-512`), and uploads `dmnc` archives for:

- **Linux `x86_64`** (`dmnc-linux-x86_64.tar.gz`)
- **macOS `arm64`** (`dmnc-macos-arm64.tar.gz`)
- **Windows `x86_64`** (`dmnc-windows-x86_64.zip`)

Trigger it manually via **Actions → Native CLI (dmnc) 3-OS Build & Parity → Run workflow**, or automatically on release tags (`v*`) and PRs touching `dmn-compiler/`, `dmn-runtime/`, or `dmn-frontend-dsl/`.

---

## 8. Deferred Scope

- C-ABI shared libraries (`libdmnruntime.so` via `@CEntryPoint`) are intentionally deferred beyond `1.5.0`.
