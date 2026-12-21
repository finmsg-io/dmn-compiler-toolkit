# ADR-0030 — Formal Decision-Table Verification & Counterfactual Solving via Google OR-Tools CP-SAT

| Field | Value |
| --- | --- |
| Status | Accepted (Target: `v1.7.0`) |
| Decision | ADR-0030 |
| Date | 2026-12-21 |
| Delivery target | `1.7.0` |

## Context

Static heuristic checks over DMN decision tables can detect trivial syntactically identical rows or single-column gaps, but they cannot **mathematically prove** completeness, disjointness (`UNIQUE` / `ANY` overlap freedom), or rule reachability (dead/shadowed rules) across multi-column numeric ranges, boolean combinations, and string enumerations. Similarly, brute-force or random sampling cannot guarantee finding minimal counterexample witnesses or optimal counterfactual input changes when input domains are large or continuous.

Google OR-Tools (`com.google.ortools:ortools-java`) ships an industrial-strength, Apache-2.0 licensed **CP-SAT** constraint programming solver with prebuilt native JNI binaries for Linux, Windows, and macOS.

This ADR defines the module boundary, exact coordinate-compression encoding, proof semantics, and zero-runtime-impact guarantee for **`io.finmsg.dmn:dmn-verifier-ortools`**.

---

## Decision

### 1. Optional Module Boundary & Zero Impact on `dmn-runtime`

- **Maven module:** `io.finmsg.dmn:dmn-verifier-ortools` (optional module in the single monorepo per [ADR-0028](adr-0028-release-1-5-capability-and-topology-decision.md)).
- **Compile dependencies:** `dmn-runtime-ir`, `dmn-compiler`, and `com.google.ortools:ortools-java` (`9.14.6206`, aligned with the workspace `protobuf-java` `4.31.1` convergence constraint).
- **Strict runtime isolation:** `dmn-runtime`, `dmn-runtime-ir`, `dmn-compiler`, and all code generators (`java`, `rust`, `sparksql`, `flinksql`, `kql`, `grpc`) **never** depend on `dmn-verifier-ortools` or OR-Tools native libraries ([ADR-0017](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)).

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    DMN[".dmn / .decision"] --> Comp["dmn-compiler"]
    Comp --> IR["RuntimeDecisionTable\n(Runtime IR)"]
    IR --> Enc["Exact Domain Decomposition\n(Numeric / Bool / String)"]
    Enc --> Solver["OR-Tools CP-SAT\n(dmn-verifier-ortools)"]
    Solver --> Proof["DmnTableHealthProof\nCompleteness · Overlap · Dead Rules"]
    Solver --> Witness["Concrete Counterexample\nWitness Inputs"]
```

### 2. Exact Coordinate-Compression Encoding (Zero Discretization Error)

Rather than approximating continuous `BigDecimal` ranges with coarse integer grids:

- **Numeric columns (`NUMBER`):** Collect all distinct finite numeric breakpoints $b_0 < b_1 < \dots < b_{k-1}$ from rule unary tests and optional `allowedValues`. Partition $\mathbb{R}$ into $2k + 1$ exact atomic cells: $(-\infty, b_0), \{b_0\}, (b_0, b_1), \{b_1\}, \dots, (b_{k-1}, +\infty)$. Each cell maps to a single CP-SAT `IntVar` value with an exact `BigDecimal` representative witness (e.g., $b_0 - 1$, $b_0$, $(b_i + b_{i+1}) / 2$, $b_{k-1} + 1$). Open vs. closed interval boundaries, arbitrary decimal scales, and unbounded ranges are preserved **exactly** with zero `long` overflow.
- **Boolean columns (`BOOLEAN`):** Exact 2-cell domain `{false, true}`.
- **String columns (`STRING`):** Exact domain of all referenced string constants plus an explicit `"__OTHER__"` sentinel cell for any unmentioned string (omitted when `allowedValues` closes the enumeration).
- **Allowed values:** When an input column specifies `allowedValues`, the column's `IntVar` domain is restricted to cells satisfying `allowedValues` before solving.
- **Explicit unsupported boundary:** Columns with non-constant expressions, dynamic runtime calls, or unsupported temporal/list unary tests are explicitly reported as `ProofStatus.UNSUPPORTED` with diagnostic reasons rather than returning unsound proofs.

### 3. Formal Proofs & Counterexample Witnesses

For each verifiable `RuntimeDecisionTable`:

1. **Completeness (Gap Proof):** Solve $\sum_r R_r = 0$.
   - `INFEASIBLE` → `ProofStatus.PROVED` (no input in the domain misses all rules).
   - `FEASIBLE` / `OPTIMAL` → `ProofStatus.COUNTEREXAMPLE_FOUND` with up to `maxWitnesses` concrete gap witnesses via no-good cuts.
2. **Overlap (Disjointness Proof):** Solve $\sum_r R_r \ge 2$ (for `ANY`, restricted to rule pairs with distinct output expressions).
   - `INFEASIBLE` → `ProofStatus.PROVED` (no input triggers conflicting rules).
   - `FEASIBLE` / `OPTIMAL` → `ProofStatus.COUNTEREXAMPLE_FOUND` returning colliding 1-based rule numbers and concrete witness inputs.
3. **Dead / Shadowed Rule Proof:** For each rule $r$:
   - Solve $R_r = 1$ (if `INFEASIBLE` → `DeadRuleKind.UNREACHABLE`).
   - For `FIRST` / `UNIQUE` / `PRIORITY`, solve $R_r = 1 \land \bigwedge_{k \prec r} (R_k = 0)$ (if `INFEASIBLE` → `DeadRuleKind.SHADOWED` with the shadowing predecessor rules; if `FEASIBLE` → record a concrete live-rule witness).

### 4. Bounded Determinism

- Every CP-SAT solve enforces a configurable wall-clock timeout (`DmnVerifierOptions.timeoutSeconds()`, default `5.0s`) and deterministic single-worker search (`num_search_workers = 1`, fixed random seed) so proofs and witnesses are reproducible across CI runs.

---

## Consequences

- **Positive:**
  - Provides mathematically sound completeness, overlap, and dead-rule proofs with concrete counterexamples that can be executed directly against `DmnRuntime` for self-verification.
  - Exact cell decomposition handles arbitrary `BigDecimal` precision and unbounded ranges without discretization bugs.
  - Zero footprint on `dmn-runtime` or GraalVM native CLI binaries unless opted into.
- **Negative / Trade-offs:**
  - Pulls OR-Tools native JNI binaries for consumers that opt into `dmn-verifier-ortools`.
  - Non-constant unary tests (e.g., cross-column arithmetic inside a cell) currently return `UNSUPPORTED` in `OR-01` and are reserved for future DRG-level linear encoding in `OR-02`.

## References

- [ADR-0017 — Runtime independence and minimal dependency boundary](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)
- [ADR-0028 — Release 1.5 capability selection and monorepo topology](adr-0028-release-1-5-capability-and-topology-decision.md)
