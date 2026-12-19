# Release 1.5.2 work package (retargeted from 1.6.0) — Adoption Workflow, Explainability & Policy Replay

Date: 2026-12-13 (retargeted to `v1.5.2` on 2026-12-19 so `v1.6.0` is reserved for Kafka Streams / `IDEA-022`). Status: **active (`feature/prep-v1.5.2`)** — follows `v1.5.1` (all `v1.5.0` assessment hardening, Astro Starlight migration, and Pass 1 documentation cleanup were shipped in `v1.5.1`).
Baseline: `v1.5.1` (`main` `34e1afb0`).

---

## Execution progress (`feature/prep-v1.5.2`)

| Slice | Priority | Status | Key verified evidence |
| --- | --- | --- | --- |
| `R16-06` | High | Done | Defined canonical v1 -> v2 Payment Release Policy acceptance scenario (`examples/adoption-walkthrough/payment-release-v1.decision`, `payment-release-v2.decision`, 6-case `dataset.json`, `acceptance-spec.md`) with default packaging target (`DMNIR v1.0` + Generated Java) |
| `R16-07` | High | Done | Implemented cross-cutting interpreter tracing (`DmnDecisionTrace`, `DmnExecutionTrace`, `DmnTracedEvaluationResult`, `DmnRuntime.evaluateWithTrace`) with zero overhead when disabled, `DmnCompiledModel.evaluateWithTrace`, `dmnc eval --trace`, and MCP `dmn_evaluate` `trace: true` (`DmnRuntimeTracingTest`, `DmnTracingAndPolicyDiffTest`, `DmnMcpServerTest`) |
| `R16-08` | High | Done | Implemented bounded policy replay diff (`DmnPolicyDiff`, `SimpleJsonParser`, `dmnc diff --dataset`, MCP `dmn_diff_policy` tool #12) using FEEL-aware equality (`DmnRuntime.equal`), reporting `OUTPUT_CHANGED`, `TRACE_CHANGED_ONLY`, `ERROR`, and `UNCHANGED` separately with explicit bounded-dataset scope disclaimer |
| `R16-09` | Medium | Done | Added realistic Apache Flink 2.3.1 append-only streaming enrichment example (`examples/flink-streaming-enrichment/payment-enrichment-v1.decision`, `README.md`) and CI-verified `FlinkStreamingEnrichmentExampleTest` covering valid rows, null handling, malformed inputs, and explicit `model_version` boundary |
| `R16-10` | Medium | Done | Added executable CI-tested end-to-end adoption walkthrough (`examples/adoption-walkthrough/README.md`, `AdoptionWalkthroughEndToEndTest`) proving `check -> test -> synthesize -> eval --trace -> diff -> compile (.dmnir) + DmnJavaGenerator` |
| `R16-11` | Medium | Done | **Pre-release documentation rerun (Pass 2):** Normalized fenced code block spacing across 13 maintained docs, unified Expressive Code framing in `docs-site/src/styles/custom.css`, documented `dmnc eval --trace`, `dmnc diff`, `dmn_diff_policy` (12 MCP tools), Flink streaming example, and E2E walkthrough across Starlight guides; `verify_documentation.py` and `npm --prefix docs-site run build` (`93` pages) passed |
| `R16-12` | High | Done | **IDEA-027 `C0` contracts & golden vectors:** Froze `docs/assets/fixture-v1.schema.json`, `docs/assets/exact-value-codec-vectors-v1.json`, `docs/specs/decision-devx-contracts-v1.md`, and implemented shared `DmnOutcomeStatus` (`dmn.outcome/1`), `DmnValueCodec`, `DmnFixture`, `DmnFixtureLoader`, and `DmnFixtureException` (`DmnFixtureAndCodecTest` 3/3 passed) |
| `R16-13` | High | Done | **IDEA-027 `P0` CLI & starter:** Hardened `dmnc diff --dataset` and MCP `dmn_diff_policy` with shared `DmnFixtureLoader` (rejecting missing/non-object `inputs` with `file`/`recordIndex`/`fieldPath`), standardized `dmn.outcome/1` exit codes (`0`–`4`) + `--next-step` hints, and added CI-verified `examples/starter-workspace/` (`StarterWorkspaceEndToEndTest`, `DmnDslSpanAndCliJsonTest`, `DmnTracingAndPolicyDiffTest`, `DmnMcpServerTest`) |
| `R16-14` | High | Done | **IDEA-027 `P0` VS Code loop:** Added `dmn/evaluateDecision` (DRG-derived required inputs, trace, null-origin summary) and `dmn/compareScenario` (duplicate-and-compare + threshold diff) in `dmn-lsp`, plus `editors/vscode/src/tryDecisionPanel.ts` (`dmn.tryDecision` with useful empty states, preserved inputs on error, and `WorkspaceEdit`-backed reviewed case save; `npm --prefix editors/vscode run compile` and `DmnDevxLspAndCodexSmokeTest` passed) |
| `R16-15` | High | Done | **IDEA-027 `P0` Codex MCP smoke:** Added plain-MCP setup & review-guardrail guide (`docs/guides/codex-mcp-setup.md`, non-blocking fallback documented for hosts without custom plugin packaging) and CI-verified stdio JSON-RPC 2.0 smoke test (`DmnDevxLspAndCodexSmokeTest` covering `initialize`, 12-tool discovery, `dmn_check`, `dmn_evaluate --trace`, `fixture/v1` `dmn_diff_policy`, and malformed-fixture recovery) |
| `R16-16` | High | Done | **IDEA-027 `P1` Schema forms, fixture picker & exact-decimal boundary stepper:** Added `DmnInputSchema`, `DmnBoundaryStepper` (exact `BigDecimal` stepping + flip-point detection), `dmn/inputSchema` & `dmn/stepBoundary` LSP endpoints, and VS Code stepper/schema integration (`DmnDevxP1CapabilitiesTest`, `DmnDevxLspAndCodexSmokeTest`) |
| `R16-17` | High | Done | **IDEA-027 `P1` Live rule-match/coverage gutters, target preflight & full null provenance:** Added `DmnTargetPreflight`, multi-hop backward null-provenance chains (`chain`), `dmn/ruleCoverage` & `dmn/targetPreflight` LSP endpoints, and VS Code inline winning/shadowed gutter decorations + `dmn.targetProfile` preflight warnings |
| `R16-18` | High | Done | **IDEA-027 `P1` Replay bundle, PR review card (`--format pr-md`), `.dmn-evidence.json` & CI regression gates:** Added `DmnPrReviewCard`, `DmnEvidenceReport`, `DmnReplayBundle` (`createJson`/`verify`), and `dmnc diff --format pr-md --evidence <file> --bundle-out <file> --fail-on-output-change --fail-on-trace-change` |
| `R16-19` | Medium | Done | **IDEA-027 `P1` Session recovery, payload sanitizer, searchable navigation & redacted export:** Added `DmnPayloadSanitizer` (PII redaction + >15-digit float-precision `$dmnType: decimal` protection + unknown-input filtering), `dmnc sanitize`, `dmn/sanitizePayload`, VS Code `workspaceState` session recovery, `dmn.searchDecisionSymbols`, and redacted report export |
| `R16-20` | Medium | Done | **IDEA-027 `P1` Target-selected synthesis UX & hit-policy overlap explainer:** Added `DmnTargetedSynthesizer` (`RUNTIME_CONFIRMED` / `INFEASIBLE` / `UNSUPPORTED_TARGET` / `NOT_FOUND_WITHIN_BUDGET` + `FIRST` vs. `UNIQUE` overlap explainer), `dmn/synthesizeTarget`, `dmn/explainOverlaps`, and VS Code `dmn.explainOverlaps` |
| `R16-21` | Medium | Done | **IDEA-027 `P2` `init`/`doctor`, signature help, references, safe rename & quick fixes:** Added `DmnProjectScaffolder` (`dmnc init` + `dmnc doctor`), LSP & VS Code `textDocument/signatureHelp`, `textDocument/references`, cross-overlay `textDocument/rename`, and `textDocument/codeAction` quick fixes (`DmnDevxP2CapabilitiesTest`, `DmnDevxLspAndCodexSmokeTest`, `tsc` clean) |
| `R16-22` | Medium | Done | **IDEA-027 `P2` Watch mode, affected-test execution, model linting & build profiles:** Added `DmnModelLinter` (`dmnc lint`, separating `PROVEN` vs. `HEURISTIC`), `DmnBuildProfile` (`dmnc build --profile`), `DmnAffectedTestSelector` (`dmnc test --affected` with conservative full-run fallback + SHA-256 source digest), and `dmnc watch` (`DmnDevxP2CapabilitiesTest`) |
| `R16-23` | Medium | Done | **IDEA-027 `P3` Bounded counterfactual search & recorded trace replay:** Added `DmnCounterfactualSearcher` (`dmnc counterfactual` / `dmn/counterfactual` honoring `immutableFields` & budget with honest status), `DmnTraceReplay` (`dmn/traceReplay` ordered `TRACE_REPLAY` frames), and VS Code UI (`DmnDevxP3CapabilitiesTest`, `DmnDevxLspAndCodexSmokeTest`, `tsc` clean) |

---

## 1. Core `1.5.2` Adoption Workflow, Explainability & Documentation Slices (`R16-06`..`R16-11`)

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
6. **`R16-11` — Refine, Refactor & Actualize Documentation (Pre-Release Pass 2 for `v1.5.2`):**
   - **Mandatory pre-release rerun:** Re-apply the `R151-07` standards across `docs/`, `docs-site/`, `README.md`, guides, and architecture chapters after `R16-06`..`R16-10` complete so all new `v1.5.2` features (tracing, policy diff, Flink streaming example, E2E walkthrough) are covered cleanly.
   - Maintain concise, noise-free prose, zero ideation/Business Model Canvas links, persona-driven Starlight UX, consistent code blocks, humble asset-focused tone, and green `python tools/verify_documentation.py` + `npm --prefix docs-site run build`.

---

## 2. Unified Decision DevX MVP (IDEA-027 `C0 + P0`, `R16-12`..`R16-15`)

Primary persona: a developer modifying an existing decision policy and proving its impact.
Scope extended to include **IDEA-027 `P1 + P2 + P3`** (`R16-16`–`R16-23`).

| Slice | Scope | Exit gate |
| --- | --- | --- |
| **R16-12** (`C0`) | Freeze `fixture/v1` JSON schema + migration/deprecation rules, exact-value codec golden vectors (decimals, null/missing, nested lists, temporals), `dmn.outcome/1` status codes, and verify Codex MCP host discovery | Example files, compatibility rules, golden vectors and Codex host discovery ratified before client work |
| **R16-13** (`P0` CLI & starter) | Harden `diff --dataset` validation (file/record/field errors instead of defaulting missing `inputs` to `{}`), implement shared JSON fixture loader, standardized CLI exit codes + `--next-step` hints, and add minimal CI-verified starter workspace | Identical fixtures produce equivalent outputs/errors across CLI and MCP; starter runs check/eval/diff cleanly in CI |
| **R16-14** (`P0` VS Code loop) | “Try this decision” panel (useful empty states, DRG-derived required inputs, preserved inputs on error) → trace + null-origin summary → `WorkspaceEdit`-backed reviewed case save → duplicate-and-compare + threshold diff | One model completes try → inspect trace/null origin → save reviewed expectation → compare threshold change in VS Code without losing inputs on error |
| **R16-15** (`P0` Codex MCP smoke) | Plain-MCP smoke workflow + setup doc for one pinned Codex host (separate model-patch vs. expectation-update review) | Verified Codex host completes check, fixture eval, policy diff and error recovery over plain MCP tools (non-blocking fallback: ship plain MCP docs if host packaging is unstable) |

---

## 3. Unified Decision DevX `P1` Extension (IDEA-027 `P1`, `R16-16`..`R16-20`)

Builds directly on the ratified `C0 + P0` contracts (`fixture/v1`, `DmnValueCodec`, `dmn.outcome/1`, `dmn-lsp` Try-Decision loop):

| Slice | Scope | Exit gate |
| --- | --- | --- |
| **R16-16** (`P1` Schema forms & boundary stepper) | Model-derived input schema (`dmn/inputSchema`), generated nested/enum/temporal forms with lossless JSON round-trip, fixture picker, and interactive exact-decimal boundary stepper across numeric thresholds (no JS binary64 rounding) | Missing/null, nested, decimal, and temporal values round-trip cleanly; stepping across thresholds preserves exact decimals |
| **R16-17** (`P1` Gutters, preflight & full null provenance) | Inline `.decision` rule-match/coverage gutters (winning/shadowed/conflicting markers and suite hit counts `14×`, `0×`), target-capability preflight squiggles for a pinned target profile, and full backward null-provenance trace | Gutter hit counts match suite results; unsupported target constructs warn in-editor before CI; null provenance traces multi-hop origins |
| **R16-18** (`P1` Replay bundle, PR card & CI gates) | Deterministic replay bundle (source/import digests, inputs, versions, settings), business-readable PR review Markdown card (`dmnc diff --format pr-md`), `.dmn-evidence.json`, and configurable CI regression failure gates | A reported case reproduces in a clean environment; seeded output/error/trace deltas are classified and gated in CI |
| **R16-19** (`P1` Recovery, sanitizer & redacted export) | VS Code session recovery (model, unsaved inputs, last case across restart), production payload sanitizer (`dmnc sanitize` / VS Code action redacting PII and flagging float-precision risks into `fixture/v1`), searchable navigation, and portable redacted case report export | Restart restores model/unsaved inputs; pasted production payload redacts PII into a valid `fixture/v1` |
| **R16-20** (`P1` Targeted synthesis & overlap explainer) | Target-selected synthesis (rule/output/error targets with honest `RUNTIME_CONFIRMED` / `INFEASIBLE` / `UNSUPPORTED_TARGET` / `NOT_FOUND_WITHIN_BUDGET` status), coverage-guided synthesis for uncovered rules, and on-demand `FIRST` vs. `UNIQUE` hit-policy overlap explainer | Every emitted witness confirms its target; bounded misses report honest status; overlaps explain `FIRST` vs. `UNIQUE` with concrete inputs |

---

## 4. Unified Decision DevX `P2` Extension (IDEA-027 `P2`, `R16-21`..`R16-22`)

| Slice | Scope | Exit gate |
| --- | --- | --- |
| **R16-21** (`P2` Onboarding & LSP authoring) | `dmnc init <dir>` (runnable starter project with pinned `1.5.2` manifest, fixture, and build profile), `dmnc doctor` (Java/CLI/LSP/workspace health diagnostics), plus LSP + VS Code `signatureHelp`, `references`, `rename` (unsaved cross-file aware), and diagnostic `codeAction` quick fixes | Cross-file edits validate unsaved changes; `init` creates a starter that passes `check`/`test`/`diff` in CI; `doctor` reports environment & version health cleanly |
| **R16-22** (`P2` Watch, affected tests, lint & build profiles) | `DmnModelLinter` (`dmnc lint`, separating proven findings from heuristics), `DmnBuildProfile` (`dmnc build --profile`, preflight + compile + copyable CLI), `DmnAffectedTestSelector` (dependency-based test selection with conservative full-run fallback & digest cache), and `dmnc watch` | No stale result appears current; affected selection matches full-run failures; lint separates proof from heuristic; build profile preflights and compiles cleanly |

---

## 5. Unified Decision DevX `P3` Bounded Pilot (IDEA-027 `P3`, `R16-23`)

| Slice | Scope | Exit gate |
| --- | --- | --- |
| **R16-23** (`P3` Bounded counterfactuals & trace replay) | Bounded counterfactual search (`DmnCounterfactualSearcher`, `dmnc counterfactual`, `dmn/counterfactual` — minimal field changes respecting `immutableFields` and budget, honest `COUNTERFACTUAL_FOUND` / `NOT_FOUND_WITHIN_BUDGET` / `ALREADY_SATISFIED` status) + recorded trace replay stepper (`DmnTraceReplay`, `dmn/traceReplay`, explicitly labeled trace replay rather than live stepping) + VS Code panel controls | Counterfactual search finds minimal runtime-confirmed field changes respecting immutable fields and reports honest status on bounded misses; trace replay steps cleanly through every evaluated decision frame |

---

## 6. Explicitly Deferred Scope (Post-`1.5.2` / Demand-Gated)

- **Deferred until concrete external adopter pull:** KQL (`IDEA-012`), ONNX (`IDEA-018`), SHACL compiler (`IDEA-020`), repository split (`IDEA-017`, deferred by `ADR-0028`), Flow Level 2, and BPMN TCK.
- **Bounded pilots only (require representative domain data & acceptance cases):** Policy Optimizer (`IDEA-002`), Payment Optimization (`IDEA-013`), and Sanctions Triage (`IDEA-019`).
- **Ideation repository cleanup (tracked alongside `1.5.2`):** Mark competing DMNIR (`SPEC-001` / `proto/dmn_ir_v1.proto`) and drifted DSL (`SPEC-002`) specs as historical/superseded pointing to the production authority, reconcile proposal statuses and broken relative links, and separate commercial claims into a Hypothesis Register.
