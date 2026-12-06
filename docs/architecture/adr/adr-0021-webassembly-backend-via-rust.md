# ADR-0021 — WebAssembly Backend (`wasm32-unknown-unknown`) via `dmn-generator-rust`

| Field | Value |
| --- | --- |
| Status | Accepted |
| Decision | ADR-0021 |
| Date | 2026-12-06 |
| Modules | `dmn-generator-rust` (`--target wasm`, `src/wasm.rs`, `tests/wasm_abi.rs`) |

## Context

Browser previews, edge workers (Cloudflare Workers, Envoy/proxy filters), and polyglot hosts (Node.js, Python, Go, .NET) need a portable, sandboxed DMN execution artifact with zero JVM dependency and exact IEEE-754 `DECIMAL128` FEEL semantics.

## Decision

1. **Reuse `dmn-generator-rust` rather than building a separate Wasm compiler:** Add `--target wasm` directly to `dmn-generator-rust`, compiling portable `DMNIR v1.0` artifacts into a standalone `cdylib` Rust crate targeting `wasm32-unknown-unknown`.
2. **Zero external Cargo crates:** Generated WebAssembly crates keep `[dependencies]` completely empty — no `wasm-bindgen`, `serde`, or `js-sys`. Size-optimized release settings (`opt-level = "z"`, `lto = "thin"`, `panic = "abort"`, `strip = true`) are emitted directly into `Cargo.toml`.
3. **Minimal linear-memory C ABI (`pub mod wasm_abi`) + ESM host wrapper:** Export only `memory`, `dmn_alloc`, `dmn_dealloc`, and `dmn_eval_json` backed by a built-in zero-dependency JSON parser/serializer that preserves exact decimal scale and returns structured `{"error":"..."}` envelopes instead of trapping. Emit a zero-dependency ES module wrapper (`dmn_wasm_host.mjs`) alongside the crate for Node.js, browsers, and V8 isolates.

## Alternatives Considered

- **Direct Wasm bytecode emitter in Java:** High maintenance cost; would duplicate the entire exact `DECIMAL128` and temporal FEEL runtime already verified at `3,437 / 3,437` TCK cases in `dmn-generator-rust`.
- **`wasm-bindgen` + `serde_json` dependency:** Ties generated modules to JavaScript glue toolchains, adds transitive Cargo supply-chain dependencies, and breaks zero-dependency offline compilation.
- **TeaVM / CheerpJ JVM-to-Wasm:** Heavy runtime footprint and weak exact-decimal control compared to a `~60 KB` standalone Rust `.wasm` binary.

## Consequences

- **Positive:** Inherits the exact decimal/temporal Rust runtime with zero supply-chain bloat; produces `~60 KB` (`61,738`-byte measured) standalone `.wasm` binaries verified end-to-end in Node.js `WebAssembly.instantiate` (`tests/wasm_abi.rs`).
- **Negative / Trade-offs:** Building `.wasm` binaries requires the Rust toolchain with `rustup target add wasm32-unknown-unknown`; JSON ABI marshaling adds overhead compared to native `pub mod typed` or `pub mod arrow_ffi` in-process Rust calls.

## References

- [ADR-0027 — DMNIR `v1` compatibility and canonical-wire digest](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)
- [ADR-0028 — Release `1.5.0` capability selection](adr-0028-release-1-5-capability-and-topology-decision.md)
- [WebAssembly Usage Guide](../../guides/webassembly-guide.md)
- [Standalone Rust Generator Guide](../../guides/rust-generator-guide.md)
