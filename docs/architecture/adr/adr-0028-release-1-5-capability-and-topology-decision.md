# ADR-0028 — Release 1.5.0 Capability Selection and Repository Topology Decision Gate (`R14-07`)

| Field | Value |
| --- | --- |
| Status | Accepted |
| Decision | ADR-0028 |
| Date | 2026-12-06 |
| Approval | Approved by user on 2026-12-06 |
| Work Package | `R14-07` (`prompts/details/release-1.4-work-package.md`) |
| Delivery target | 1.5.0 |

## Context

Releases `1.2.0` through `1.4.0` established a complete, independently benchmarked DMN compiler platform:

- **100.00% OMG DMN TCK compliance (`3,437 / 3,437`)** across all 7 execution backends (`optimized-interpreter`, `optimized-generated-java`, `optimized-generated-portable-java`, `dmnir -> rust`, `optimized-generated-sparksql-hybrid` with 0 fallback, `optimized-generated-grpc`, and `optimized-generated-typed-grpc`) plus `10,311 / 10,311` DMNIR → DMN `1.3`/`1.5`/`1.6` XML round-trip executions.
- **Stable portable `DMNIR v1.0`** ([ADR-0027](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)) with bit-for-bit Java ↔ Rust canonical-wire SHA-256 parity.
- **Verified performance leadership (`R14-01`..`R14-02b`):**
  - Standalone zero-JVM Rust (`dmn-generator-rust`, `RUST-OPT-01/02/03`) achieves `69M ops/s` Small, `263M ops/s` Medium batch, `1.38M ops/s` (`722 ns`) OMG Ch. 11 Big, and zero-copy **Apache Arrow C Data Interface FFI**.
  - Direct generated Java (`dmn-generator-java`, `JAVA-OPT-01/02`) achieves `13.7M ops/s` Small, `3.44M ops/s` Medium, and `209k ops/s` Big, verified under the 100k unique worst-case payload anti-bias stress test.
  - Pure-CTE Spark SQL 4.2.0 achieves `1.01M rows/s` batch throughput plus exact-parity Structured Streaming.
- **Adoption & operational maturity (`R14-03`..`R14-06`):** Self-contained VS Code extension (`dmn-lsp` Phase 2 with hover, cross-file go-to-definition, read-only DRG preview, and compile/export commands), GraalVM Native Image `dmn-runtime` AOT metadata + 3-OS `dmnc` CLI workflow, `FEEL-FUZZ-CI`, 16-thread multi-backend concurrency verification, and calibrated JaCoCo coverage floors.

Per `R14-07` and a full audit of `dmn-compiler-toolkit-ideation` (`IDEA-001`–`IDEA-021`), this ADR issues explicit go/no-go decisions for Release `1.5.0` scope and repository topology.

---

## Decision

### Tier 1 — Committed `1.5.0` Core Deliverables

1. **`IDEA-014` (Phase 1) — Bounded Sandboxed MCP Server + Composable Pattern Catalog Seed (`GO`):**
   - Deliver a thin, workspace-sandboxed Model Context Protocol (MCP) server wrapping the authoritative `dmn-compiler` / `DmnLspWorkspace` capabilities (`check`, `format`, `test`, `compile`, `export`, read-only `drgGraph`, and `IDEA-005` witness synthesis), paired with an initial composable pattern catalog seed (dual `.decision` + `DMNIR v1.0` distribution).
   - *Guardrails:* Strict workspace root sandboxing, explicit per-request cancellation/timeouts, zero shell-out execution, and read-only default tools (file writes strictly opt-in).
2. **`IDEA-010` — WebAssembly (`wasm32` / WASI) via `dmn-generator-rust` (`GO`):**
   - Target `wasm32-unknown-unknown` and `wasm32-wasip2` directly from the existing `3,437 / 3,437` TCK-verified zero-dependency Rust backend rather than authoring a brand-new Go or C++ generator from scratch.
   - Unlocks browser previews, edge/proxy execution (Envoy/Cloudflare Workers), and polyglot host embedding (Python, Node.js, Go, .NET) at minimal maintenance cost.
3. **`IDEA-005` (MVP) — Decision Scenario Synthesizer: Rule-Reachability & Witness Generator (`GO`):**
   - Derive minimal valid concrete input witnesses for decision-table rules and boundary conditions from the compiled IR, emit runnable `.decision` `test "..."` blocks, and expose witness synthesis both via CLI and as an MCP tool for closed-loop agentic authoring.

### Tier 2 — Optional `1.5.0` Scoped Addition (Pick 1 if Capacity Permits)

4. **`IDEA-011` (MVP) — Apache Flink SQL pure-CTE emitter** (bounded + append-only streaming message enrichment reusing `dmn-generator-sparksql`'s pure-CTE patterns), **OR**
5. **`IDEA-021` (Phase 2) — `dmn-grpc-native` lightweight GraalVM Native Image sidecar** (contingent on `native-cli.yml` validating `dmnc` across CI runners).

### Tier 3 — Deferred to `1.6.0+` & Topology Decision

- **Deferred (`1.6.0+`):** `IDEA-012` (Azure KQL), Go/C++ generators (`IDEA-010`), `IDEA-018` (DMN 1.6 `kind="ONNX"` — Arrow C Data Interface FFI already bridges Python/Polars/DuckDB/PyTorch ML pipelines), `IDEA-002` / `IDEA-013` (OR-Tools policy/routing optimization), `IDEA-019` (Payment Sanctions Triage), `IDEA-020` (SHACL-to-DMN compiler), `IDEA-008` Level 2 (Stateless Decision Flow), and `IDEA-021` Phase 4 (C-ABI `libdmnruntime.so`).
- **Repository Topology (`IDEA-017`) — `NO-GO` (Keep Single Monorepo through `1.5.0`):**
  - Do **not** split `dmn-compiler-toolkit` into separate Community and Enterprise repositories for `1.5.0`. Atomic cross-module changes across `dmn-ir-protobuf`, `dmn-ir-codec`, `dmn-compiler`, `dmn-generator-java`, `dmn-generator-rust`, `dmn-lsp`, and the unified 3,437-case 7-backend TCK regression ratchet remain higher leverage until independent `DMNIR v1.0` external consumption or distinct commercial release cadences create measurable coordination friction.

---

## Summary Matrix

| Candidate | Decision for `1.5.0` | Evidence / Rationale |
| --- | --- | --- |
| `IDEA-014` (Phase 1) Bounded MCP Server + Pattern Catalog Seed | **GO (Tier 1 Core)** | Ranked #1 in `IDEA-014`; reuses existing `dmn-compiler` / `dmn-lsp` JSON APIs |
| `IDEA-010` WebAssembly (`wasm32`/WASI) via `dmn-generator-rust` | **GO (Tier 1 Core)** | Reuses `3,437/3,437` TCK zero-dep Rust backend; unlocks browser, edge, and polyglot hosts |
| `IDEA-005` (MVP) Decision Scenario Synthesizer | **GO (Tier 1 Core)** | Auto-generates concrete rule witnesses & runnable `.decision` `test` blocks; amplifies MCP |
| `IDEA-011` (MVP) Flink SQL **OR** `IDEA-021` (Ph. 2) `dmn-grpc-native` | **Optional (Tier 2 — Pick 1)** | Scoped addition if capacity permits after Tier 1 core gates |
| `IDEA-012`, `IDEA-018`, `IDEA-002`/`013`, `IDEA-019`, `IDEA-020`, `IDEA-008` L2 | **DEFER (`1.6.0+`)** | Wait for concrete customer pull; Arrow FFI + Wasm cover immediate interop needs |
| `IDEA-017` Community / Enterprise Repo Split | **NO-GO (Keep Monorepo)** | Single TCK ratchet and atomic DMNIR/backend evolution remain higher leverage |

## Consequences

- **Positive:** `1.5.0` concentrates engineering effort on three synergistic, high-leverage multipliers (MCP + Pattern Catalog, Wasm via Rust, and Scenario Witness Synthesis) built directly on frozen `DMNIR v1.0` and `1.4.0` foundations without fragmenting CI or duplicating TCK infrastructure.
- **Negative / Trade-offs:** Native Go/C++/KQL emitters, OR-Tools optimization, and in-process ONNX JNI remain deferred until `1.6.0+`.
- **Reversibility:** All deferred tracks remain cleanly decoupled behind frozen `DMNIR v1.0` ([ADR-0027](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)) and can be promoted in any future release without breaking the compiler core.

## References

- [ADR-0010 — Multi-backend architecture](adr-0010-multi-backend-architecture.md)
- [ADR-0026 — Structured portable DMNIR](adr-0026-structured-portable-dmnir.md)
- [ADR-0027 — DMNIR `v1` compatibility and canonical-wire digest](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)
- [Performance & Benchmarks Guide](../../guides/performance-and-benchmarks.md)
- [GraalVM Native Image & `dmnc` CLI Guide](../../guides/graalvm-native-guide.md)
