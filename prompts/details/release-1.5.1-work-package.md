# Release 1.5.1 work package — Release Evidence Hardening, Astro Starlight Docs & Playground Polish

Date: 2026-12-13. Status: **active (`feature/prep-v1.5.1`)** — split out from `release-1.6-work-package.md` to ship already-implemented hardening, Astro Starlight documentation migration, and Live WebAssembly Playground improvements ahead of `v1.6.0`.
Baseline: `v1.5.0` (`6332e7de` + CI/release follow-ups `bec6f72a`, `a71d5605`).

---

## Execution progress (`feature/prep-v1.5.1`)

| Slice | Priority | Status | Key verified evidence |
| --- | --- | --- | --- |
| `R151-01` *(ex `R16-01`)* | High | Done | Added explicit Apache Flink SQL TCK gate (`-Ptck-flink -Dtck.requireFull=true`) to `.github/workflows/publish-release.yml` (`verify-release` job) and retained `tck-accounting-optimized-flinksql-hybrid.json` as an Actions artifact |
| `R151-02` *(ex `R16-02`)* | Medium | Done | Expanded `dmn-generator-rust/tests/wasm_abi.rs` across `0001` (strings, nulls, error envelope), `0087` (nested records, booleans, exact `DECIMAL128`, null output), and `0014` (decimals, list of records); fail when `CI=true` and `node` is missing; installed Node.js in `.github/workflows/rust-ci.yml`; documented exact Rust TCK vs. `wasm_abi` parity scope |
| `R151-03` *(ex `R16-03`)* | Medium | Done | Added early `editors/vscode` compile and `.vsix` packaging validation inside `verify-release` (before Maven Central upload) in `.github/workflows/publish-release.yml` and added VS Code TypeScript compile check to `.github/workflows/ci.yml` |
| `R151-04` *(ex `R16-04`)* | Low | Done | Updated `docs/architecture/backend-parity-matrix.md` (added `dmn-generator-flinksql` and exact `wasm_abi` boundary) and `docs/todos/dmn-lsp.md` (reflected all 11 shipped MCP tools, DMN Workbench MCP App, `.dmn` XML support, and `v1.5.0` deliverables) |
| `R151-05` *(ex `R16-05`)* | Medium | Done | Committed `editors/vscode/package-lock.json` so `npm ci` + `npm run compile` passes deterministically in `ci.yml`, and updated `tools/generate_checksums.py` (+ `test_generate_checksums.py`) to include `editors/vscode/*.vsix` in `checksums.sha256` |
| `R151-06` | Medium | Done | Migrated GitHub Pages documentation site to **Astro Starlight** (`docs-site/`, `.github/workflows/deploy-docs.yml`) keeping `docs/` as the single source of truth; upgraded Live WebAssembly Playground with Maximize/Restore full-screen portal, Light/Dark theme sync, `.decision`/`.dmn`/`.dmnir`/`.wasm` artifact viewer & downloads, 3-file **Payment Routing & Fees** ZIP showcase, and content-hash cache busting |
| `R151-07` *(ex `R16-11` Pass 1)* | Medium | In Progress | Refine, refactor, and actualize documentation (`docs/`, `docs-site/`, `README.md`): removed all ideation & Business Model Canvas links, restructured Starlight sidebar & landing cards by persona, removed Proposals & Module TODOs from published site, moved Performance & Benchmarks to Start Here, standardized fenced code blocks with `.decision`/`feel` grammar (zero Expressive Code warnings). Remaining: full noise/chatter cleanup across guides before `v1.5.1` release |

---

## 1. Release `v1.5.0` Assessment Hardening Slices (`R151-01`..`R151-05`)

1. **`R151-01` — Explicit Flink SQL Release TCK Gate (High):**
   - `tck.backend=all` covers interpreter, direct Java, portable Java, and Spark; Apache Flink SQL (`flinksql`) requires explicit selection (`-Ptck-flink -Dtck.backend=flinksql`).
   - Added an explicit Flink SQL TCK verification step inside `verify-release` in `.github/workflows/publish-release.yml` and uploaded `dmn-tck-runner/target/tck-accounting-optimized-flinksql-hybrid.json` so every release tag proves its `3,437 / 3,437` native Flink SQL result on the exact tagged commit.
2. **`R151-02` — Expanded WebAssembly ABI Conformance Evidence & Non-Optional Node Execution (Medium):**
   - Expanded `dmn-generator-rust/tests/wasm_abi.rs` beyond the single string fixture to verify exact decimals (including negative/high-scale values), ISO dates/temporals, `null`, lists, nested records, and error envelopes through both `wasm_abi::eval_json_str` and real `wasm32-unknown-unknown` Node.js `WebAssembly.instantiate` execution.
   - Made missing `node` fail the test when `CI=true` (instead of silently skipping), and ran Node `.wasm` ABI verification in `.github/workflows/rust-ci.yml`.
   - Explicitly distinguished Rust `evaluate(&BTreeMap)` TCK conformance (`3,437 / 3,437`) from `wasm_abi` JSON C-ABI & Playwright browser E2E coverage in `docs/guides/webassembly-guide.md` and `docs/architecture/backend-parity-matrix.md`.
3. **`R151-03` — Early Editor Compilation & VSIX Packaging Validation (Medium):**
   - Validated `editors/vscode` TypeScript compilation in `.github/workflows/ci.yml`.
   - Ran `scripts/install-vscode-plugin.sh --skip-maven-build --skip-install` inside `verify-release` in `.github/workflows/publish-release.yml` (before `publish-release` / Maven Central deploy) so any editor packaging failure aborts the release before immutable Maven publication.
4. **`R151-04` — Documentation & Parity Matrix Consistency (Low):**
   - Added `dmn-generator-flinksql` and the updated `wasm_abi` boundary to `docs/architecture/backend-parity-matrix.md`.
   - Updated `docs/todos/dmn-lsp.md` to reflect all 11 shipped MCP tools, the DMN Workbench MCP App (`ui://dmn/workbench.html`), `.dmn` XML DRG/scenario synthesis, and completed `v1.5.0` items.
5. **`R151-05` — Deterministic Editor Lockfile & Release Checksums (Medium):**
   - Committed `editors/vscode/package-lock.json` for deterministic `npm ci` in CI and included `editors/vscode/*.vsix` in `checksums.sha256`.

---

## 2. Astro Starlight Documentation Site, Playground & Cleanup (`R151-06`..`R151-07`)

6. **`R151-06` — Astro Starlight Migration & Live WebAssembly Playground Polish:**
   - Replaced the published MkDocs site with **Astro Starlight** (`docs-site/`) syncing deterministically from `docs/`, with Mermaid v11 rendering and Pagefind search.
   - Upgraded the Live WebAssembly Playground with full-screen Maximize/Restore, Light/Dark theme support, authoritative `.dmn`/`.decision`/`.dmnir`/`.wasm` artifact viewing & downloads, a 3-file **Payment Routing & Fees** multi-file ZIP showcase, and content-hash cache busting.
7. **`R151-07` — Refine, Refactor & Actualize Documentation (Pass 1 for `v1.5.1`):**
   - **Content refinement & noise removal:** Refactor `docs/`, `docs-site/`, `README.md`, and guides to be concise yet clear and understandable; cut outdated noise, redundant chatter, and stale MkDocs/old-version references.
   - **Link hygiene:** Remove all links to ideation and the Business Model Canvas.
   - **Persona-driven structure:** Organize Starlight navigation and landing cards around concrete adopter personas, remove internal Proposals & Module TODOs from the published site, and place Performance & Benchmarks under Start Here.
   - **Consistent code blocks:** Enforce explicit language tags across all maintained docs and syntax-highlight `.decision` / `feel` via `editors/vscode/syntaxes/decision.tmLanguage.json` with zero Expressive Code warnings.
   - **Editorial tone:** Humble and grounded, emphasizing verified engineering assets without hype.
   - **Verification:** Both `python tools/verify_documentation.py` and `npm --prefix docs-site run build` must pass cleanly.
