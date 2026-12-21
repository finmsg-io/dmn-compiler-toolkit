# End-to-End Decision Tutorial: Author, Test, Tune, Generate DMN, Compile & Run (`v1.7.0`)

Last reviewed: 2026-12-21 (`v1.7.0`)

This end-to-end tutorial walks decision authors, platform engineers, and AI-assisted teams through the complete **DMN Compiler Toolkit `v1.7.0`** lifecycle from scratch to production:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    Init["1. Scaffold (dmnc init --target)"] --> Author["2. Author .decision (VS Code / MCP)"]
    Author --> Test["3. Test & Synthesize Data"]
    Test --> Tune["4. Prove & Tune (OR-Tools CP-SAT)"]
    Tune --> Export["5. Export DMN 1.6 XML & Compile"]
    Export --> Run["6. Run (Java / gRPC / KQL / Spark / Flink / Kafka / WASM)"]
```

---

## Prerequisites

- **JDK 25+** (`java` on `PATH` or `JAVA_HOME`)
- **FinMsg DMN Compiler Toolkit `1.7.0`** CLI & server JARs (built once from source or downloaded from GitHub Releases):

```bash
# Build CLI, LSP/MCP server, gRPC sidecar, and optional OR-Tools verifier JARs
mvn -pl dmn-compiler,dmn-lsp,dmn-grpc,dmn-verifier-ortools,dmn-generator-kql -am -DskipTests package

# Optional: install the VS Code extension (Windows / Linux & macOS)
# .\scripts\install-vscode-plugin.ps1
# ./scripts/install-vscode-plugin.sh
```

Set a convenient shell alias for the CLI (or use the zero-JDK GraalVM native `dmnc` binary):

```bash
CLI="java -jar dmn-compiler/target/dmn-compiler-1.7.0-cli.jar"
```

---

## 1. Scaffold a Multi-Target Project & Check Environment Health

Bootstrap a runnable project with pinned `1.7.0` coordinates, sample `v1`/`v2` policies, a strict `fixture/v1` dataset, a `dmn-build.json` profile, and starter files for your target runtime (`dmnir`, `kafka`, `spark`, `flink`, `kql`, `rust`, or `wasm`):

```bash
# Scaffold a starter project (swap --target to kafka, spark, flink, kql, rust, or wasm)
$CLI init ./payment-policy --name PaymentApproval --target kql --format json
$CLI doctor ./payment-policy
```

`dmnc init` creates:
- `payment-policy/model/policy-v1.decision` (baseline policy with inline test)
- `payment-policy/model/policy-v2.decision` (policy revision with threshold change)
- `payment-policy/fixtures/cases.fixture.json` (strict `fixture/v1` regression suite)
- `payment-policy/dmn-build.json` (`build-profile/v1` manifest)
- Target starter files (e.g., `kql/deploy-kql-function.kql`, `spark/run-spark-sql.py`, `flink/run-flink-sql.sql`, `kafka/DecisionEnrichmentTopology.java`, `rust/Cargo.toml`, or `web/run-wasm.mjs`)

---

## 2. Author `.decision` in VS Code (LSP 3.17)

Install the VS Code extension (`editors/vscode`, backed by `dmn-lsp-1.7.0-server.jar`) and reload VS Code:

```powershell
# Windows (PowerShell)
.\scripts\install-vscode-plugin.ps1
```

```bash
# Linux / macOS
./scripts/install-vscode-plugin.sh
```

*(Optional `settings.json`: `"dmn.serverJar"` to pin a JAR, `"dmn.serverBinary"` for a zero-JDK native `dmn-lsp`, and `"dmn.targetProfile": "kql"` — or `"sparksql"`, `"flinksql"`, `"rust"`, `"wasm"` — for non-blocking editor preflight diagnostics.)*

Open `payment-policy/model/policy-v1.decision` and author a multi-decision policy with a BKM and inline tests:

```decision
model "PaymentApproval"
namespace "urn:finmsg:paymentapproval:v1"
id "paymentapproval_v1"

input Amount: number
input CustomerTier: string

bkm EffectiveLimit(tier: string): number =
  if tier = "VIP" then 50000 else 10000

decision RiskTier: string
  requires Amount, CustomerTier
  table first {
    when Amount: number | CustomerTier: string => result: string
    | > 50000 | - | => "CRITICAL"
    | <= 10000 | "STANDARD" | => "LOW"
    | <= 50000 | "VIP" | => "LOW"
    | <= 50000 | "STANDARD" | => "MEDIUM"
  }

decision ApprovalAction: string
  requires RiskTier
  table first {
    when RiskTier: string => result: string default "MANUAL_REVIEW"
    | "LOW" | => "AUTO_APPROVE"
    | "CRITICAL" | => "ESCALATE"
    | - | => "MANUAL_REVIEW"
  }

test "Small standard payment auto-approves" {
  given Amount = 5000
  given CustomerTier = "STANDARD"
  expect RiskTier = "LOW"
  expect ApprovalAction = "AUTO_APPROVE"
}

test "Borderline standard payment requires manual review" {
  given Amount = 15000
  given CustomerTier = "STANDARD"
  expect RiskTier = "MEDIUM"
  expect ApprovalAction = "MANUAL_REVIEW"
}
```

### Key VS Code Authoring & Live Preview Features

| Feature | How to trigger in VS Code |
| --- | --- |
| **Live cross-file diagnostics & quick fixes** | Edit an imported BKM without saving (resolved via `OverlayDmnModelResolver`); press `Ctrl+.` / `Cmd+.` to auto-declare missing inputs. |
| **BKM signature help, references & rename** | Type `EffectiveLimit(` for parameter hints; press `Shift+F12` (References) or `F2` (Safe Rename across open files). |
| **Read-only DRG preview** | Click the **Decision Graph** icon (`DMN: Show Decision Graph (DRG) Preview`) and click any node to jump to source. |
| **Live KQL / Spark SQL / Flink SQL Preview** | Click the **`<>` (DMN: Preview KQL / Spark SQL / Flink SQL)** icon in the editor title bar to open a side-by-side live preview pane that auto-refreshes on save. |
| **Formal Table Health Proof (OR-Tools CP-SAT)** | Click the **`✓ Prove Table Health`** CodeLens above any decision table to prove completeness, overlap freedom, and dead/shadowed rules — with 1-click **"Insert Witness Tests"**. |
| **Interactive Workbench (`▶ Try This Decision`)** | Evaluate live JSON inputs with winning (`✓`) and shadowed (`⊘`) gutter decorations, exact-decimal boundary stepping, null provenance, overlap explainer, and recorded trace replay. |

---

## 3. Use the Antigravity MCP Plugin & DMN Workbench App (`15` Tools)

The same `dmn-lsp-1.7.0-server.jar` runs as a workspace-sandboxed, read-only-by-default **Model Context Protocol (`2025-03-26`)** server (`--mcp`) with an embedded interactive **DMN Workbench MCP App** (`ui://dmn/workbench.html`).

### 3.1 Install the Antigravity Plugin

```powershell
# Windows (PowerShell)
Copy-Item -Recurse editors\mcp-app\plugin-template "$env:USERPROFILE\.gemini\config\plugins\dmn-workbench"
```

```bash
# macOS / Linux
cp -r editors/mcp-app/plugin-template ~/.gemini/config/plugins/dmn-workbench
```

Configure `~/.gemini/config/plugins/dmn-workbench/mcp_config.json` (include `dmn-verifier-ortools` / `dmn-generator-kql` on `-cp` to enable live CP-SAT proofs, threshold calibration, and KQL preview):

```json
{
  "mcpServers": {
    "dmn": {
      "command": "java",
      "args": [
        "-Xmx512m",
        "-jar",
        "/ABSOLUTE/PATH/TO/dmn-lsp/target/dmn-lsp-1.7.0-server.jar",
        "--mcp",
        "--workspace",
        "/ABSOLUTE/PATH/TO/payment-policy"
      ]
    }
  }
}
```

*(Add `"--allow-write"` only if you want MCP tools to write `.dmnir`, `.dmn` XML, or `.decision` files inside `--workspace`. For Codex or other plain-MCP hosts, see [Codex Plain-MCP Setup](codex-mcp-setup.md).)*

### 3.2 Example Prompts Across All 15 MCP Tools

- **Visual Workbench:** *"Open the DMN Workbench on `model/policy-v1.decision`"* (`dmn_workbench` — includes DRG viewer, Evaluator, Diagnostics/Tests, Policy Diff, Convert & Export, and the **KQL / SQL Preview** tab).
- **Live target preview:** *"Preview `model/policy-v1.decision` as a Microsoft KQL stored function"* (`dmn_preview_target`).
- **Formal table proof:** *"Prove table health on `model/policy-v1.decision` and give me witness tests for any gaps"* (`dmn_prove_table_health`).
- **Dynamic threshold tuning:** *"Calibrate fraud thresholds over these labeled transactions with at most 0 missed frauds"* (`dmn_calibrate_thresholds`).
- **Export DMN 1.6 XML:** *"Export `model/policy-v1.decision` to DMN 1.6 XML"* (`dmn_export_dmn_xml`).

---

## 4. Testing, Test Data Generation & Regression Gating

Use `dmnc` (with standardized `dmn.outcome/1` exit codes: `0` pass, `1` regression/test failure, `2` compile error, `3` malformed fixture/usage, `4` target unsupported):

```bash
# 1. Strict compile check & lint (separates PROVEN findings from HEURISTIC advice)
$CLI check payment-policy/model/policy-v1.decision --strict
$CLI lint  payment-policy/model/policy-v1.decision --format json

# 2. Run inline tests (or only tests affected by a changed decision)
$CLI test payment-policy/model/policy-v1.decision
$CLI test payment-policy/model/policy-v1.decision --affected RiskTier --format json

# 3. Synthesize minimal concrete boundary witnesses & runnable test blocks
$CLI synthesize payment-policy/model/policy-v1.decision --format json

# 4. Sanitize raw production JSON (redacts PII, wraps exact decimals -> fixture/v1)
$CLI sanitize raw-prod-payload.json \
  --model payment-policy/model/policy-v1.decision \
  --out payment-policy/fixtures/sanitized.fixture.json --format json

# 5. Replay policy diff with PR Markdown card, .dmn-evidence.json & CI gate
$CLI diff payment-policy/model/policy-v1.decision \
  payment-policy/model/policy-v2.decision \
  --dataset payment-policy/fixtures/cases.fixture.json \
  --format pr-md \
  --evidence payment-policy/build/.dmn-evidence.json \
  --bundle-out payment-policy/build/replay-bundle.json \
  --fail-on-output-change
```

For **100% live-rule DRG witness coverage** across chained multi-decision tables, use `DmnOrToolsDrgWitnessSynthesizer` from `dmn-verifier-ortools` (see [Formal Verification & Counterfactual Solving Guide](ortools-formal-verification-guide.md)).

---

## 5. Policy Tuning & Runtime Performance Optimization

### 5.1 Policy & Threshold Optimization (Google OR-Tools CP-SAT)

1. **Optimal Counterfactuals (`--solver cp-sat`):** Find the mathematically minimal input change (L0+L1 optimal) that flips a decision while locking `--immutable` fields:

```bash
java -cp "dmn-compiler/target/dmn-compiler-1.7.0-cli.jar:dmn-verifier-ortools/target/dmn-verifier-ortools-1.7.0.jar" \
  io.finmsg.dmn.compiler.cli.DmnDslCli counterfactual payment-policy/model/policy-v1.decision \
  --decision ApprovalAction --target '"AUTO_APPROVE"' \
  --input '{"Amount":15000,"CustomerTier":"STANDARD"}' \
  --immutable Amount --solver cp-sat --format json
```

2. **Fraud / Risk Threshold Calibration (`DmnFraudThresholdOptimizer` / `dmn_calibrate_thresholds`):** Calibrate numeric decision-table thresholds directly against labeled historical transactions to minimize false positives under a hard regulatory recall cap—emitting a ready-to-compile `.decision` model verified on `DmnRuntime` (e.g., cutting false positives from `53.75%` → `0.00%` at `100%` recall in `847 ms` in `FraudThresholdOptimizationShowcaseTest`).

### 5.2 Backend Performance Tuning Cheatsheet

| Target | Built-In / Opt-In Optimization | Impact |
| --- | --- | --- |
| **Java (`dmn-generator-java`)** | `DmnCompilerOptions.optimized()` + zero-reflection `JAVA-OPT-01/02` primitive specialization & `static final` hoisting | `13.70M` Small / `3.44M` Medium / `209.5k` Big ops/s (JMH) |
| **Rust (`dmn-generator-rust`)** | Zero external crates, `pub mod typed` (zero-alloc structs), `pub mod arrow_ffi` (zero-copy columnar batches) | `68.99M–263.2M` ops/s |
| **Apache Spark SQL** | `SqlCteOptimizer` (CSE + ~12 KB Janino stage splitting) + `SqlRangeTreeOptimizer` ($O(\log N)$ balanced `CASE` for `>= 16` rules) | `100%` native (`0` UDF fallback), up to `946k rows/s` |
| **Apache Flink SQL** | `DmnFlinkSqlGeneratorOptions.autoCompactDecimal(...)` (unboxed 64-bit `DECIMAL(18, s)`) + `SqlRangeTreeOptimizer` | `2.05×–2.40×` faster throughput, zero heap `BigDecimal` |
| **Microsoft KQL** | Balanced `iff(...)` `RangeTree` + vectorized `in (...)` / `!in (...)` hash-sets + 128-bit `decimal(...)` | `100%` native (`3,439 / 3,439` TCK), `0` fallback |

---

## 6. Generate Standards-Conforming DMN XML & Compile Artifacts

### 6.1 Export Standard DMN `1.6` / `1.5` / `1.3` XML (and Round-Trip)

Generate OMG-compliant DMN XML from your `.decision` model for interoperability with Camunda, KIE, Trisotech, or compliance archives:

```bash
# Export to DMN 1.6 XML (also supports --dmn-version 1.5 and 1.3)
$CLI export payment-policy/model/policy-v2.decision \
  --out payment-policy/build/dmn-xml \
  --dmn-version 1.6 --format json
```

*(Also available in VS Code via **`DMN: Export DMN 1.6 XML`**, in Antigravity via `dmn_export_dmn_xml`, and in reverse via **`DMN: Convert DMN / DMNIR to .decision`** / `dmn_convert_to_decision`.)*

### 6.2 Compile Once for Any Target Backend

Precompiled artifacts are **deterministic and stateless**—after a restart, you never need to re-generate as long as the model (`dmnirSha256`) hasn't changed:

```bash
# 1. Portable DMNIR v1.0 (canonical SHA-256 artifact for Java, Rust, WASM, Kafka, gRPC)
$CLI build --profile payment-policy/dmn-build.json --format json
$CLI compile payment-policy/model/policy-v2.decision \
  --out payment-policy/build/policy-v2.dmnir --format json

# 2. Microsoft KQL (ADX / Fabric Eventhouse / Sentinel — tabular or stored function)
java -cp "dmn-compiler/target/dmn-compiler-1.7.0-cli.jar:dmn-generator-kql/target/dmn-generator-kql-1.7.0.jar" \
  io.finmsg.dmn.compiler.cli.DmnDslCli compile payment-policy/model/policy-v2.decision \
  --target kql --mode function --out payment-policy/build/policy-v2.kql --format json

# 3. Apache Spark SQL / Apache Flink SQL (pure-CTE .sql, zero UDFs)
#    Add dmn-generator-sparksql or dmn-generator-flinksql on -cp and pass --target sparksql | flinksql

# 4. Standalone Rust or WebAssembly (wasm32-unknown-unknown, frozen wasm_abi v1)
cd dmn-generator-rust
cargo run --release -- --target wasm ../payment-policy/build/policy-v2.dmnir ../payment-policy/build/wasm-crate
cargo build --manifest-path ../payment-policy/build/wasm-crate/Cargo.toml --release --target wasm32-unknown-unknown
```

---

## 7. Run Anywhere in Production

### Mode A — Java Interpreter (`DmnCompiler` + `DmnCompiledModel`)

Best for dynamic policy loading, hot reload, and optional `evaluateWithTrace(...)` explainability. Add `io.finmsg.dmn:dmn-compiler:1.7.0`:

```java
import io.finmsg.dmn.compiler.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.Map;

Path modelPath = Path.of("payment-policy/model/policy-v2.decision");
DmnSource source = new DmnSource(
    DmnSourceId.of(modelPath.toUri().toString()),
    Files.readAllBytes(modelPath)
);

DmnCompilationResult compiled = new DmnCompiler().compile(
    source,
    new FilesystemDmnModelResolver(modelPath.getParent()),
    DmnCompilerOptions.optimized()
);
DmnCompiledModel model = compiled.compiledModel().orElseThrow();
Map<String, Object> inputs = Map.of(
    "Amount", new BigDecimal("15000"),
    "CustomerTier", "STANDARD"
);

// Fast evaluation (zero tracing overhead)
Object action = model.evaluateDecision("ApprovalAction", inputs);

// Optional traced evaluation for audit/explainability
DmnNamedTracedResult traced = model.evaluateWithTrace(inputs);
```

### Mode B — Generated Java (`DmnJavaGenerator`)

Best for ultra-low-latency, zero-reflection JVM & GraalVM Native services (`io.finmsg.dmn:dmn-generator-java:1.7.0` at build time, `io.finmsg.dmn:dmn-runtime:1.7.0` at runtime):

```java
DmnJavaGeneratorResult generated = new DmnJavaGenerator().generate(
    compiled.optimizedRuntimeModel().orElseThrow(),
    DmnJavaGeneratorOptions.of("com.example.policy", "PaymentApprovalV2Engine")
);
// Compile generated.mainSource() with javac, then invoke:
GeneratedDecisionEngine engine = new com.example.policy.PaymentApprovalV2Engine();
Object[] slots = new Object[model.optimizedModel().model().valueSlotCount()];
slots[model.inputSlots().get("Amount")] = new BigDecimal("15000");
slots[model.inputSlots().get("CustomerTier")] = "STANDARD";
Object[] outputs = engine.evaluate(slots);
```

### Mode C — gRPC Sidecar (`dmn-grpc-1.7.0-sidecar.jar` or `dmn-grpc-native`)

```bash
java -jar dmn-grpc/target/dmn-grpc-1.7.0-sidecar.jar --model payment-policy/build/policy-v2.dmnir --self-test
java -jar dmn-grpc/target/dmn-grpc-1.7.0-sidecar.jar --model payment-policy/build/policy-v2.dmnir --port 50051
```

### Mode D — Data, Streaming & Edge Runtimes (Zero Regeneration)

- **Microsoft KQL (ADX / Fabric / Sentinel):** Deploy `build/policy-v2.kql` once via `.create-or-alter function`, then invoke `InputEvents | invoke PaymentApproval()`. See [Microsoft KQL Guide](kql-developer-guide.md).
- **Apache Spark SQL / Databricks:** Execute `spark.sql(Path("build/policy-v2.sql").read_text())` directly over any DataFrame/Delta table with zero UDFs. See [Apache Spark SQL Guide](spark-sql-developer-guide.md).
- **Apache Flink SQL:** Submit `SchemaDdl.sql` + `EnrichmentJob.sql` directly to Flink SQL Gateway or `TableEnvironment.executeSql(...)`. See [Apache Flink SQL Guide](flink-sql-developer-guide.md).
- **Apache Kafka Streams `4.x`:** Wire `DmnKafkaStreams.enrich(...)` with `Generated Java`, hot-reload `DmnRuntime`, `Chicory WASM`, or `Panama FFM Rust cdylib`. See [Apache Kafka Streams Guide](kafka-streams-developer-guide.md).
- **WebAssembly (Browser / Node.js / Cloudflare Workers):**

```js
import fs from "node:fs";
import { loadDmnWasm } from "./build/wasm-crate/dmn_wasm_host.mjs";

const engine = await loadDmnWasm(
  fs.readFileSync("./build/wasm-crate/target/wasm32-unknown-unknown/release/generated_dmn.wasm")
);
console.log(engine.evaluate({ Amount: 15000, CustomerTier: "STANDARD" }));
```

---

## Related Guides

- [Formal Verification & Counterfactual Solving Guide (OR-Tools CP-SAT)](ortools-formal-verification-guide.md)
- [VS Code Plugin Tutorial](vscode-plugin-tutorial.md)
- [MCP Server & DMN Workbench Tutorial](mcp-server-tutorial.md)
- [GraalVM Native Image & `dmnc` CLI Guide](graalvm-native-guide.md)
- [Performance & Benchmarks](performance-and-benchmarks.md)
- [Decision DevX Contracts (`fixture/v1`, `DmnValueCodec`, `dmn.outcome/1`)](../specs/decision-devx-contracts-v1.md)
