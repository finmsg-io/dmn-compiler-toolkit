# Formal Verification & Counterfactual Solving Guide (OR-Tools CP-SAT)

> **Module:** `io.finmsg.dmn:dmn-verifier-ortools` (optional; zero impact on `dmn-runtime`, `dmn-compiler`, or code generators — see [ADR-0030](../architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md)).

The OR-Tools CP-SAT Verifier turns DMN decision tables and multi-decision DRGs into exact constraint programs to **mathematically prove** policy health, synthesize **100% live-rule DRG test suites**, and compute **optimal counterfactuals** (`"What is the smallest input change that flips this decision?"`).

---

## 1. Applied Use Case: Loan Origination & Credit Policy Audit

Consider a regulated credit-underwriting pipeline where a policy author maintains a chained two-decision DRG (`RiskBand` → `FinalAction`) and a 4-input approval table:

```decision
model "LoanPolicyAudit"
namespace "urn:finmsg:example:loan-audit"

input CreditScore: number
input Income: number
input HasCollateral: boolean
input Country: string

decision RiskBand: string
  requires CreditScore
  table UNIQUE {
    when CreditScore: number => RiskBand: string
    | < 500        => "HIGH"
    | [500..750)   => "MEDIUM"
    | >= 750       => "LOW"
  }

decision FinalAction: string
  requires RiskBand, HasCollateral
  table FIRST {
    when RiskBand: string | HasCollateral: boolean => FinalAction: string
    | "LOW"          | -     | => "APPROVE"
    | "MEDIUM"       | true  | => "APPROVE"
    | "MEDIUM"       | false | => "REVIEW"
    | "HIGH"         | -     | => "DECLINE"
    | "LEGACY_TIER"  | -     | => "MANUAL_AUDIT"
  }
```

### What `dmn-verifier-ortools` proves automatically on this model

| Question | Heuristic / Sampling | OR-Tools CP-SAT (`dmn-verifier-ortools`) |
| --- | --- | --- |
| **Is `RiskBand` complete and disjoint?** | Can miss narrow decimal gaps like `(0.1..0.2)` or boundary overlaps `[200..500]` vs `<= 200` | **Mathematically proved (`PROVED`)** across all $\mathbb{R}$, or returns an exact `BigDecimal` counterexample witness verified on `DmnRuntime` |
| **Are all rules in `FinalAction` reachable?** | Looks reachable in isolation (`"LEGACY_TIER"` is a valid string) | **Proves `FinalAction#rule-5` is dead in the DRG** because upstream `RiskBand` can never emit `"LEGACY_TIER"` |
| **Can we generate a 100% coverage test suite?** | Random fuzzing struggles with multi-stage DRG constraints | **`DmnOrToolsDrgWitnessSynthesizer`** produces **7 runtime-verified root-input witnesses** (`100.0%` live-rule coverage across all 8 rules, flagging the 1 dead rule) |
| **Why was applicant (`CreditScore=600, Income=50000, HasCollateral=false, Country="US"`) declined?** | 2-field heuristic fails if 3 fields must move together | **`dmnc counterfactual --solver cp-sat --immutable Country`** finds a minimum-changed-fields 3-field change (`CreditScore→720`, `Income→80000`, `HasCollateral→true`) while keeping `Country="US"` fixed |

---

## 2. Architecture & Design

### 2.1 Zero-Runtime-Impact SPI Boundary

Per [ADR-0017](../architecture/adr/adr-0017-runtime-independence-and-minimal-dependency-boundary.md) and [ADR-0030](../architecture/adr/adr-0030-ortools-cpsat-formal-verifier.md), neither `dmn-runtime` nor `dmn-compiler` nor `dmn-lsp` compiles against OR-Tools. Instead, `dmn-verifier-ortools` plugs in at runtime via standard Java `ServiceLoader` SPIs:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    subgraph Core["Zero-Solver Core"]
        CLI["dmnc CLI / DmnCounterfactualSearcher\n(dmn-compiler)"]
        LSP["dmn-lsp Server\n(dmn/proveTableHealth)"]
        RT["dmn-runtime\n(Self-Verification)"]
    end

    subgraph SPI["Java ServiceLoader SPIs"]
        SPI1["DmnCounterfactualSolverProvider\n(--solver cp-sat)"]
        SPI2["DmnTableHealthVerifierProvider\n(dmn/proveTableHealth)"]
    end

    subgraph Optional["Optional Module: dmn-verifier-ortools"]
        ENC["ColumnDomainEncoder &\nDrgCpSatEncoder"]
        VER["DmnOrToolsVerifier\n(Completeness · Overlap · Dead Rules)"]
        CF["DmnOrToolsCounterfactualSolver\n(Min Changed Fields + Cell Distance)"]
        SYN["DmnOrToolsDrgWitnessSynthesizer\n(100% DRG Coverage)"]
        CPSAT["Google OR-Tools CP-SAT\n(Native JNI)"]
    end

    CLI --> SPI1
    LSP --> SPI2
    SPI1 -.-> CF
    SPI2 -.-> VER
    VER --> ENC
    CF --> ENC
    SYN --> ENC
    ENC --> CPSAT
    CF --> RT
    SYN --> RT
```

### 2.2 Exact Coordinate-Compression Encoding

Instead of approximating continuous `BigDecimal` ranges with a fixed integer grid (which misses gaps like `(0.1..0.2)` or overflows `long` on large financial amounts), `ColumnDomainEncoder` extracts all distinct finite numeric breakpoints $b_0 < b_1 < \dots < b_{k-1}$ from rules and `allowedValues` and partitions $\mathbb{R}$ into **$2k + 1$ exact atomic cells**:

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    C0["Cell 0: (-∞, 0.1)\nwitness: -0.9"] --- C1["Cell 1: {0.1}\nwitness: 0.1"]
    C1 --- C2["Cell 2: (0.1, 0.2)\nwitness: 0.15"]
    C2 --- C3["Cell 3: {0.2}\nwitness: 0.2"]
    C3 --- C4["Cell 4: (0.2, +∞)\nwitness: 1.2"]
```

- **Numeric (`NUMBER`):** Every open/closed interval and exact decimal scale is preserved with zero rounding error.
- **Boolean (`BOOLEAN`):** Exact 2-cell domain `{false, true}`.
- **String (`STRING`):** All referenced string constants plus an explicit `"__OTHER__"` sentinel cell (omitted when `allowedValues` closes the enumeration).
- **Honest boundary:** Columns using non-constant expressions or unsupported types (e.g., `date`, `list`) return `ProofStatus.UNSUPPORTED` with explicit diagnostic reasons rather than unsound proofs.

### 2.3 VS Code 1-Click Proof & Witness Generation Flow

```mermaid
%%{init: {'theme':'neutral'}}%%
sequenceDiagram
    participant Dev as Author in VS Code
    participant Ext as DMN VS Code Extension
    participant LSP as dmn-lsp Server
    participant OR as dmn-verifier-ortools (CP-SAT)

    Dev->>Ext: Clicks "✓ Prove Table Health" CodeLens
    Ext->>LSP: dmn/proveTableHealth { uri, decision }
    LSP->>OR: ServiceLoader -> proveTableHealth(compiled, decision)
    OR->>OR: Solve Completeness, Overlap & Dead Rules
    OR-->>LSP: Proof summary + rendered .decision witness tests
    LSP-->>Ext: JSON response (tables, witnesses, renderedWitnessTests)
    Ext->>Dev: Notification + "Insert Witness Tests" button
    Dev->>Ext: Clicks "Insert Witness Tests"
    Ext->>Dev: Appends executable test blocks to .decision file
```

---

## 3. Usage Guide & Manual

### 3.1 Add Maven Dependency

Add `dmn-verifier-ortools` only to your test, verification, or tooling classpath (keep `dmn-runtime` lean in production services):

```xml
<dependency>
    <groupId>io.finmsg.dmn</groupId>
    <artifactId>dmn-verifier-ortools</artifactId>
    <version>1.7.0</version>
    <scope>test</scope>
</dependency>
```

### 3.2 Prove Decision-Table Health in Java (`DmnOrToolsVerifier`)

```java
DmnCompiledModel compiled = new DmnCompiler()
        .compile(source, resolver, DmnCompilerOptions.optimized())
        .compiledModel().orElseThrow();

DmnOrToolsVerifier verifier = new DmnOrToolsVerifier();
Map<String, DmnTableHealthProof> proofs = verifier.verifyModel(compiled);

for (DmnTableHealthProof proof : proofs.values()) {
    System.out.printf("%s (%s): healthy=%s complete=%s disjoint=%s deadRules=%d (%dms)%n",
            proof.decisionName(), proof.hitPolicy(), proof.isHealthy(),
            proof.completenessStatus(), proof.overlapStatus(),
            proof.deadRules().size(), proof.solveTimeMs());

    // Inspect concrete counterexamples when defects exist
    proof.gapWitnesses().forEach(w -> System.out.println("  GAP witness: " + w));
    proof.overlapWitnesses().forEach(o -> System.out.println("  OVERLAP rules " + o.ruleNumbers() + ": " + o.witnessInputs()));
    proof.deadRules().forEach(d -> System.out.println("  DEAD rule #" + d.ruleNumber() + " (" + d.kind() + ", shadowed by " + d.shadowedByRules() + ")"));
}
```

Custom solver limits (per-query timeout, max witnesses, overlap checks on `FIRST`/`PRIORITY`/`COLLECT`):

```java
DmnVerifierOptions opts = DmnVerifierOptions.defaults()
        .withTimeoutSeconds(10.0)
        .withCheckOverlapsForAllHitPolicies(true);
DmnTableHealthProof proof = verifier.verifyModel(compiled, opts).get("RiskBand");
```

### 3.3 Counterfactuals via CLI (`dmnc counterfactual --solver cp-sat`)

When `dmn-verifier-ortools` is on the classpath, pass `--solver cp-sat` to minimize the encoded objective `10_000 * changedFields + sum(cellIndexDistance)` over the coordinate-compressed cell partition (prioritizing fewer changed fields, then closer boundary cells, not continuous numeric L1 distance) while locking `--immutable` fields:

```bash
java -cp "dmn-compiler-1.7.0-cli.jar:dmn-verifier-ortools-1.7.0.jar:ortools-java-9.14.6206.jar" \
  io.finmsg.dmn.compiler.cli.DmnDslCli counterfactual loan-policy.decision \
  --decision Approval \
  --target '"APPROVED"' \
  --input '{"CreditScore":600,"Income":50000,"HasCollateral":false,"Country":"US"}' \
  --immutable Country \
  --solver cp-sat \
  --format json
```

Every CP-SAT candidate is **self-verified against `DmnRuntime`** before being returned. Both Java (`CounterfactualResult.solverStatus()`) and CLI/MCP JSON (`"solverStatus"`) surface an explicit enum (`OPTIMAL`, `FEASIBLE`, `INFEASIBLE`, `TIMEOUT`, `HEURISTIC`, `UNSUPPORTED`) so solver-proven `OPTIMAL` results are never conflated with time-bounded `FEASIBLE` or heuristic outputs. Immutable fields with `null` or unencoded baseline values are never silently modified. If no valid input exists within the modeled domain and immutability constraints, CP-SAT returns `NOT_FOUND_WITHIN_BUDGET` with `solverStatus=INFEASIBLE` (or `UNSUPPORTED` / `TIMEOUT`) and an explicit explanation.

### 3.4 100%-Coverage DRG Witness Synthesis (`DmnOrToolsDrgWitnessSynthesizer`)

```java
DmnOrToolsDrgWitnessSynthesizer synthesizer = new DmnOrToolsDrgWitnessSynthesizer();
var report = synthesizer.synthesize(compiled);

System.out.printf("Rules: %d total, %d covered, %d dead (%.1f%% live-rule coverage)%n",
        report.totalRules(), report.coveredRules(), report.deadRules(),
        report.liveRuleCoveragePercent());

for (var w : report.witnesses()) {
    System.out.printf("  %s#rule-%d: inputs=%s -> outputs=%s%n",
            w.decisionName(), w.ruleNumber(), w.rootInputs(), w.expectedOutputs());
}
```

### 3.5 VS Code CodeLens & 1-Click Witness Tests

1. Open any `.decision` file in VS Code with the DMN extension installed (and `dmn-verifier-ortools` on the LSP server classpath).
2. Click **`✓ Prove Table Health`** directly above any `decision ... table { ... }` block (or run **DMN: Prove Table Health (CP-SAT)** from the Command Palette).
3. Review the proof summary (completeness, gap count, overlap count, dead rules, solve time).
4. If gaps or overlaps are found, click **"Insert Witness Tests"** to append executable `test "..." { given ... expect ... }` blocks directly to the `.decision` file, then click **`▶ Run Test`** to verify your fix.

---

## 4. Applied Showcase: Fraud Detection Threshold Calibration (`DmnFraudThresholdOptimizer`)

Beyond proving existing tables healthy, OR-Tools CP-SAT can **optimize numeric DMN thresholds directly against labeled historical fraud transactions** to minimize false positives while enforcing a hard regulatory fraud-recall floor.

In `FraudThresholdOptimizationShowcaseTest` (200 labeled transactions: 160 legitimate including corporate payments up to \$8,500, plus 40 fraud rings across amount, velocity, and risk-score patterns), CP-SAT (`DmnFraudThresholdOptimizer.calibrate(...)`) proved global optimality in **847 ms**:

| Policy | Thresholds (`Amount`, `Velocity24h`, `RiskScore`) | False Positives (FPR) | False Negatives (Recall) | Precision | `DmnRuntime` Parity |
| --- | --- | ---: | ---: | ---: | --- |
| **Legacy (hand-tuned)** | `>= 3500`, `>= 6`, `>= 55` | **86** (`53.75%`) | `0` (`100.00%`) | `31.75%` | — |
| **CP-SAT Optimal** | `>= 8458`, `>= 8`, `>= 68` | **0** (`0.00%`) | `0` (`100.00%`) | **`100.00%`** | **`200 / 200`** (`isHealthy() == true`) |

```java
DmnFraudThresholdOptimizer optimizer = new DmnFraudThresholdOptimizer();
var res = optimizer.calibrate(
        corpus,
        new DmnFraudThresholdOptimizer.Thresholds(3_500, 6, 55),
        1,   // false-positive weight
        5,   // false-negative weight
        2,   // hard cap: at most 2 missed frauds (>= 95% recall)
        DmnVerifierOptions.defaults());

// res.calibratedDsl() is a ready-to-compile .decision model verified on DmnRuntime
```

---

## 5. Dynamic Invocation via Antigravity & MCP

Both formal table-health proofs and dynamic fraud-threshold calibration are exposed as zero-coupling `ServiceLoader` MCP tools on `dmn-lsp --mcp`:

- **`dmn_prove_table_health`**: pass `path` (or inline `source`) and optional `decision` to get formal CP-SAT completeness/overlap/dead-rule proofs plus ready-to-insert `.decision` witness tests.
- **`dmn_calibrate_thresholds`**: pass labeled transaction `samples` (`[{amount, velocity24h, riskScore, actualFraud}]`), optional `baseline`, and `maxAllowedFalseNegatives` to compute globally optimal fraud thresholds and a compiled, `DmnRuntime`-verified `.decision` policy dynamically from chat.

To enable OR-Tools on your Antigravity MCP server, launch `DmnLspServerMain` with `dmn-verifier-ortools` and `ortools-java` on `-cp`:

```json
{
  "mcpServers": {
    "dmn": {
      "command": "java",
      "args": [
        "-cp",
        "dmn-lsp-1.7.0-server.jar:dmn-verifier-ortools-1.7.0.jar:ortools-java-9.14.6206.jar",
        "io.finmsg.dmn.lsp.DmnLspServerMain",
        "--mcp",
        "--workspace",
        "/path/to/your/workspace"
      ]
    }
  }
}
```

