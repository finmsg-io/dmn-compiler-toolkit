# Release 1.6.0 work package — Adoption Workflow, Explainability & Policy Replay

Date: 2026-12-13. Status: **planned** — follows `v1.5.1` (all `v1.5.0` assessment hardening, Astro Starlight migration, and Pass 1 documentation cleanup were moved to `prompts/details/release-1.5.1-work-package.md`).
Baseline: `v1.5.1` (`feature/prep-v1.5.1`).

---

## Execution progress (`v1.6.0`)

| Slice | Priority | Status | Key verified evidence |
| --- | --- | --- | --- |
| `R16-06` | High | Planned | Define the single end-to-end adoption acceptance scenario & expected results (one realistic model, one default packaging target, explicit inputs/outputs/policy-change cases) before implementing tracing and replay |
| `R16-07` | High | Planned | Cross-cutting interpreter tracing & explainability (`dmn-runtime` / `dmn-compiler`, consumed by CLI, MCP, Workbench, and `IDEA-009`): optional tracing with result-preservation proof, `matchedRuleIds` vs. `selectedRuleIds`, dynamically evaluated dependencies, and intermediate values |
| `R16-08` | High | Planned | Policy replay & comparison (`dmnc diff` / `dmn_diff_policy`): explicit dataset replay using FEEL-aware equality, reporting output changes, runtime/compilation errors, and trace differences separately, explicitly bounded to the supplied dataset |
| `R16-09` | Medium | Planned | Realistic Apache Flink append-only streaming enrichment example (`examples/`): deterministic inputs and asserted outputs, malformed input handling, null handling, and explicit model-version boundary |
| `R16-10` | Medium | Planned | Executable end-to-end adoption walkthrough (CI-tested): import -> edit -> synthesize -> explain -> replay diff -> package for the default target, with secondary deployment targets as optional extensions |
| `R16-11` | Medium | Planned | **Pre-release documentation rerun (Pass 2):** Re-run the `R151-07` documentation refinement, refactoring, and actualization pass after `R16-06`..`R16-10` land so all `v1.6.0` capabilities (tracing, policy diff, Flink streaming example, E2E walkthrough) are documented concisely in Astro Starlight with zero outdated noise, persona alignment, humble asset-focused tone, and green `verify_documentation.py` + Starlight build |

---

## 1. Core `1.6.0` Adoption Workflow, Explainability & Documentation Slices (`R16-06`..`R16-11`)

Sequenced acceptance-scenario-first so all slices converge into one cohesive user workflow rather than disconnected features:

1. **`R16-06` — Adoption Acceptance Scenario & Expected Results:**
   - Choose one realistic multi-decision model (with a realistic v1 -> v2 policy revision) and one default packaging target.
   - Define the concrete acceptance inputs, expected decision outputs, expected rule-hit traces, and expected v1-vs-v2 policy-change deltas before implementing `R16-07` and `R16-08`.
2. **`R16-07` — Cross-Cutting Interpreter Tracing & Explainability (`dmn-runtime` / `dmn-compiler`):**
   - Implement optional interpreter tracing as a cross-cutting runtime/compiler capability (with `IDEA-009`, CLI, MCP `dmn_evaluate`, and DMN Workbench as consumers).
   - Capture stable decision/rule identities, **both `matchedRuleIds` and `selectedRuleIds`** (distinguishing predicate matching from hit-policy selection under `FIRST` / `PRIORITY`), **dynamically evaluated dependencies** (distinct from the static DRG), and intermediate decision values.
   - Enforce a strict result-preservation invariant (`evaluate(inputs) == evaluateWithTrace(inputs).result`) and zero overhead when tracing is disabled.
3. **`R16-08` — Bounded Policy Replay & Comparison (`dmnc diff` / `dmn_diff_policy`):**
   - Compare two models (v1 vs. v2) against an explicit dataset using **FEEL-aware value comparison** (exact `BigDecimal` numeric equality, null, temporal, list, and context semantics).
   - Report **output changes**, **compilation/runtime errors**, and **trace differences** (e.g., same output produced by a different rule) separately.
   - Explicitly document and report that unchanged replay results establish equivalence **only for the supplied dataset**, never universal policy equivalence.
4. **`R16-09` — Realistic Apache Flink Append-Only Streaming Enrichment Example:**
   - Add a runnable, CI-verified Flink append-only streaming enrichment example with deterministic inputs and asserted outputs.
   - Explicitly cover malformed inputs, null handling, and the model-version boundary.
5. **`R16-10` — Executable End-to-End Adoption Walkthrough:**
   - Deliver one CI-tested walkthrough tying `import -> edit -> synthesize -> explain -> replay diff -> package` together on the `R16-06` model and default packaging target, keeping secondary deployment targets (e.g., Rust, WASM, Spark, Flink, gRPC) as optional extensions.
6. **`R16-11` — Refine, Refactor & Actualize Documentation (Pre-Release Pass 2 for `v1.6.0`):**
   - **Mandatory pre-release rerun:** Re-apply the `R151-07` standards across `docs/`, `docs-site/`, `README.md`, guides, and architecture chapters after `R16-06`..`R16-10` complete so all new `v1.6.0` features (tracing, policy diff, Flink streaming example, E2E walkthrough) are covered cleanly.
   - Maintain concise, noise-free prose, zero ideation/Business Model Canvas links, persona-driven Starlight UX, consistent code blocks, humble asset-focused tone, and green `python tools/verify_documentation.py` + `npm --prefix docs-site run build`.

---

## 2. Explicitly Deferred Scope (Post-`1.6.0` / Demand-Gated)

- **Deferred until concrete external adopter pull:** KQL (`IDEA-012`), ONNX (`IDEA-018`), SHACL compiler (`IDEA-020`), repository split (`IDEA-017`, deferred by `ADR-0028`), Flow Level 2, and BPMN TCK.
- **Bounded pilots only (require representative domain data & acceptance cases):** Policy Optimizer (`IDEA-002`), Payment Optimization (`IDEA-013`), and Sanctions Triage (`IDEA-019`).
- **Ideation repository cleanup (tracked alongside `1.6.0`):** Mark competing DMNIR (`SPEC-001` / `proto/dmn_ir_v1.proto`) and drifted DSL (`SPEC-002`) specs as historical/superseded pointing to the production authority, reconcile proposal statuses and broken relative links, and separate commercial claims into a Hypothesis Register.
