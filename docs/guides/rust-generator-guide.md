# Standalone Rust Generator (`dmn-generator-rust`) Guide

`dmn-generator-rust` is a standalone, zero-JVM Rust 2024 crate that verifies portable `.dmnir` artifacts, computes canonical-wire SHA-256 digests identical to Java (`dmn-ir-codec`), and generates self-contained, zero-dependency Rust source code (`generated-dmn`) verified at **3,437 / 3,437 (100.00%)** on the pinned official OMG DMN TCK.

---

## 1. User Guide: Installing & Consuming `dmn-generator-rust`

### From a Release Tarball (Outside the Monorepo)

The toolkit packages a self-contained source distribution tarball (`dmn-generator-rust-<version>.tar.gz` + `.sha256`):

```bash
# Build and verify the standalone distribution tarball from this repository
python tools/package_rust_generator.py --verify --offline

# Extract and build in any clean external directory
tar -xzf dmn-generator-rust-1.3.0.tar.gz
cd dmn-generator-rust-1.3.0
cargo build --release --locked
```

### CLI Usage

```bash
# 1. Compute canonical-wire SHA-256 digest (bit-for-bit identical to Java DmnIrCanonicalizer)
./target/release/dmn-generator-rust --sha256 payment-quality-check.dmnir
# Output: sha256:54b24134c80f2477da5d7db5965b81aab034a1fd186937862db5c7eb577e2095

# 2. Generate a standalone zero-dependency Rust crate from a verified .dmnir artifact
./target/release/dmn-generator-rust payment-quality-check.dmnir ./generated-dmn
```

### Calling the Generated Rust Crate

The generated crate (`generated-dmn`) has **zero external Cargo dependencies** and exposes `evaluate(&BTreeMap<Key<'_>, Value>) -> Result<BTreeMap<Key<'static>, Value>, &'static str>`:

```rust
use generated_dmn::{evaluate, Value};
use std::collections::BTreeMap;

const NS: &str = "urn:finmsg:examples:payment-quality";

fn main() {
    let mut payment = BTreeMap::new();
    payment.insert("Reference".to_string(), Value::Text("PAY-2026-0001".into()));
    payment.insert("Currency".to_string(), Value::Text("EUR".into()));
    payment.insert("Amount".to_string(), Value::Number { coefficient: "2500".into(), scale: 0 });
    payment.insert("DebtorIban".to_string(), Value::Text("DE89370400440532013000".into()));

    let mut inputs = BTreeMap::new();
    inputs.insert((NS, "input_Payment"), Value::Record(payment));

    let outputs = evaluate(&inputs).expect("evaluation succeeds");
    println!("QualityScore: {:?}", outputs.get(&(NS, "decision_QualityScore")));
    println!("ReleaseDecision: {:?}", outputs.get(&(NS, "decision_ReleaseDecision")));
}
```

### Zero-Allocation High-Performance API (`pub mod typed`)

Alongside the generic `evaluate(&BTreeMap)` and `evaluate_into(&[Value], &mut [Value])` APIs, `dmn-generator-rust` emits a zero-allocation, statically typed **`pub mod typed`** module containing `Copy` structs (`Inputs`, `Outputs`, nested `Rec0..RecN`), binary `Dec { m: i128, s: i32 }` registers (exact IEEE-754 `DECIMAL128` with zero ASCII parsing/formatting), and demand-driven per-decision evaluators (`evaluate_<decision>(&Inputs)`):

```rust
use generated_dmn::typed;

let inputs = typed::Inputs {
    speed: Some(typed::Dec::new(115, 0)),
    speed_limit: Some(typed::Dec::new(80, 0)),
};
let out = typed::evaluate(&inputs);                         // full model (0 heap allocations)
let pts = typed::evaluate_violation_points(&inputs);        // demand-driven single decision
typed::evaluate_batch(&input_slice, &mut output_slice);     // zero-bounds-check batch slice
```

**Verified Throughput (`cargo run --release --offline`, 1,000-case exact parity of `pub mod typed` vs. dynamic `evaluate(&map)`, which is verified at `3,437 / 3,437` official OMG DMN TCK PASS; `µs` figures are amortized per-evaluation loop/batch cost, not individual request p99 latency):**

| Tier | 1T Single (`pub mod typed`) | 1T Batch (`evaluate_batch`) | vs. Forked JMH Java (`JAVA-OPT-02`) | 4–8 Threads (4 Physical Cores) |
| --- | ---: | ---: | ---: | ---: |
| **Small (`Traffic Violation`)** | **61.66M ops/s** (`0.016 µs`) | **68.99M ops/s** (`0.014 µs`) | **5.04×** | **139.25M ops/s** |
| **Medium (`abigone`, 21 dec)** | **144.86M ops/s** (`0.007 µs`) | **263.22M ops/s** (`0.004 µs`*) | **76.60×** | **295.09M ops/s** |
| **Big (`OMG Ch. 11`, full / routing)** | **1.21M / 1.24M ops/s** (`0.825 / 0.808 µs`) | **1,384,766 ops/s** (`0.722 µs`) | **6.61×** | **2.49M / 2.56M+ ops/s** |

*\*Measured with `RUSTFLAGS="-C target-cpu=native"` (AVX2/BMI2).*

See the full [Performance & Cross-Provider Benchmarks Guide](performance-and-benchmarks.md) for the complete 8-engine comparison.

### Zero-Copy Apache Arrow C Data Interface FFI (`pub mod arrow_ffi`)

Generated crates also expose **`pub mod arrow_ffi`** implementing the official Apache Arrow C Data Interface (`ArrowSchema`, `ArrowArray`, `evaluate_struct`, `evaluate_struct_c`) with **zero external crates**. Callers from **PyArrow, Polars, DuckDB, Spark, or Java Panama FFM** can pass Arrow `Struct` batches (including nested `Struct`s, `Decimal128`, `Int64`, `Int32`, `Boolean`, `Utf8`, `LargeUtf8`) directly into Rust without serialization:

- **Small (`Traffic Violation`, 10k Arrow batch, `10,000/10,000` parity):** **31,066,369 rows/s** (`0.032 µs/row`)
- **Big (`OMG Ch. 11`, 10k Arrow batch, 4 nested `Struct`s, 11 output columns, `10,000/10,000` parity):** **756,788 rows/s** (`1.321 µs/row`)

### WebAssembly Target (`--target wasm` / `wasm32-unknown-unknown`)

Pass `--target wasm` to emit a standalone `cdylib` crate targeting `wasm32-unknown-unknown` (browser, Node.js, Cloudflare Workers, Wasmtime, or any WASI/Wasm host) with **zero external crates** (`wasm-bindgen` / `serde` not required):

```bash
# 1. Generate a standalone WebAssembly crate + ES module host wrapper
dmn-generator-rust --input model.dmnir --out ./out-wasm --crate-name my_dmn_wasm --target wasm

# 2. Build the size-optimized release .wasm binary (opt-level="z", lto="thin", strip=true)
cd ./out-wasm
rustup target add wasm32-unknown-unknown
cargo build --release --target wasm32-unknown-unknown
```

The generated crate exports a minimal linear-memory C ABI (`pub mod wasm_abi`):

- `dmn_alloc(len: usize) -> *mut u8` and `dmn_dealloc(ptr: *mut u8, len: usize)`
- `dmn_eval_json(in_ptr: *const u8, in_len: usize, out_len_ptr: *mut usize) -> *mut u8` — parses a UTF-8 JSON object into DMN `Value`s (preserving exact decimal scale), evaluates the model, and returns a UTF-8 JSON result object.

Alongside `Cargo.toml` and `src/lib.rs`, `--target wasm` writes **`dmn_wasm_host.mjs`**, a zero-dependency ES module wrapper usable directly in Node.js or browsers:

```js
import fs from "node:fs";
import { loadDmnWasm } from "./dmn_wasm_host.mjs";

const engine = await loadDmnWasm(
  fs.readFileSync("./target/wasm32-unknown-unknown/release/my_dmn_wasm.wasm")
);
const result = engine.evaluate({ "Full Name": "John Doe" });
```

**Verified (`tests/wasm_abi.rs`):** Compiling `0001-input-data-string.dmnir` with `--target wasm` produces a **`61,738`-byte** (~60.3 KB) standalone `.wasm` binary verified end-to-end inside Node.js `WebAssembly.instantiate` (`{"Greeting Message":"Hello John Doe"}`).

See the dedicated [WebAssembly Usage Guide](webassembly-guide.md) for full browser, Node.js, Cloudflare Workers, Wasmtime/polyglot ABI, and troubleshooting instructions.

---

## 2. DMNIR `v1.0` & Retained `1.2.0` `v0` Compatibility

Per [ADR-0027](../architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md):

- **Accepted schemas:** `v1.0` (`semantics_version = "finmsg-dmnir/1"`, `required_capabilities = ["dmnir.v1"]`) and retained `1.2.0` `v0` (`0.0`–`0.11`) artifacts.
- **Fail-closed verification:** Oversized payloads, excessive nesting depth, unknown required capabilities, or unsupported major versions fail deterministically before any code generation occurs.
- **Canonical wire digest:** `wire::canonicalize_wire` orders Protobuf fields in strict ascending tag order (matching `protobuf-java` and ADR-0027 §4.2), ensuring bit-for-bit identical canonical bytes and SHA-256 digests between Java and Rust across all golden vectors (`GV-01`..`GV-06` and retained `1.2.0` `v0` fixtures).

---

## 3. Developer Guide: Crate Architecture & Testing

### Source Modules (`dmn-generator-rust/src/`)

| File | Responsibility |
| --- | --- |
| `wire.rs` | Bounded Protobuf wire decoding and ascending-tag `canonicalize_wire` |
| `canonical.rs` | Canonicalization and pure-Rust SHA-256 digest computation (zero external crypto crates) |
| `model.rs` | Verified DMNIR AST, `v1.0` + legacy `v0` capability/version enforcement |
| `bounds.rs`, `types.rs`, `tables.rs`, `bkms.rs`, `closures.rs`, `constraints.rs` | Semantic graph verification and Rust code emission |
| `decimal.rs`, `date.rs`, `power.rs`, `generated_*.rs.txt` | Exact decimal/temporal/FEEL runtime embedded into generated crates |
| `wasm.rs` | Zero-dependency `wasm32-unknown-unknown` `cdylib` ABI (`pub mod wasm_abi`) and `dmn_wasm_host.mjs` wrapper |

### Running Tests and End-to-End Parity Verification

```bash
# Unit tests + cross-language golden-vector SHA-256 parity tests
cd dmn-generator-rust
cargo test --locked --offline

# End-to-end Java ↔ Rust adoption example parity
python tools/verify_adoption_example.py --offline

# Standalone tarball packaging & clean external-directory verification
python tools/package_rust_generator.py --verify --offline
```
