# WebAssembly in the Browser — Step-by-Step Tutorial

This tutorial walks you end-to-end from a DMN model (`.decision` or `.dmn`) to a standalone, zero-dependency `.wasm` binary running locally in your browser with exact IEEE-754 `DECIMAL128` arithmetic.

> Want to try it immediately without building anything first? Open the [Live WebAssembly Playground](../playground.md) in your browser.

---

## Prerequisites

- **Java 25+** and `dmn-compiler-*-cli.jar` (built via `mvn -pl dmn-compiler -am package -DskipTests`)
- **Rust toolchain** with the WebAssembly target installed:

  ```bash
  rustup target add wasm32-unknown-unknown
  ```

- **Python 3** or **Node.js 18+** (to serve static files locally over HTTP)

---

## Step 1: Compile a DMN Model to Portable `.dmnir`

Pick any `.decision` or `.dmn` model — for example, the Small Traffic Violation benchmark model:

```bash
java -jar dmn-compiler/target/dmn-compiler-1.6.0-cli.jar compile \
  examples/benchmark-models/small-traffic-violation.dmn \
  --out tmp/traffic-violation.dmnir
```

---

## Step 2: Generate a Self-Describing WebAssembly Crate (`--target wasm`)

Build and run `dmn-generator-rust` with `--target wasm`:

```bash
cargo build --manifest-path dmn-generator-rust/Cargo.toml --release --offline

./dmn-generator-rust/target/release/dmn-generator-rust \
  --target wasm \
  tmp/traffic-violation.dmnir \
  tmp/traffic-violation-wasm
```

This generates a complete, zero-dependency crate and browser runner in `tmp/traffic-violation-wasm/`:

| File | What it does |
| --- | --- |
| `Cargo.toml` | `cdylib` crate configured for small `.wasm` size (`opt-level = "z"`, `lto = "thin"`, `panic = "abort"`, `strip = true`) |
| `lib.rs` | Generated DMN logic, exact `DECIMAL128` FEEL runtime, and `pub mod wasm_abi` (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`, `dmn_schema_json`) |
| `dmn_wasm_host.mjs` | Zero-dependency ES module wrapper exposing `loadDmnWasm(bytesOrModule)` -> `{ instance, schema(), evaluate(inputs) }` |
| `dmn_schema.json` | Static JSON schema of the root model, its inputs (including nested records/lists), and its decisions |
| `index.html` | Ready-to-run browser UI that calls `engine.schema()` to auto-generate an input form |

---

## Step 3: Compile the `.wasm` Binary

```bash
cd tmp/traffic-violation-wasm
cargo build --release --target wasm32-unknown-unknown --offline
```

Your standalone WebAssembly module is written to:

```text
target/wasm32-unknown-unknown/release/generated_dmn.wasm
```

Copy it next to `index.html` (or let `index.html` auto-discover it from `target/wasm32-unknown-unknown/release/generated_dmn.wasm`):

```bash
cp target/wasm32-unknown-unknown/release/generated_dmn.wasm ./generated_dmn.wasm
```

---

## Step 4: Run It in Your Browser

Browsers block `fetch()` for `.wasm` files over `file://`, so serve the directory with any static HTTP server:

```bash
python -m http.server 8080
```

Open `http://localhost:8080/` in your browser:

1. `index.html` automatically fetches `generated_dmn.wasm`, instantiates it via `loadDmnWasm`, and calls `engine.schema()`.
2. Edit inputs using either the auto-generated **Form** tab or the synced **Raw JSON** tab, then click **Evaluate**.
3. Click **Run 1,000x Benchmark** to measure browser WebAssembly throughput (`evals/s` and average `µs/eval`).
4. Even if you open `index.html` directly from disk (`file://`), you can still drag and drop any `.wasm` file onto the page to evaluate it.

---

## Step 5: Embed in Your Own Web App

To embed any compiled DMN `.wasm` module into an existing web application (React, Vue, Svelte, vanilla JS, or Cloudflare Workers), copy `dmn_wasm_host.mjs` and `generated_dmn.wasm` into your static assets:

```html
<script type="module">
  import { loadDmnWasm } from "./dmn_wasm_host.mjs";

  const bytes = await fetch("./generated_dmn.wasm").then((r) => r.arrayBuffer());
  const engine = await loadDmnWasm(bytes);

  // Inspect model inputs, types, and decisions embedded in the .wasm binary
  console.log("Schema:", engine.schema());

  // Evaluate with exact IEEE-754 DECIMAL128 math
  const outputs = engine.evaluate({ Speed: 85, SpeedLimit: 50 });
  console.log("Outputs:", outputs); // { "Violation Points": 10 }
</script>
```

---

## Step 6: Run the Multi-Model Benchmark Playground Locally

The repository includes a pre-built multi-model playground showcasing all three benchmark tiers (**Small**, **Medium**, and **Big**):

```bash
python -m http.server 8080 --directory examples/wasm-browser-playground
```

Open `http://localhost:8080/` to switch between:

- **Small:** `small-traffic-violation.wasm` (~98 KB, 2 inputs, 1 decision)
- **Medium:** `medium-abigone.wasm` (~108 KB, 10 inputs, 21 decisions)
- **Big:** `big-ch11-loan-origination.wasm` (~245 KB, 4 nested-record inputs, 11 decisions)

To rebuild all three showcase `.wasm` binaries from source:

```bash
python tools/build_wasm_playground.py
```

---

## Step 7: Verify in a Real Headless Browser (Playwright)

Run the automated Chromium E2E test suite against the playground:

```bash
cd tools/wasm-browser-e2e
npm install
npx playwright install chromium
npm test
```

---

## Related Documentation

- [Live WebAssembly Playground](../playground.md)
- [WebAssembly Usage Guide (C-ABI Reference)](webassembly-guide.md)
- [Standalone Rust Generator Guide](rust-generator-guide.md)
