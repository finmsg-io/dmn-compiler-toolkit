# Release 1.5.2 Adoption Acceptance Scenario (`R16-06`)

This directory defines the single canonical adoption acceptance scenario shared by `R16-07` (interpreter tracing & explainability), `R16-08` (bounded policy replay diff), and `R16-10` (CI-tested end-to-end adoption walkthrough).

## Model & Policy Revision

- **Baseline (`v1`):** `payment-release-v1.decision`
- **Candidate (`v2`):** `payment-release-v2.decision`
- **Default packaging target:** Portable `DMNIR v1.0` (`.dmnir`) + Generated Java (`dmn-generator-java`) via `dmnc compile`
- **Optional secondary targets:** Standalone Rust / Arrow FFI, WebAssembly (`--target wasm`), Apache Spark SQL, Apache Flink SQL, gRPC

### Policy Changes (`v1` → `v2`)

1. `RiskTier` lowers the `HIGH` amount threshold from `>= 50000` to `>= 40000`.
2. `ReleaseAction` lowers the `MEDIUM` auto-release cap from `< 25000` to `< 20000`.
3. `ReleaseAction` adds an explicit micro-payment fast-track rule (`LOW` and `< 5000 => "AUTO_RELEASE"`, rule index `5`) ahead of the catch-all `LOW` rule (rule index `6`), producing a **trace-only difference** (same output `"AUTO_RELEASE"`, changed `matchedRuleIds`) on small low-risk payments.

## Acceptance Dataset & Expected Results (`dataset.json`)

| Case ID | Key Inputs | `v1` Outputs (`RiskTier`, `ComplianceEligible`, `ReleaseAction`) | `v2` Outputs (`RiskTier`, `ComplianceEligible`, `ReleaseAction`) | Expected Rule-Hit Trace Highlights | Expected Replay Diff Category |
| --- | --- | --- | --- | --- | --- |
| `case-01-standard-small` | `1000 EUR`, `SEPA`, `LOW` | `LOW`, `true`, `AUTO_RELEASE` | `LOW`, `true`, `AUTO_RELEASE` | `ReleaseAction`: v1 `matched=[5]`, `selected=[5]` vs. v2 `matched=[5, 6]`, `selected=[5]` | **Trace difference only** (same output) |
| `case-02-instant-mid` | `22000 EUR`, `INSTANT`, `LOW` | `MEDIUM`, `true`, `AUTO_RELEASE` | `MEDIUM`, `true`, `MANUAL_REVIEW` | `ReleaseAction`: v1 `selected=[3]` vs. v2 `selected=[4]` | **Output change** (`ReleaseAction`) |
| `case-03-borderline-high` | `45000 EUR`, `SEPA`, `LOW` | `LOW`, `true`, `AUTO_RELEASE` | `HIGH`, `true`, `MANUAL_REVIEW` | `RiskTier`: v1 `selected=[3]` vs. v2 `selected=[1]`; `ReleaseAction`: v1 `selected=[5]` vs. v2 `selected=[2]` | **Output change** (`RiskTier`, `ReleaseAction`) |
| `case-04-critical-overlap` | `150000 USD`, `INSTANT`, `HIGH` | `CRITICAL`, `true`, `BLOCK_AND_ESCALATE` | `CRITICAL`, `true`, `BLOCK_AND_ESCALATE` | `RiskTier` (`FIRST`): `matched=[0, 1, 2, 3]`, `selected=[0]` | **Unchanged** (exercises overlapping `FIRST` matching vs. selection) |
| `case-05-sanctioned` | `500 EUR`, `SEPA`, `LOW`, `Sanctioned=true` | `LOW`, `false`, `REJECT` | `LOW`, `false`, `REJECT` | `ReleaseAction`: `selected=[0]` | **Unchanged** |
| `case-06-unsupported-ccy` | `500 JPY`, `SEPA`, `LOW` | `LOW`, `false`, `REJECT` | `LOW`, `false`, `REJECT` | `ComplianceEligible=false` via BKM `IsSupportedCurrency`; `ReleaseAction`: `selected=[0]` | **Unchanged** |

## Scope Boundary

Replay comparison on `dataset.json` proves behavioral equivalence or delta **only for the 6 supplied cases**, never universal policy equivalence across all possible inputs.
