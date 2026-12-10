# DMN WebAssembly Browser Playground

A zero-dependency browser playground running pre-compiled DMN 1.3 benchmark models (**Small**, **Medium**, and **Big**) directly in your browser via `WebAssembly.instantiate` — no JVM, no backend server, and no npm bundler required.

## Included Models

| Tier | Model | Source |
| --- | --- | --- |
| Small | Traffic Violation | `examples/benchmark-models/small-traffic-violation.dmn` |
| Medium | Abigone (Apache KIE) | `examples/benchmark-models/medium-abigone.dmn` |
| Big | OMG Ch. 11 Loan Origination | `examples/benchmark-models/big-ch11-loan-origination.dmn` |

You can also drag and drop (or upload) **any** `.wasm` module built with `dmn-generator-rust --target wasm`; the UI reads its embedded `dmn_schema_json()` export to auto-generate the input form.

## Run Locally

Browsers block `fetch()` for `.wasm` files over `file://`, so serve this folder with any static HTTP server:

```bash
# Python 3
python -m http.server 8080 --directory examples/wasm-browser-playground
# Then open http://localhost:8080/
```

Or with Node.js:

```bash
npx serve examples/wasm-browser-playground
```

> **Tip:** If you open `index.html` directly via `file://`, you can still use the **Load custom .wasm** button or drag-and-drop any `.wasm` file from `wasm/`.

## Rebuild the `.wasm` Assets

```bash
python tools/build_wasm_playground.py
```
