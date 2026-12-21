# WebAssembly Usage Guide (`wasm32-unknown-unknown`)

The **DMN Compiler Toolkit** compiles DMN 1.3 / 1.5 / 1.6 XML and `.decision` DSL models into standalone, **zero-dependency WebAssembly (`.wasm`) modules** via `dmn-generator-rust --target wasm`.

Because `--target wasm` builds directly on the standalone Rust backend (`dmn-generator-rust`, whose underlying dynamic `evaluate(&BTreeMap)` API is verified on `3,439 / 3,439` official OMG DMN TCK cases, while the `wasm_abi` JSON C-ABI layer is verified via dedicated Node.js ABI tests in `tests/wasm_abi.rs` across strings, nulls, decimals, nested records, and lists plus Playwright Chromium E2E tests across Small/Medium/Big benchmark models), the emitted `.wasm` binary requires:

- **Zero JVM** and **zero external Cargo crates** (no `wasm-bindgen`, no `serde`, no `js-sys`)
- **Exact IEEE-754 `DECIMAL128` arithmetic** (34 decimal digits, preserved across the JSON ABI)
- **Universal host compatibility** — runs anywhere standard WebAssembly linear memory is supported: **Node.js**, **modern browsers**, **Cloudflare Workers / edge runtimes**, and **Wasmtime / polyglot hosts** (Python, Go, .NET, Rust)

---

## 1. Prerequisites

1. **Java 25 + Maven 3.9+** (or the standalone `dmnc` / `dmn-compiler-*-cli.jar`) to compile `.decision` or `.dmn` models into portable `.dmnir` (`DMNIR v1.0`).
2. **Rust toolchain (`rustup` + `cargo`)** with the `wasm32-unknown-unknown` target installed:

```bash
rustup target add wasm32-unknown-unknown
```

3. **Node.js 18+** (optional, for running the generated ES module wrapper `dmn_wasm_host.mjs` or the built-in `wasm_abi` parity test).

---

## 2. End-to-End Quickstart

### Step 1: Compile a DMN or `.decision` Model to `.dmnir`

```bash
# Using the runnable CLI JAR (or native dmnc binary)
java -jar dmn-compiler/target/dmn-compiler-1.7.0-cli.jar compile \
  examples/pattern-catalog/tiered-fee-schedule.decision \
  --out build/tiered-fee-schedule.dmnir
```

### Step 2: Generate the Standalone WebAssembly Crate (`--target wasm`)

```bash
cd dmn-generator-rust
cargo run --release --offline -- \
  --input ../build/tiered-fee-schedule.dmnir \
  --out ../build/wasm-crate \
  --crate-name tiered_fee_wasm \
  --target wasm
```

This generates five files under `build/wasm-crate/`:

| File | Purpose |
| --- | --- |
| `Cargo.toml` | Zero-dependency `cdylib` crate configured with `opt-level = "z"`, `lto = "thin"`, `panic = "abort"`, and `strip = true` |
| `lib.rs` | Generated DMN model + exact FEEL runtime + `pub mod wasm_abi` C-ABI exports (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`, `dmn_schema_json`) |
| `dmn_wasm_host.mjs` | Zero-dependency ES module host wrapper (`loadDmnWasm`) with `schema()` and `evaluate()` for Node.js, browsers, and edge runtimes |
| `dmn_schema.json` | Static JSON schema of the root model, its inputs (including nested records/lists), and its decisions |
| `index.html` | Self-contained zero-dependency browser UI that auto-generates an input form from `dmn_schema_json()` and supports drag-and-drop `.wasm` loading |

### Step 3: Build the Release `.wasm` Binary

```bash
cd ../build/wasm-crate
cargo build --release --target wasm32-unknown-unknown
```

The compiled module is written to:

```text
target/wasm32-unknown-unknown/release/tiered_fee_wasm.wasm
```

**Measured Binary Size (`tests/wasm_abi.rs`):** Compiling `0001-input-data-string.dmnir` with `--target wasm` produces a **`61,738`-byte (~60.3 KB)** standalone `.wasm` binary with zero post-processing. Optional `wasm-opt -Oz` (from Binaryen) can reduce size further if desired.

---

## 3. Host Integration Examples

### 3.1 Node.js (ESM with `dmn_wasm_host.mjs`)

```js
import fs from "node:fs";
import { loadDmnWasm } from "./dmn_wasm_host.mjs";

const wasmBytes = fs.readFileSync(
  "./target/wasm32-unknown-unknown/release/tiered_fee_wasm.wasm"
);
const engine = await loadDmnWasm(wasmBytes);

const result = engine.evaluate({
  Amount: 25000,
  Currency: "EUR",
});
console.log(result);
```

`loadDmnWasm(bytesOrModule)` accepts an `ArrayBuffer`, `Uint8Array`, `Buffer`, or pre-compiled `WebAssembly.Module`, and returns `{ instance, schema(), evaluate(inputObj) }`.

### 3.2 Browser (ES Module + `fetch` or Live Playground)

Try the pre-compiled **Small**, **Medium**, and **Big** benchmark `.wasm` models directly in your browser on the [Live WebAssembly Playground](../playground.md), or serve `index.html`, `dmn_wasm_host.mjs`, and `generated_dmn.wasm` as static assets (no bundler required):

```html
<script type="module">
  import { loadDmnWasm } from "./dmn_wasm_host.mjs";

  const response = await fetch("./generated_dmn.wasm");
  const wasmBytes = await response.arrayBuffer();
  const engine = await loadDmnWasm(wasmBytes);

  console.log("DMN schema:", engine.schema());
  const output = engine.evaluate({ "Full Name": "John Doe" });
  console.log("DMN output:", output);
</script>
```

### 3.3 Cloudflare Workers / Edge Runtimes

Because `dmn_wasm_host.mjs` uses only standard `WebAssembly.instantiate`, `TextEncoder`, and `TextDecoder`, it runs cleanly in V8 isolates:

```js
import wasmModule from "./tiered_fee_wasm.wasm";
import { loadDmnWasm } from "./dmn_wasm_host.mjs";

let cachedEngine;

export default {
  async fetch(request) {
    cachedEngine ??= await loadDmnWasm(wasmModule);
    const input = await request.json();
    const output = cachedEngine.evaluate(input);
    return Response.json(output);
  },
};
```

### 3.4 Frozen `wasm_abi` v1 Linear-Memory Contract (Polyglot Hosts: Wasmtime, Go, Python, .NET)

The `wasm_abi` v1 C-ABI contract is **frozen as of `v1.7.0`** (breaking changes require incrementing `dmn_abi_version()` to `2`). Any WebAssembly runtime can call the exported C-ABI functions directly without JavaScript:

| Export | Signature | Contract |
| --- | --- | --- |
| `memory` | Linear memory | Shared UTF-8 byte buffer between host and guest |
| `dmn_abi_version` | `() -> u32` | Returns `1` for the frozen `wasm_abi` v1 contract |
| `dmn_alloc` | `(len: usize) -> *mut u8` | Allocates `len` bytes in guest linear memory |
| `dmn_dealloc` | `(ptr: *mut u8, len: usize)` | Frees a buffer previously allocated by `dmn_alloc` or returned by `dmn_eval_json` / `dmn_schema_json` |
| `dmn_schema_json` | `() -> u64` | Returns packed `(out_ptr << 32) \| out_len` pointing to a newly allocated UTF-8 JSON schema (`model`, `inputs`, `decisions`) |
| `dmn_eval_json` | `(in_ptr: *const u8, in_len: usize) -> u64` | Reads UTF-8 JSON object from `[in_ptr..in_ptr+in_len]` and returns packed `(out_ptr << 32) \| out_len` pointing to `{"ok":true,"outputs":{...}}` or `{"ok":false,"error":"..."}` |

**Call lifecycle for polyglot hosts:**
1. Encode the input JSON object as UTF-8 (`inBytes`).
2. Allocate `inPtr = dmn_alloc(inBytes.length)`.
3. Copy `inBytes` into `memory` at `inPtr`.
4. Call `packed = dmn_eval_json(inPtr, inBytes.length)` and free `dmn_dealloc(inPtr, inBytes.length)`.
5. Unpack `outPtr = packed >> 32` and `outLen = packed & 0xffffffff`.
6. Decode `memory[outPtr .. outPtr + outLen]` as UTF-8 JSON (`{"ok":true,"outputs":{...}}`).
7. Free the output buffer: `dmn_dealloc(outPtr, outLen)`.

---

## 4. Exact-Decimal JSON ABI Contract

`pub mod wasm_abi` includes a built-in zero-dependency JSON parser and serializer designed for DMN semantics:

- **Numbers:** Parsed directly into exact `Value::Number` decimal coefficients (preserving scale, e.g., `12.50` or `0.00375`) without passing through IEEE-754 `f64` rounding inside Rust. In JavaScript hosts, pass high-precision financial decimals as numbers when within 53-bit precision or inspect serialized JSON strings directly when exact trailing scale matters.
- **Strings, Booleans, `null`:** Mapped directly to `Value::Text`, `Value::Bool`, and `Value::Null`.
- **Lists & Nested Contexts:** JSON arrays map to `Value::List` and JSON objects map to `Value::Context` (`BTreeMap<String, Value>`).
- **Temporal values:** Serialized as canonical ISO-8601 strings (`YYYY-MM-DD`, `HH:MM:SS`, timestamps, durations).
- **Error envelope:** If the input JSON is malformed or evaluation encounters a runtime error, `dmn_eval_json` returns a JSON object `{"error":"<message>"}` instead of trapping the Wasm instance.

---

## 5. Verification & Troubleshooting

### Run the Built-In WebAssembly Parity Test

```bash
cd dmn-generator-rust
cargo test --locked --offline --test wasm_abi -- --nocapture
```

This test generates a `--target wasm` crate from `0001-input-data-string.dmnir`, builds the real `wasm32-unknown-unknown` release `.wasm` binary, prints its byte size (`61,738 bytes`), and executes it in Node.js `WebAssembly.instantiate`.

### Common Issues

| Symptom | Cause | Fix |
| --- | --- | --- |
| `can't find crate for 'core'` when running `cargo build --target wasm32-unknown-unknown` | The `wasm32-unknown-unknown` Rust target is not installed | Run `rustup target add wasm32-unknown-unknown` |
| `dmn_eval_json` returns `{"error":"..."}` | Input JSON is not a JSON object or failed DMN type/constraint checks | Ensure top-level payload is a JSON object `{...}` with keys matching the DMN input names |
| Memory grows across repeated calls in a custom host | Host forgot to call `dmn_dealloc` on `outPtr`, `inPtr`, or `outLenPtr` | Always free all three buffers in a `try { ... } finally { ... }` block (see `dmn_wasm_host.mjs`) |

---

## Related Guides

- [Standalone Rust Generator Guide](rust-generator-guide.md) — native `pub mod typed` and zero-copy Apache Arrow FFI
- [Portable DMNIR (`v1.0`) Guide](../dmnir.md) — canonical `.dmnir` binary format and SHA-256 digests
- [Authoring DSL (`.decision`) Guide](../dsl.md) — authoring, testing, and compiling `.decision` models
