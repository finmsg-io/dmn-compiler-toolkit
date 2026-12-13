# Live WebAssembly Playground

Run compiled DMN models **locally in your browser** using standalone `wasm32-unknown-unknown` binaries produced by `dmn-generator-rust --target wasm` — no JVM, no backend calls, and exact IEEE-754 `DECIMAL128` arithmetic.

Switch between single-file benchmark tiers (**Small**, **Medium**, **Big**) and the **Multi-File** 3-file model, test presets or custom inputs, inspect/download the `.decision`, `.dmn` (or multi-file `.zip`), `.dmnir`, and `.wasm` artifacts, or drag and drop any custom DMN `.wasm` binary (all inputs and custom binaries stay strictly in browser memory).

<div id="dmn-wasm-playground"></div>

<script type="module">
  import { mountDmnPlayground } from "../assets/wasm/playground.mjs";
  mountDmnPlayground(document.getElementById("dmn-wasm-playground"));
</script>

---

## Rebuilding These `.wasm` Binaries

All three showcase binaries are compiled directly from `examples/benchmark-models/` via `dmn-compiler` (DMNIR `v1.0`) and `dmn-generator-rust --target wasm`:

```bash
python tools/build_wasm_playground.py
```

For full C-ABI details (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`, `dmn_schema_json`) and Node.js / Cloudflare Workers / polyglot host examples, see the [WebAssembly Usage Guide](guides/webassembly-guide.md).
