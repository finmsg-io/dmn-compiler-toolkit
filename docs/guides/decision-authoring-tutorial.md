# Decision Authoring & Delivery Tutorial: Author, Test, Compile & Run (Java, Generated Java & gRPC)

Last reviewed: 2026-12-19 (`v1.5.2`)

This end-to-end tutorial walks decision authors and developers through the complete **Unified Decision Developer Experience** introduced in Release `1.5.2`:

**Scaffold & Health Check → Author in VS Code → Explore, Step, Sanitize & Explain → Verify & Gate Policy Changes → Compile (`DMNIR v1.0`) → Run as Java Interpreter, Generated Java, and gRPC Sidecar.**

---

## Prerequisites

- **JDK 25+** (`java` on `PATH` or `JAVA_HOME`)
- **FinMsg DMN Compiler Toolkit `1.5.2`** CLI & server JARs (built once from source or downloaded from GitHub Releases):

```bash
# Build CLI, LSP/MCP server, and gRPC sidecar JARs
mvn -pl dmn-compiler,dmn-lsp,dmn-grpc -am -DskipTests package

# Optional: install the VS Code extension (Windows / Linux & macOS)
# .\scripts\install-vscode-plugin.ps1
# ./scripts/install-vscode-plugin.sh
```

Set a convenient shell variable for the CLI (or use the GraalVM native `dmnc` binary):

```bash
CLI="java -jar dmn-compiler/target/dmn-compiler-1.5.2-cli.jar"
```

---

## 1. Scaffold a Decision Project & Check Environment Health

Create a minimal, runnable project with pinned `1.5.2` coordinates, sample policies, a `fixture/v1` regression suite, and a `dmn-build.json` profile:

```bash
$CLI init ./payment-policy --name PaymentApproval --format json
$CLI doctor ./payment-policy
```

`dmnc init` creates:
- `payment-policy/model/policy-v1.decision` (baseline policy with inline test)
- `payment-policy/model/policy-v2.decision` (policy revision with threshold change)
- `payment-policy/fixtures/cases.fixture.json` (strict `fixture/v1` suite)
- `payment-policy/dmn-build.json` (`build-profile/v1` manifest)

`dmnc doctor` verifies Java 25+, CLI version (`1.5.2`), workspace directory, and `dmn-build.json` validity before you start authoring.

---

## 2. Install & Author the Policy in VS Code

Install the VS Code extension (`editors/vscode`, backed by `dmn-lsp-1.5.2-server.jar`) with one command, then reload VS Code (`Ctrl+Shift+P` / `Cmd+Shift+P` → **Developer: Reload Window**):

```powershell
# Windows (PowerShell)
.\scripts\install-vscode-plugin.ps1
```

```bash
# Linux / macOS
./scripts/install-vscode-plugin.sh
```

*(Optional VS Code settings in `settings.json`: `"dmn.serverJar"` to pin a specific JAR, `"dmn.serverBinary"` to run a zero-JDK GraalVM native `dmn-lsp` binary, and `"dmn.targetProfile"` to enable live target-capability preflight warnings.)*

Open `./payment-policy` in VS Code and open `model/policy-v1.decision`. Add a reusable Business Knowledge Model (BKM) and a multi-decision chain so you can try every authoring feature:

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

### Authoring Features to Try While Editing

| Feature | How to trigger in VS Code |
| --- | --- |
| **Live cross-file diagnostics** | Edit a referenced input or imported BKM without saving; diagnostics update immediately via unsaved overlays. |
| **Diagnostic quick fixes** | Reference an undeclared name in `requires`, press `Ctrl+.` / `Cmd+.`, and accept **Declare missing input '...'**. |
| **BKM signature help** | Type `EffectiveLimit(` to see parameter names, types, and active parameter highlight. |
| **Find all references & safe rename** | Press `Shift+F12` (References) or `F2` (Rename) on `RiskTier` or `EffectiveLimit` to preview and rename across open files. |
| **Searchable symbol navigation** | Run **`DMN: Search Decisions, Inputs & Tests`** from the Command Palette to jump directly to any declaration or test. |
| **Read-only DRG preview** | Click the **Decision Graph** editor-title icon (`DMN: Show Decision Graph (DRG) Preview`) to inspect dependencies and click nodes to jump to source. |
| **Target capability preflight** | Set `"dmn.targetProfile": "wasm"` (or `"rust"`, `"sparksql"`, `"flinksql"`) in VS Code Settings to get non-blocking editor warnings before CI runs. |

---

## 3. Explore, Step, Explain & Save Reviewed Cases in VS Code

Click the **`▶` (DMN: Try This Decision)** button in the editor title bar to open the interactive policy workbench:

1. **DRG-derived inputs & useful empty states:** Select `ApprovalAction` from the Decision dropdown to see its transitive required inputs (`Amount`, `CustomerTier`). Click **Load Example** (generated from the compiler-derived `dmn/inputSchema`) or **Open Fixture...** (`fixtures/cases.fixture.json`).
2. **Evaluate, trace & live gutters:** Click **Evaluate + Trace** with `{"Amount": 15000, "CustomerTier": "STANDARD"}`.
   - The panel displays outputs first, followed by matched vs. selected rules and dynamic dependencies.
   - The `.decision` editor decorates winning table rows with `✓` and shadowed matching rows with `⊘ shadowed`.
   - If you introduce malformed JSON, an actionable error banner appears **without clearing your entered inputs**.
   - Your selected decision and inputs are automatically restored via VS Code session recovery after restart.
3. **Why is this `null`? (Multi-hop null provenance):** Evaluate with `{"Amount": 15000, "CustomerTier": "UNKNOWN"}`. Because `RiskTier` matches 0 rules without a default, the panel shows a **Why is this `null`?** provenance chain tracing `NO_MATCH_WITHOUT_DEFAULT` on `RiskTier` and `PROPAGATED_NULL` downstream.
4. **Exact-Decimal Boundary Stepper:** In the **Exact-Decimal Boundary Stepper** section, enter:
   - Field path: `Amount`
   - Start: `9999.99`, End: `10000.02`, Step: `0.01`
   - Click **Step Threshold**. The server steps using exact `BigDecimal` arithmetic (zero JavaScript float rounding) and highlights the exact flip point at `10000.01`.
5. **Hit-Policy Overlap Explainer:** Click **Explain Overlaps** (or run **`DMN: Explain Hit-Policy Overlaps`**) to surface concrete inputs matching multiple rules and see how `FIRST` shadows later rules vs. `UNIQUE` reporting a conflict.
6. **Why Not...? (Bounded Counterfactual Search):** With `{"Amount": 15000, "CustomerTier": "STANDARD"}` (which yields `MANUAL_REVIEW`), enter `"AUTO_APPROVE"` as the desired output, enter `Amount` in **Immutable fields**, and click **Find Counterfactual**. The engine returns a runtime-confirmed 1-field counterfactual changing `CustomerTier` from `"STANDARD"` to `"VIP"`.
7. **Recorded Trace Replay:** Click **Record Trace Replay** and use **`◀ Prev`** / **`Next ▶`** to step through each recorded decision evaluation frame (explicitly labeled trace replay, not live stepping).
8. **Save Reviewed Case (`WorkspaceEdit`):** Enter a case name and click **Save Reviewed Case (WorkspaceEdit)** to append a canonical inline `test` block using native VS Code `WorkspaceEdit` (fully undoable with `Ctrl+Z` / `Cmd+Z`).
9. **Sanitize Production Payloads:** Paste a noisy payload containing PII (`email`, `iban`, `ssn`) or >15-digit numbers and click **Sanitize Payload** to redact PII, wrap high-precision numbers as exact `{"$dmnType":"decimal","value":"..."}`, and drop unknown inputs into a commit-safe `fixture/v1` record. Click **Export Redacted** to copy a redacted case report to the clipboard.
10. **Threshold Diff:** Click **Pin Baseline (Threshold Diff)**, change `<= 10000` to `<= 20000` in the editor, and click **Compare vs. Pinned Baseline** to highlight the exact output and selected-rule deltas.

---

## 4. Test, Lint, Sanitize, Watch & Gate Changes via `dmnc` CLI

Every workflow above is backed by the exact same compiler/runtime contracts in `dmnc`, with standardized `dmn.outcome/1` exit codes (`0` pass, `1` regression/test failure, `2` compile error, `3` malformed fixture/usage, `4` target unsupported) and actionable `--next-step` hints on failure:

```bash
# 1. Strict compile check & model lint (separates PROVEN findings from HEURISTIC advice)
$CLI check payment-policy/model/policy-v1.decision --strict
$CLI lint  payment-policy/model/policy-v1.decision --format json

# 2. Run all inline tests, or only tests affected by a changed decision (with conservative fallback)
$CLI test payment-policy/model/policy-v1.decision
$CLI test payment-policy/model/policy-v1.decision --affected RiskTier --format json

# 3. Continuous watch mode (use --once for single-shot CI runs)
$CLI watch payment-policy/model/policy-v1.decision --once

# 4. Evaluate with rule-hit trace and run bounded counterfactual search
$CLI eval payment-policy/model/policy-v1.decision \
  --input '{"Amount":15000,"CustomerTier":"STANDARD"}' --trace --format json

$CLI counterfactual payment-policy/model/policy-v1.decision \
  --decision ApprovalAction --target '"AUTO_APPROVE"' \
  --input '{"Amount":15000,"CustomerTier":"STANDARD"}' \
  --immutable Amount --format json

# 5. Sanitize a raw production JSON payload into a commit-safe fixture/v1 file
$CLI sanitize raw-prod-payload.json \
  --model payment-policy/model/policy-v1.decision \
  --out payment-policy/fixtures/sanitized.fixture.json --format json

# 6. Bounded policy replay diff with PR review Markdown card, .dmn-evidence.json,
#    deterministic replay bundle, and CI regression gate
$CLI diff payment-policy/model/policy-v1.decision \
  payment-policy/model/policy-v2.decision \
  --dataset payment-policy/fixtures/cases.fixture.json \
  --format pr-md \
  --evidence payment-policy/build/.dmn-evidence.json \
  --bundle-out payment-policy/build/replay-bundle.json \
  --fail-on-output-change
```

---

## 5. Use the Toolkit as an MCP Plugin in Antigravity (DMN Workbench App + Tools)

The exact same `dmn-lsp-1.5.2-server.jar` runs as a workspace-sandboxed, read-only-by-default **Model Context Protocol (MCP)** server (`--mcp`) with an embedded interactive **DMN Workbench MCP App** (`ui://dmn/workbench.html`).

### 5.1 Install the Antigravity Plugin

1. Copy the plugin template into Antigravity's plugin directory:

```powershell
# Windows (PowerShell)
Copy-Item -Recurse editors\mcp-app\plugin-template "$env:USERPROFILE\.gemini\config\plugins\dmn-workbench"
```

```bash
# macOS / Linux
cp -r editors/mcp-app/plugin-template ~/.gemini/config/plugins/dmn-workbench
```

2. Edit `~/.gemini/config/plugins/dmn-workbench/mcp_config.json` with absolute paths to your `dmn-lsp-1.5.2-server.jar` and decision repository:

```json
{
  "mcpServers": {
    "dmn": {
      "command": "java",
      "args": [
        "-Xmx256m",
        "-jar",
        "/ABSOLUTE/PATH/TO/dmn-lsp/target/dmn-lsp-1.5.2-server.jar",
        "--mcp",
        "--workspace",
        "/ABSOLUTE/PATH/TO/payment-policy"
      ]
    }
  }
}
```

*(Leave `--allow-write` off for read-only review; add `"--allow-write"` only if you want MCP tools to write `.dmnir`, `.dmn`, or `.decision` files inside `--workspace`.)*

### 5.2 Author, Inspect & Review in Antigravity

Once enabled, Antigravity exposes all **12 compiler-backed MCP tools** and renders the interactive **DMN Workbench** inline in chat, in the side pane (`+` → **DMN Workbench**), or full-page in the sidebar:

- **Open the visual Workbench:** Ask *"Open the DMN Workbench on `model/policy-v1.decision`"* (`dmn_workbench`) to inspect the interactive SVG DRG, run `dmn_check` and `dmn_test`, and evaluate live JSON inputs.
- **Evaluate with rule-hit trace:** Ask *"Evaluate `model/policy-v1.decision` for `Amount = 15000`, `CustomerTier = STANDARD` with rule tracing"* (`dmn_evaluate` with `"trace": true`).
- **Compare policy revisions with `fixture/v1`:** Ask *"Diff `model/policy-v1.decision` against `model/policy-v2.decision` using `fixtures/cases.fixture.json`"* (`dmn_diff_policy` — validates fixtures with the exact same strict `DmnFixtureLoader` as `dmnc`).
- **Synthesize tests & compile:** Ask *"Synthesize boundary test scenarios for `model/policy-v2.decision` and compute its DMNIR v1.0 SHA-256 digest"* (`dmn_synthesize_scenarios` + `dmn_compile_dmnir`).

> **Codex / Plain-MCP Hosts:** For non-App hosts such as Codex, configure the exact same stdio command and keep model patches separate from reviewed expectation updates — see the [Codex Plain-MCP Setup & Smoke Workflow](codex-mcp-setup.md) and [MCP Server & Workbench Tutorial](mcp-server-tutorial.md).

---

## 6. Compile to Portable `DMNIR v1.0`

Use the project's `dmn-build.json` profile (which runs strict compilation + target preflight + canonical `.dmnir` emission and prints a copyable CLI command):

```bash
$CLI build --profile payment-policy/dmn-build.json --format json
```

Or invoke `compile` directly:

```bash
$CLI compile payment-policy/model/policy-v2.decision \
  --out payment-policy/build/policy-v2.dmnir --format json
```

---

## 7. Run the Model in Three JVM Deployment Modes

### Mode A — Java Interpreter (`DmnCompiler` + `DmnCompiledModel`)

Best for dynamic policy loading, hot reload, and full rule-hit explainability (`evaluateWithTrace`) with zero overhead when tracing is disabled.

Add `io.finmsg.dmn:dmn-compiler:1.5.2` (which transitively brings `dmn-runtime`):

```xml
<dependency>
    <groupId>io.finmsg.dmn</groupId>
    <artifactId>dmn-compiler</artifactId>
    <version>1.5.2</version>
</dependency>
```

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
if (!compiled.isSuccess()) {
    throw new IllegalStateException("Compilation failed: " + compiled.diagnostics());
}

DmnCompiledModel model = compiled.compiledModel().orElseThrow();
Map<String, Object> inputs = Map.of(
    "Amount", new BigDecimal("15000"),
    "CustomerTier", "STANDARD"
);

// Fast evaluation (zero tracing overhead)
Object action = model.evaluateDecision("ApprovalAction", inputs);
System.out.println("ApprovalAction = " + action);

// Optional traced evaluation for audit/explainability
DmnNamedTracedResult traced = model.evaluateWithTrace(inputs);
traced.decisions().forEach(dt ->
    System.out.println(dt.decisionName() + " -> " + dt.result()
        + " (selected rules: " + dt.selectedRuleIds() + ")")
);
```

### Mode B — Generated Java (`DmnJavaGenerator`)

Best for ultra-low-latency, zero-reflection, AOT-compiled JVM services (including GraalVM Native Image).

Add `io.finmsg.dmn:dmn-generator-java:1.5.2` at build time and `io.finmsg.dmn:dmn-runtime:1.5.2` at runtime:

```java
import io.finmsg.dmn.compiler.*;
import io.finmsg.dmn.generator.java.*;
import io.finmsg.dmn.runtime.GeneratedDecisionEngine;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

// 1. Emit zero-reflection Java source from the compiled Runtime IR
DmnJavaGeneratorResult generated = new DmnJavaGenerator().generate(
    compiled.optimizedRuntimeModel().orElseThrow(),
    DmnJavaGeneratorOptions.of("com.example.policy", "PaymentApprovalV2Engine")
);
Path javaOut = Path.of("target/generated-sources/dmn",
    generated.mainClassName().replace('.', '/') + ".java");
Files.createDirectories(javaOut.getParent());
Files.writeString(javaOut, generated.mainSource(), StandardCharsets.UTF_8);

// 2. After javac compiles PaymentApprovalV2Engine onto your classpath:
GeneratedDecisionEngine engine = new com.example.policy.PaymentApprovalV2Engine();
Object[] slots = new Object[model.optimizedModel().model().valueSlotCount()];
slots[model.inputSlots().get("Amount")] = new BigDecimal("15000");
slots[model.inputSlots().get("CustomerTier")] = "STANDARD";

Object[] outputs = engine.evaluate(slots);
String action = (String) outputs[model.decisionSlots().get("ApprovalAction")];
System.out.println("Generated Java ApprovalAction = " + action);
```

### Mode C — gRPC Sidecar (`dmn-grpc-1.5.2-sidecar.jar`)

Best for polyglot microservices (Go, Python, Node.js, .NET, Java) calling decisions over HTTP/2 gRPC with default-deny `ExternalJavaPolicy` (and optional GraalVM native binary packaging with zero JDK).

1. **Verify loopback health (`--self-test`):**

```bash
java -jar dmn-grpc/target/dmn-grpc-1.5.2-sidecar.jar \
  --model payment-policy/model/policy-v2.decision \
  --self-test
```

2. **Start the gRPC sidecar on port `50051`** (accepts `.decision`, `.dmn`, or portable `.dmnir`):

```bash
java -jar dmn-grpc/target/dmn-grpc-1.5.2-sidecar.jar \
  --model payment-policy/build/policy-v2.dmnir \
  --port 50051
```

3. **Invoke `DmnEvaluationService` over HTTP/2** (e.g., via `grpcurl` or any generated gRPC client):

```bash
grpcurl -plaintext -d '{
  "inputs": {
    "Amount": { "number_value": "15000" },
    "CustomerTier": { "string_value": "STANDARD" }
  }
}' localhost:50051 io.finmsg.dmn.grpc.DmnEvaluationService/Evaluate
```

*(For GraalVM native zero-JDK gRPC sidecar packaging, see the [GraalVM Native Image & `dmnc` CLI Guide](graalvm-native-guide.md).)*

---

## Related References

- [Decision DevX Contracts (`fixture/v1`, `DmnValueCodec`, `dmn.outcome/1`)](../specs/decision-devx-contracts-v1.md)
- [VS Code Plugin Tutorial](vscode-plugin-tutorial.md)
- [Codex Plain-MCP Setup & Smoke Workflow](codex-mcp-setup.md)
- [Java Developer Guide](developer-guide.md)
- [GraalVM Native Image & gRPC Sidecar Guide](graalvm-native-guide.md)
