# Live WebAssembly Playground

Run compiled DMN 1.3 models **100% locally in your browser** using standalone `wasm32-unknown-unknown` binaries produced by `dmn-generator-rust --target wasm` — zero JVM, zero backend calls, and exact IEEE-754 `DECIMAL128` arithmetic.

Switch between the three benchmark tiers (**Small**, **Medium**, **Big**), click a preset scenario, edit inputs via the auto-generated form or Raw JSON, run the **1,000x** browser benchmark, or drag and drop any custom DMN `.wasm` binary (whose embedded `dmn_schema_json()` export automatically builds the form).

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
