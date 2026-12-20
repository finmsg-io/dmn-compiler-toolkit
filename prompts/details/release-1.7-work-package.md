# Release 1.7.0 Work Package — Microsoft KQL, Spark/Flink SQL Tuning, OR-Tools Verifier, DevX & Starlight Polish

Date: 2026-12-20. Status: **active (`feature/prep-v1.7.0`)** — follows published `v1.6.0` (`main` `1ceb7dff`).

## Execution Progress (`feature/prep-v1.7.0`)

| Slice | Track | Priority | Status | Scope & Verified Evidence |
| --- | --- | --- | --- | --- |
| `KQL-01` | 1. Microsoft KQL | High | Done | Authored [ADR-0029](../../docs/architecture/adr/adr-0029-microsoft-kql-backend.md) pinning `dmn-generator-kql` module boundary (zero Azure SDK compile deps), exact 128-bit `decimal` / `dynamic` / `datetime` / `timespan` mapping, tabular & `.create-or-alter function` output modes, `DmnTargetPreflight` KQL profile, and Kustainer Docker parity strategy |
| `KQL-02` | 1. Microsoft KQL | High | Done | Implemented `dmn-generator-kql` (`DmnKqlGenerator`, `DmnKqlGeneratorOptions`, `DmnKqlGeneratorResult`, `KqlTypeMapper`, `KqlExpressionEmitter`, `KqlTargetArtifactProvider`), added `DmnTargetArtifactProvider` SPI in `dmn-runtime-ir`, wired `dmnc compile --target kql` (`tabular` & `function` modes), added `kql` profile to `DmnTargetPreflight`, registered 19th reactor module in `docs/modules.md` + JaCoCo floor (`64.81%` measured / `59.0%` floor), `9/9` unit/CLI tests passing |
| `KQL-03` | 1. Microsoft KQL | High | Planned | Add KQL golden/unit tests + live Docker Kustainer (`mcr.microsoft.com/azuredataexplorer/kustainer-linux`) execution & `DmnRuntime` parity tests |
| `KQL-04` | 1. Microsoft KQL | Medium | Planned | Add `examples/kql-sentinel-enrichment/`, `dmn-generator-kql/README.md` with neutral-grey Mermaid diagrams, `docs/guides/kql-developer-guide.md`, and update matrix/manual/Starlight docs |
| `SQL-OPT-01` | 2. Spark & Flink Tuning | High | Planned | Shared CTE Common Subexpression Elimination (CSE) & 64 KB Janino Whole-Stage CodeGen stage splitting for `dmn-generator-sparksql` and `dmn-generator-flinksql` |
| `SQL-OPT-02` | 2. Spark & Flink Tuning | High | Planned | Static bounded `DECIMAL(38,18)` → `DECIMAL(18,s)` / `BIGINT` narrowing and balanced binary range-tree `CASE` lowering (Spark, Flink, and KQL) |
| `SQL-OPT-03` | 2. Spark & Flink Tuning | Medium | Planned | Run 3-tier Spark & Flink SQL benchmarks + `3,439 / 3,439` TCK verification and publish before/after gains in `performance-and-benchmarks.md` |
| `OR-01` | 3. OR-Tools Verifier | High | Planned | Author `ADR-0030` and add optional `dmn-verifier-ortools` (`CP-SAT`, zero impact on `dmn-runtime`) with mathematical completeness, overlap, and dead-rule proofs + counterexample witnesses |
| `OR-02` | 3. OR-Tools Verifier | High | Planned | Add optimal counterfactual solver (`dmnc counterfactual --solver cp-sat`) and 100%-coverage DRG witness synthesis |
| `OR-03` | 3. OR-Tools Verifier | Medium | Planned | Wire VS Code **"Prove Table Health"** CodeLens (`dmn/proveTableHealth` LSP command) with 1-click witness test generation |
| `DEVX-17` | 4. DevX & Scaffolding | Medium | Planned | Add live side-by-side **KQL / Spark SQL / Flink SQL Preview Pane** in VS Code & MCP Workbench + `dmnc init --target kafka\|spark\|flink\|kql\|rust\|wasm` scaffolding |
| `DOC-UX-02` | 5. Astro Starlight Polish | Medium | Planned | Refine, refactor, complete, and beautify Astro Starlight docs (`docs-site/` + `docs/`): crisp scannable prose, polished cards/badges/callouts/tables/neutral-grey Mermaid diagrams, and complete `v1.7.0` coverage |
| `GRAD-01` | 6. Incubating → Established | High | Planned | **WebAssembly (`wasm32`) Graduation:** Run broad/full OMG DMN TCK verification over `wasm_abi` + `dmn_wasm_host.mjs` in Node.js CI, freeze the `wasm_abi` v1 contract, and promote to `Established (1.7.0)` in `docs/capabilities.md` |
| `GRAD-02` | 6. Incubating → Established | High | Planned | **Bounded MCP Server & DMN Workbench Graduation:** Lock all 12 MCP tool JSON schemas & stdio envelopes in a golden contract regression test, add Playwright E2E verification for `ui://dmn/workbench.html`, and promote to `Established (1.7.0)` |
| `GRAD-03` | 6. Incubating → Established | High | Planned | **GraalVM Native Image `dmnc` CLI Graduation:** Expand 3-OS native-vs-JVM parity across all `dmnc` subcommands (`diff`, `synthesize`, `counterfactual`, `export`, `compile`, etc.), complete `META-INF/native-image/` metadata, attach SHA-256-checksummed 3-OS binaries to `publish-release.yml`, and promote to `Established (1.7.0)` |
