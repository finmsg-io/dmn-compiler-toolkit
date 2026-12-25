# Test Data Generation & Behavior Provocation Guide

Last reviewed: 2026-12-21 (`v1.7.0`)

Hand-crafting realistic DMN test payloads—especially for nested records, exact `DECIMAL128` boundaries, and multi-decision DRGs—is slow and error-prone. The **DMN Compiler Toolkit** provides **four compiler- and solver-backed test-data generators** that synthesize concrete inputs to provoke specific behaviors, all **self-verified against `DmnRuntime`** so expected outputs are never guessed.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    Model[".decision / .dmn Model"] --> Goal["Goal-Directed Provocation (Counterfactual CP-SAT)"]
    Model --> Cov["100% Rule & DRG Coverage (Synthesizer + DRG Witness)"]
    Model --> Defect["Defect Provocation (CP-SAT Gaps & Overlaps)"]
    Model --> Bound["Exact-Decimal Boundary Sweep (VS Code Stepper)"]
    Prod["Production JSON Payload"] --> San["PII Sanitizer (dmnc sanitize)"]
    Goal & Cov & Defect & Bound & San --> Out["Inline .decision Tests & fixture/v1 Suites"]
```

---

## Quick Selector: Which Generator Should I Use?

| Goal ("I want test data that...") | Recommended Generator | Where to Run |
| --- | --- | --- |
| **Provokes a specific decision output** (e.g., force `"ESCALATE"` while keeping `CustomerTier` fixed) | `dmnc counterfactual --solver cp-sat` | CLI (`dmnc`), VS Code (**Try This Decision → Find Counterfactual**) |
| **Hits every rule & boundary** in a table | `dmnc synthesize` / `dmn_synthesize_scenarios` | CLI (`dmnc`), Antigravity MCP, DMN Workbench |
| **Hits 100% of live rules across a multi-decision DRG** | `DmnOrToolsDrgWitnessSynthesizer` | Java API (`dmn-verifier-ortools`) |
| **Provokes hidden bugs** (`null` gaps, `UNIQUE` overlaps, shadowed rules) | `✓ Prove Table Health` / `dmn_prove_table_health` | VS Code CodeLens (**1-click "Insert Witness Tests"**), Antigravity MCP |
| **Pinpoints exact penny/unit threshold flips** | **Exact-Decimal Boundary Stepper** (`dmn/stepBoundary`) | VS Code (**Try This Decision → Step Threshold → Save Reviewed Case**) |
| **Turns a real production incident into a safe test** | `dmnc sanitize <prod.json> --model ...` | CLI (`dmnc`), VS Code (**Sanitize Payload**) |

---

## 1. Provoke a Specific Output (Counterfactual Data Generation)

When you want inputs that force a particular decision outcome—while holding fixed context fields (`--immutable`) such as jurisdiction, product type, or customer tier—use **Counterfactual Search**:

```bash
# Fast built-in heuristic mode (no optional JARs required)
dmnc counterfactual model/policy-v1.decision \
  --decision ApprovalAction \
  --target '"AUTO_APPROVE"' \
  --input '{"Amount":15000,"CustomerTier":"STANDARD"}' \
  --immutable CustomerTier \
  --format json
```

For **mathematically minimal (L0+L1 optimal)** changes across multi-decision DRGs, attach `dmn-verifier-ortools` and pass `--solver cp-sat`:

```bash
java -cp "dmn-compiler/target/dmn-compiler-1.7.0-cli.jar:dmn-verifier-ortools/target/dmn-verifier-ortools-1.7.0.jar" \
  io.finmsg.dmn.compiler.cli.DmnDslCli counterfactual model/policy-v1.decision \
  --decision ApprovalAction \
  --target '"AUTO_APPROVE"' \
  --input '{"Amount":15000,"CustomerTier":"STANDARD"}' \
  --immutable CustomerTier \
  --solver cp-sat \
  --format json
```

- **In VS Code:** Open **`▶ Try This Decision`**, enter your baseline inputs, type the desired target output in **Why Not...?**, list immutable fields, click **Find Counterfactual**, and click **Save Reviewed Case (WorkspaceEdit)** to append an undoable inline `test "..."` block.

---

## 2. Generate Rule-Coverage & Boundary Scenarios

### 2.1 Single-Command CLI & MCP Synthesis

`dmnc synthesize` (and MCP tool `dmn_synthesize_scenarios`) inspects decision-table input entries, derives minimal concrete boundary witnesses, executes each witness through `DmnRuntime`, and emits runnable `.decision` `test "..."` blocks:

```bash
dmnc synthesize examples/pattern-catalog/tiered-fee-schedule.decision --format json
```

In **Antigravity** (with the `dmn-workbench` plugin):
> *"Synthesize boundary test scenarios for `examples/pattern-catalog/tiered-fee-schedule.decision` and show me the generated `.decision` test blocks."*

### 2.2 100% Live-Rule Multi-Decision DRG Witness Synthesis (OR-Tools CP-SAT)

When downstream decision tables consume outputs of upstream decisions, single-table synthesis cannot always reach downstream rules from root inputs. `DmnOrToolsDrgWitnessSynthesizer` solves backwards through the entire DRG via CP-SAT to synthesize concrete **root inputs** covering **100% of live rules**:

```java
DmnOrToolsDrgWitnessSynthesizer synthesizer = new DmnOrToolsDrgWitnessSynthesizer();
var report = synthesizer.synthesize(compiledModel);

System.out.printf("Covered %d / %d live rules (%.1f%%)%n",
        report.coveredRules(), report.totalRules() - report.deadRules(),
        report.liveRuleCoveragePercent());

for (var w : report.witnesses()) {
    System.out.printf("  %s#rule-%d: inputs=%s -> outputs=%s%n",
            w.decisionName(), w.ruleNumber(), w.rootInputs(), w.expectedOutputs());
}
```

---

## 3. Provoke Hidden Bugs (Gap & Overlap Counterexamples)

The most valuable test cases are often inputs you *didn't* think to write—inputs that fall into a gap (`null` output) or hit two conflicting rules simultaneously:

- **In VS Code:** Click the **`✓ Prove Table Health`** CodeLens above any `decision ... table { ... }` block. If CP-SAT finds gaps or overlaps, click **"Insert Witness Tests"** to append executable `test "..."` blocks directly into your `.decision` file.
- **In Antigravity:**
  > *"Run `dmn_prove_table_health` on `model/policy-v1.decision` and return runnable `.decision` tests for every gap and overlap."*

---

## 4. Sweep Exact Decimal Thresholds (Boundary Flip Probing)

Floating-point test generators routinely miss exact decimal boundaries (`10000.00` vs `10000.01`). In VS Code (**`▶ Try This Decision` → Exact-Decimal Boundary Stepper**):

1. Enter the numeric input field (e.g., `Amount`).
2. Enter exact decimal bounds: `Start = 9999.99`, `End = 10000.02`, `Step = 0.01`.
3. Click **Step Threshold** — `dmn-lsp` evaluates every step using exact `BigDecimal` arithmetic and highlights the exact rule-flip point.
4. Click **Save Reviewed Case** to persist the boundary case as an inline `test` block.

---

## 5. Turn Real Production Payloads Into Commit-Safe `fixture/v1` Tests

To replay a real production edge case without committing PII or losing >15-digit decimal precision:

```bash
dmnc sanitize raw-prod-payload.json \
  --model model/policy-v1.decision \
  --case-id prod-incident-4821 \
  --out fixtures/prod-incident-4821.fixture.json \
  --format json
```

`dmnc sanitize` automatically redacts PII fields (`email`, `iban`, `ssn`, etc.), wraps high-precision numbers in exact `{"$dmnType":"decimal","value":"..."}` envelopes, drops unknown fields, and emits a strict `fixture/v1` file ready for `dmnc diff` regression gating.

---

## 6. Performance Load Generator (`dmnc loadgen` for Kafka, Spark, Flink, KQL & gRPC)

For throughput and latency benchmarking across distributed engines, `dmnc loadgen` inspects your compiled DMN model's input types **and** decision-table rule boundaries to stream deterministic, seeded load datasets in the exact format each integration expects—preventing biased benchmarks where 100% of rows hit only Rule #1:

```bash
# Apache Kafka (key:json lines ready for kcat / kafka-console-producer)
dmnc loadgen model/policy-v1.decision --target kafka --rows 100000 --seed 42 --distribution skewed --out build/kafka-load.jsonl

# Apache Spark SQL / Databricks (JSONL ready for spark.read.json)
dmnc loadgen model/policy-v1.decision --target spark --rows 100000 --seed 42 --distribution boundary --out build/spark-load.jsonl

# Apache Flink SQL (JSONL ready for Flink filesystem / Kafka json connector)
dmnc loadgen model/policy-v1.decision --target flink --rows 100000 --seed 42 --distribution boundary --out build/flink-load.jsonl

# Microsoft KQL / ADX / Fabric / Kustainer (typed schema header + CSV rows)
dmnc loadgen model/policy-v1.decision --target kql --rows 100000 --seed 42 --distribution boundary --out build/kql-load.csv

# gRPC Sidecar (DmnEvaluationService/Evaluate protobuf-JSON envelopes for ghz / grpcurl)
dmnc loadgen model/policy-v1.decision --target grpc --rows 10000 --seed 42 --distribution uniform --out build/grpc-load.jsonl
```

Supported `--distribution` profiles:
- **`boundary` (default):** Samples exact decision-table boundary values (`b - 1`, `b`, `b + 1`) and rule string literals so every branch is exercised.
- **`uniform`:** Spreads numeric values uniformly across the inferred domain.
- **`skewed`:** 80/20 hot-path traffic profile mirroring production skew.

---

## 7. Comparing Decision Versions and CI Regression Gates

Once generated, run your inline tests and `fixture/v1` suites automatically on every commit, and compare baseline vs. candidate policy revisions with `dmnc diff` (or MCP tool `dmn_diff_policy`):

```bash
# Run all inline tests (or only tests affected by a changed decision)
dmnc test model/policy-v1.decision
dmnc test model/policy-v1.decision --affected RiskTier --format json

# Replay fixture/v1 across policy v1 vs v2 and emit a PR review card
dmnc diff model/policy-v1.decision model/policy-v2.decision \
  --dataset fixtures/cases.fixture.json \
  --format pr-md \
  --fail-on-output-change

# Emit machine-readable JSON evidence and a deterministic replay bundle, gating on trace drift
dmnc diff model/policy-v1.decision model/policy-v2.decision \
  --dataset fixtures/cases.fixture.json \
  --format json \
  --evidence build/diff-evidence.json \
  --bundle-out build/replay-bundle.json \
  --fail-on-trace-change
```

`dmnc diff` evaluates both revisions with FEEL-aware equality, separating output changes, runtime errors, and trace-only rule-selection deltas. See [CLI Commands Reference](../reference/cli-commands.md) and [Diagnostics & Result Formats](../reference/diagnostics-and-results.md) for exit codes and JSON schemas.

---

## Related Guides

- [Formal Verification & Counterfactual Solving Guide (OR-Tools CP-SAT)](ortools-formal-verification-guide.md)
- [End-to-End Decision Authoring & Delivery Tutorial](decision-authoring-tutorial.md)
- [VS Code Plugin Tutorial](vscode-plugin-tutorial.md)
- [MCP Server & DMN Workbench Tutorial](mcp-server-tutorial.md)
- [Decision DevX Contracts (`fixture/v1`, `DmnValueCodec`, `dmn.outcome/1`)](../specs/decision-devx-contracts-v1.md)
