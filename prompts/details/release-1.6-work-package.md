# Release 1.6.0 work package — Release Evidence Hardening & Next-Cycle Capabilities

Date: 2026-12-10. Status: **active (`feature/prep-rel-v1.6`)** — initialized from `main` (`a71d5605`) following `v1.5.0` publication.
Baseline: `v1.5.0` (`6332e7de` + CI/release follow-ups `bec6f72a`, `a71d5605`).

---

## Execution progress (`feature/prep-rel-v1.6`)

| Slice | Priority | Status | Key verified evidence |
| --- | --- | --- | --- |
| `R16-01` | High | Done | Added explicit Apache Flink SQL TCK gate (`-Ptck-flink -Dtck.requireFull=true`) to `.github/workflows/publish-release.yml` (`verify-release` job) and retained `tck-accounting-optimized-flinksql-hybrid.json` as an Actions artifact |
| `R16-02` | Medium | Done | Expanded `dmn-generator-rust/tests/wasm_abi.rs` across `0001` (strings, nulls, error envelope), `0087` (nested records, booleans, exact `DECIMAL128`, null output), and `0014` (decimals, list of records); fail when `CI=true` and `node` is missing; installed Node.js in `.github/workflows/rust-ci.yml`; documented exact Rust TCK vs. `wasm_abi` parity scope |
| `R16-03` | Medium | Done | Added early `editors/vscode` compile and `.vsix` packaging validation inside `verify-release` (before Maven Central upload) in `.github/workflows/publish-release.yml` and added VS Code TypeScript compile check to `.github/workflows/ci.yml` |
| `R16-04` | Low | Done | Updated `docs/architecture/backend-parity-matrix.md` (added `dmn-generator-flinksql` and exact `wasm_abi` boundary) and `docs/todos/dmn-lsp.md` (reflected all 11 shipped MCP tools, DMN Workbench MCP App, `.dmn` XML support, and `v1.5.0` deliverables) |
| `R16-05` | Medium | Done | Committed `editors/vscode/package-lock.json` so `npm ci` + `npm run compile` passes deterministically in `ci.yml`, and updated `tools/generate_checksums.py` (+ `test_generate_checksums.py`) to include `editors/vscode/*.vsix` in `checksums.sha256` |
| `R16-06` | High | Planned | Define the single end-to-end adoption acceptance scenario & expected results (one realistic model, one default packaging target, explicit inputs/outputs/policy-change cases) before implementing tracing and replay |
| `R16-07` | High | Planned | Cross-cutting interpreter tracing & explainability (`dmn-runtime` / `dmn-compiler`, consumed by CLI, MCP, Workbench, and `IDEA-009`): optional tracing with result-preservation proof, `matchedRuleIds` vs. `selectedRuleIds`, dynamically evaluated dependencies, and intermediate values |
| `R16-08` | High | Planned | Policy replay & comparison (`dmnc diff` / `dmn_diff_policy`): explicit dataset replay using FEEL-aware equality, reporting output changes, runtime/compilation errors, and trace differences separately, explicitly bounded to the supplied dataset |
| `R16-09` | Medium | Planned | Realistic Apache Flink append-only streaming enrichment example (`examples/`): deterministic inputs and asserted outputs, malformed input handling, null handling, and explicit model-version boundary |
| `R16-10` | Medium | Planned | Executable end-to-end adoption walkthrough (CI-tested): import -> edit -> synthesize -> explain -> replay diff -> package for the default target, with secondary deployment targets as optional extensions |
| `R16-11` | Medium | In Progress (Pass 1) | Refine, refactor, and actualize documentation (`docs/`, `docs-site/`, `README.md`): concise content with zero outdated noise/chatter; remove all ideation & Business Model Canvas links; persona-driven structure; serious, professional Astro Starlight UX; humble, evidence-backed tone emphasizing real assets; green `verify_documentation.py` + Starlight build. **Pre-release gate: re-run Pass 2 after `R16-06`..`R16-10` before tagging `v1.6.0`** |

---

## 1. Release `v1.5.0` Assessment Hardening Slices (`R16-01`..`R16-04`)

1. **`R16-01` — Explicit Flink SQL Release TCK Gate (High):**
   - `tck.backend=all` covers interpreter, direct Java, portable Java, and Spark; Apache Flink SQL (`flinksql`) requires explicit selection (`-Ptck-flink -Dtck.backend=flinksql`).
   - Add an explicit Flink SQL TCK verification step inside `verify-release` in `.github/workflows/publish-release.yml` and upload `dmn-tck-runner/target/tck-accounting-optimized-flinksql-hybrid.json` so every release tag proves its `3,437 / 3,437` native Flink SQL result on the exact tagged commit.
2. **`R16-02` — Expanded WebAssembly ABI Conformance Evidence & Non-Optional Node Execution (Medium):**
   - Expand `dmn-generator-rust/tests/wasm_abi.rs` beyond the single string fixture to verify exact decimals (including negative/high-scale values), ISO dates/temporals, `null`, lists, nested records, and error envelopes through both `wasm_abi::eval_json_str` and real `wasm32-unknown-unknown` Node.js `WebAssembly.instantiate` execution.
   - Make missing `node` fail the test when `CI=true` (instead of silently skipping), and run Node `.wasm` ABI verification in `.github/workflows/rust-ci.yml`.
   - Explicitly distinguish Rust `evaluate(&BTreeMap)` TCK conformance (`3,437 / 3,437`) from `wasm_abi` JSON C-ABI & Playwright browser E2E coverage in `docs/guides/webassembly-guide.md` and `docs/architecture/backend-parity-matrix.md`.
3. **`R16-03` — Early Editor Compilation & VSIX Packaging Validation (Medium):**
   - Validate `editors/vscode` TypeScript compilation in `.github/workflows/ci.yml`.
   - Run `scripts/install-vscode-plugin.sh --skip-maven-build --skip-install` inside `verify-release` in `.github/workflows/publish-release.yml` (before `publish-release` / Maven Central deploy) so any editor packaging failure aborts the release before immutable Maven publication.
4. **`R16-04` — Documentation & Parity Matrix Consistency (Low):**
   - Add `dmn-generator-flinksql` and the updated `wasm_abi` boundary to `docs/architecture/backend-parity-matrix.md`.
   - Update `docs/todos/dmn-lsp.md` to reflect all 11 shipped MCP tools, the DMN Workbench MCP App (`ui://dmn/workbench.html`), `.dmn` XML DRG/scenario synthesis, and completed `v1.5.0` items.

---

## 2. Core `1.6.0` Adoption Workflow, Explainability & Documentation Slices (`R16-06`..`R16-11`)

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
6. **`R16-11` — Refine, Refactor & Actualize Documentation:**
   - **Content refinement & noise removal:** Refactor `docs/`, `docs-site/`, `README.md`, guides, architecture chapters, and module TODOs to be concise yet clear and understandable; cut outdated noise, redundant history/chatter, and stale MkDocs/old-version references.
   - **Link hygiene:** Remove **all** links to ideation repositories/directories and the Business Model Canvas across maintained docs and `README.md`.
   - **Persona-driven structure:** Reorganize navigation, landing paths, and guides around concrete adopter personas (e.g., DMN Modeler & Analyst, Java / JVM Developer, Rust / WebAssembly Developer, Data & Streaming Engineer for Spark/Flink, Enterprise Architect, IDE/MCP Integrator).
   - **Astro Starlight craft:** Use Astro Starlight's native capabilities (structured sidebar, cards, tabs, steps, callouts, clean typography/theme) to deliver a serious, professional, no-nonsense technical documentation experience.
   - **Editorial tone:** Keep the voice **humble and grounded**, letting verified engineering assets (TCK conformance, deterministic compilation, multi-backend parity, benchmarks, tooling) speak for themselves without hype.
   - **Pre-release rerun gate (mandatory):** Run **Pass 1** now to establish the clean persona-driven Starlight structure, tone, and link hygiene, and **re-run Pass 2 before tagging `v1.6.0`** (after `R16-06`..`R16-10` complete) so all Release 1.6 capabilities (tracing, policy diff, Flink streaming example, and E2E walkthrough) are documented to the same standard.
   - **Verification:** Both `python tools/verify_documentation.py` and `npm --prefix docs-site run build` must pass cleanly.

## 3. Explicitly Deferred Scope (Post-`1.6.0` / Demand-Gated)

- **Deferred until concrete external adopter pull:** KQL (`IDEA-012`), ONNX (`IDEA-018`), SHACL compiler (`IDEA-020`), repository split (`IDEA-017`, deferred by `ADR-0028`), Flow Level 2, and BPMN TCK.
- **Bounded pilots only (require representative domain data & acceptance cases):** Policy Optimizer (`IDEA-002`), Payment Optimization (`IDEA-013`), and Sanctions Triage (`IDEA-019`).
- **Ideation repository cleanup (tracked alongside `1.6.0`):** Mark competing DMNIR (`SPEC-001` / `proto/dmn_ir_v1.proto`) and drifted DSL (`SPEC-002`) specs as historical/superseded pointing to the production authority, reconcile proposal statuses and broken relative links, and separate commercial claims into a Hypothesis Register.
