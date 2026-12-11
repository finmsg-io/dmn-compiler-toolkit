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

## 2. Additional `1.6.0` Scope (To Be Added)

- *(Placeholder for upcoming `1.6.0` capabilities and work items.)*
