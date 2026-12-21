//! Zero-dependency WebAssembly (`wasm32-unknown-unknown` / WASI) ABI emitter
//! for generated Rust DMN crates (`R15-03` / `IDEA-010`).

use crate::proto::{
    DmnIrArtifact, DmnIrCollectionDefinition, DmnIrRecordDefinition, DmnIrScalarType,
    DmnIrTypeReference, DmnIrVariable, dmn_ir_type_reference,
};
use std::collections::BTreeMap;

fn push_json_str(out: &mut String, s: &str) {
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
}

fn scalar_kind_name(raw: i32) -> &'static str {
    match DmnIrScalarType::try_from(raw).unwrap_or(DmnIrScalarType::ScalarTypeUnspecified) {
        DmnIrScalarType::ScalarTypeBoolean => "boolean",
        DmnIrScalarType::ScalarTypeNumber => "number",
        DmnIrScalarType::ScalarTypeString => "string",
        DmnIrScalarType::ScalarTypeDate => "date",
        DmnIrScalarType::ScalarTypeTime => "time",
        DmnIrScalarType::ScalarTypeDateTime => "dateTime",
        DmnIrScalarType::ScalarTypeDuration => "duration",
        DmnIrScalarType::ScalarTypeNull => "null",
        DmnIrScalarType::ScalarTypeUnspecified => "any",
    }
}

struct SchemaIndex<'a> {
    records: BTreeMap<(&'a str, &'a str), &'a DmnIrRecordDefinition>,
    collections: BTreeMap<(&'a str, &'a str), &'a DmnIrCollectionDefinition>,
}

impl<'a> SchemaIndex<'a> {
    fn from_artifact(artifact: &'a DmnIrArtifact) -> Self {
        let mut records = BTreeMap::new();
        let mut collections = BTreeMap::new();
        for model in &artifact.models {
            let ns = model.namespace.as_str();
            for rec in &model.record_definitions {
                if let Some(id) = &rec.identity {
                    records.insert((ns, id.id.as_str()), rec);
                }
            }
            for col in &model.collection_definitions {
                if let Some(id) = &col.identity {
                    collections.insert((ns, id.id.as_str()), col);
                }
            }
        }
        Self {
            records,
            collections,
        }
    }

    fn write_record(&self, out: &mut String, ns: &str, id: &str, depth: usize) {
        if depth > 12 {
            out.push_str("{\"kind\":\"record\",\"fields\":[]}");
            return;
        }
        let Some(rec) = self.records.get(&(ns, id)) else {
            out.push_str("{\"kind\":\"record\",\"fields\":[]}");
            return;
        };
        out.push_str("{\"kind\":\"record\"");
        if let Some(ident) = &rec.identity
            && !ident.name.is_empty()
        {
            out.push_str(",\"name\":");
            push_json_str(out, &ident.name);
        }
        out.push_str(",\"fields\":[");
        for (i, field) in rec.fields.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str("{\"name\":");
            push_json_str(out, &field.name);
            out.push_str(",\"type\":");
            self.write_type_ref(out, field.r#type.as_ref(), depth + 1);
            out.push('}');
        }
        out.push_str("]}");
    }

    fn write_collection(&self, out: &mut String, ns: &str, id: &str, depth: usize) {
        if depth > 12 {
            out.push_str("{\"kind\":\"list\",\"elementType\":{\"kind\":\"any\"}}");
            return;
        }
        let Some(col) = self.collections.get(&(ns, id)) else {
            out.push_str("{\"kind\":\"list\",\"elementType\":{\"kind\":\"any\"}}");
            return;
        };
        out.push_str("{\"kind\":\"list\"");
        if let Some(ident) = &col.identity
            && !ident.name.is_empty()
        {
            out.push_str(",\"name\":");
            push_json_str(out, &ident.name);
        }
        out.push_str(",\"elementType\":");
        if let Some(r) = &col.record_type {
            self.write_record(out, &r.model_namespace, &r.element_id, depth + 1);
        } else if let Some(c) = &col.collection_type {
            self.write_collection(out, &c.model_namespace, &c.element_id, depth + 1);
        } else {
            out.push_str("{\"kind\":");
            push_json_str(out, scalar_kind_name(col.element_type));
            out.push('}');
        }
        out.push('}');
    }

    fn write_type_ref(&self, out: &mut String, tr: Option<&DmnIrTypeReference>, depth: usize) {
        match tr.and_then(|t| t.kind.as_ref()) {
            Some(dmn_ir_type_reference::Kind::ScalarType(s)) => {
                out.push_str("{\"kind\":");
                push_json_str(out, scalar_kind_name(*s));
                out.push('}');
            }
            Some(dmn_ir_type_reference::Kind::RecordType(r)) => {
                self.write_record(out, &r.model_namespace, &r.element_id, depth);
            }
            Some(dmn_ir_type_reference::Kind::CollectionType(c)) => {
                self.write_collection(out, &c.model_namespace, &c.element_id, depth);
            }
            None => out.push_str("{\"kind\":\"any\"}"),
        }
    }

    fn write_variable_type(&self, out: &mut String, var: Option<&DmnIrVariable>) {
        let Some(var) = var else {
            out.push_str("{\"kind\":\"any\"}");
            return;
        };
        if let Some(r) = &var.record_type {
            self.write_record(out, &r.model_namespace, &r.element_id, 0);
        } else if let Some(c) = &var.collection_type {
            self.write_collection(out, &c.model_namespace, &c.element_id, 0);
        } else {
            out.push_str("{\"kind\":");
            push_json_str(out, scalar_kind_name(var.r#type));
            out.push('}');
        }
    }
}

/// Builds a self-describing JSON schema for the root DMN model (inputs, types, decisions).
pub fn build_schema_json(artifact: &DmnIrArtifact) -> String {
    let idx = SchemaIndex::from_artifact(artifact);
    let root_ns = &artifact.root_model_namespace;
    let root = artifact.models.iter().find(|m| m.namespace == *root_ns);

    let mut out = String::new();
    out.push_str("{\"model\":{\"name\":");
    let model_name = root
        .and_then(|m| m.identity.as_ref())
        .map(|i| i.name.as_str())
        .unwrap_or("DMN Model");
    let model_id = root
        .and_then(|m| m.identity.as_ref())
        .map(|i| i.id.as_str())
        .unwrap_or("");
    push_json_str(&mut out, model_name);
    out.push_str(",\"id\":");
    push_json_str(&mut out, model_id);
    out.push_str(",\"namespace\":");
    push_json_str(&mut out, root_ns);
    out.push_str("},\"inputs\":[");

    if let Some(model) = root {
        let mut first = true;
        for inp in &model.inputs {
            if let Some(id) = &inp.identity {
                if !first {
                    out.push(',');
                }
                first = false;
                out.push_str("{\"name\":");
                push_json_str(&mut out, &id.name);
                out.push_str(",\"id\":");
                push_json_str(&mut out, &id.id);
                out.push_str(",\"type\":");
                idx.write_variable_type(&mut out, inp.variable.as_ref());
                out.push('}');
            }
        }
        out.push_str("],\"decisions\":[");
        let mut first_dec = true;
        for dec in &model.decisions {
            if let Some(id) = &dec.identity {
                if !first_dec {
                    out.push(',');
                }
                first_dec = false;
                out.push_str("{\"name\":");
                push_json_str(&mut out, &id.name);
                out.push_str(",\"id\":");
                push_json_str(&mut out, &id.id);
                out.push_str(",\"type\":");
                idx.write_variable_type(&mut out, dec.variable.as_ref());
                out.push('}');
            }
        }
        out.push_str("]}");
    } else {
        out.push_str("],\"decisions\":[]}");
    }
    out
}

/// Emits a zero-dependency `pub mod wasm_abi` exposing linear-memory C-ABI
/// functions (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`, `dmn_schema_json`)
/// that accept and return UTF-8 JSON without requiring `serde` or `wasm-bindgen`.
pub fn emit_wasm_abi_module(artifact: &DmnIrArtifact) -> String {
    let root_ns = &artifact.root_model_namespace;
    let mut input_entries = String::new();
    let mut decision_entries = String::new();

    for model in &artifact.models {
        if model.namespace != *root_ns {
            continue;
        }
        for inp in &model.inputs {
            if let Some(id) = &inp.identity {
                input_entries.push_str(&format!(
                    "        ({:?}, {:?}, {:?}),\n",
                    id.name, model.namespace, id.id
                ));
            }
        }
        for dec in &model.decisions {
            if let Some(id) = &dec.identity {
                decision_entries.push_str(&format!(
                    "        ({:?}, {:?}, {:?}),\n",
                    id.name, model.namespace, id.id
                ));
            }
        }
    }

    let schema_json = build_schema_json(artifact);

    let mut out = String::new();
    out.push_str("\n#[allow(dead_code, unused_variables, clippy::all)]\npub mod wasm_abi {\n");
    out.push_str("    use super::{evaluate, Coeff, Value};\n");
    out.push_str("    use std::collections::BTreeMap;\n\n");
    out.push_str("    const ROOT_INPUTS: &[(&str, &str, &str)] = &[\n");
    out.push_str(&input_entries);
    out.push_str("    ];\n\n");
    out.push_str("    const ROOT_DECISIONS: &[(&str, &str, &str)] = &[\n");
    out.push_str(&decision_entries);
    out.push_str("    ];\n\n");
    out.push_str(&format!("    const SCHEMA_JSON: &str = {schema_json:?};\n\n"));
    out.push_str(WASM_ABI_RUNTIME);
    out.push_str("}\n");
    out
}

/// Ready-to-use Node.js / Browser ES module wrapper for the generated `.wasm` binary.
pub const WASM_HOST_MJS: &str = r#"// Minimal zero-dependency ES module host for FinMsg DMN WebAssembly (`--target wasm`).
// Works in Node.js 18+, Deno, Bun, Cloudflare Workers, and modern browsers.

export async function loadDmnWasm(wasmBytesOrModule) {
  const instantiated = await WebAssembly.instantiate(wasmBytesOrModule, {});
  const instance = instantiated.instance ?? instantiated;
  const { memory, dmn_abi_version, dmn_alloc, dmn_dealloc, dmn_eval_json, dmn_schema_json } = instance.exports;
  const encoder = new TextEncoder();
  const decoder = new TextDecoder("utf-8");
  let cachedSchema;

  function readPackedString(packed) {
    const outPtr = Number(packed >> 32n);
    const outLen = Number(packed & 0xffffffffn);
    try {
      return decoder.decode(new Uint8Array(memory.buffer, outPtr, outLen));
    } finally {
      dmn_dealloc(outPtr, outLen);
    }
  }

  return {
    instance,
    abiVersion() {
      return typeof dmn_abi_version === "function" ? Number(dmn_abi_version()) : 1;
    },
    schema() {
      if (cachedSchema !== undefined) {
        return cachedSchema;
      }
      if (typeof dmn_schema_json !== "function") {
        cachedSchema = null;
        return null;
      }
      cachedSchema = JSON.parse(readPackedString(dmn_schema_json()));
      return cachedSchema;
    },
    evaluate(inputsObj) {
      const inBytes = encoder.encode(JSON.stringify(inputsObj ?? {}));
      const inPtr = dmn_alloc(inBytes.length);
      let packed;
      try {
        new Uint8Array(memory.buffer, inPtr, inBytes.length).set(inBytes);
        packed = dmn_eval_json(inPtr, inBytes.length);
      } finally {
        dmn_dealloc(inPtr, inBytes.length);
      }

      const outJson = readPackedString(packed);
      const parsed = JSON.parse(outJson);
      if (!parsed.ok) {
        throw new Error(parsed.error || "DMN Wasm evaluation failed");
      }
      return parsed.outputs;
    }
  };
}
"#;

/// Zero-dependency interactive browser UI emitted alongside `--target wasm` crates.
pub const WASM_BROWSER_HTML: &str = r#"<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>DMN WebAssembly Runner</title>
  <style>
    :root { --bg: #0f172a; --card: #1e293b; --border: #334155; --text: #f8fafc; --muted: #94a3b8; --accent: #38bdf8; --ok: #22c55e; --err: #f87171; }
    * { box-sizing: border-box; }
    body { margin: 0; font-family: system-ui, -apple-system, sans-serif; background: var(--bg); color: var(--text); padding: 1.5rem; }
    .wrap { max-width: 1100px; margin: 0 auto; display: grid; gap: 1rem; }
    header { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 1rem; border-bottom: 1px solid var(--border); padding-bottom: 1rem; }
    h1 { margin: 0; font-size: 1.35rem; }
    .meta { color: var(--muted); font-size: 0.9rem; }
    .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 1rem; }
    @media (max-width: 820px) { .grid { grid-template-columns: 1fr; } }
    .card { background: var(--card); border: 1px solid var(--border); border-radius: 10px; padding: 1rem; display: flex; flex-direction: column; gap: 0.75rem; }
    .row { display: flex; flex-wrap: wrap; gap: 0.5rem; align-items: center; }
    button, .file-btn { background: #0284c7; color: #fff; border: 0; border-radius: 6px; padding: 0.5rem 0.9rem; font-weight: 600; cursor: pointer; font-size: 0.9rem; }
    button.secondary { background: #334155; }
    button:disabled { opacity: 0.5; cursor: not-allowed; }
    .tabs { display: flex; gap: 0.4rem; }
    .tabs button.active { background: var(--accent); color: #0f172a; }
    .field { display: flex; flex-direction: column; gap: 0.25rem; margin-bottom: 0.6rem; }
    .field label { font-size: 0.85rem; color: var(--muted); }
    .field input, textarea { background: #0f172a; color: var(--text); border: 1px solid var(--border); border-radius: 6px; padding: 0.45rem 0.6rem; font-family: ui-monospace, SFMono-Regular, monospace; font-size: 0.9rem; }
    textarea { width: 100%; min-height: 220px; resize: vertical; }
    fieldset { border: 1px solid var(--border); border-radius: 8px; padding: 0.7rem; margin: 0 0 0.75rem; }
    legend { font-size: 0.85rem; color: var(--accent); padding: 0 0.35rem; }
    pre { margin: 0; background: #0f172a; border: 1px solid var(--border); border-radius: 6px; padding: 0.75rem; overflow: auto; font-size: 0.88rem; }
    .stats { display: flex; flex-wrap: wrap; gap: 0.75rem; font-size: 0.85rem; color: var(--muted); }
    .pill { background: #0f172a; border: 1px solid var(--border); border-radius: 999px; padding: 0.2rem 0.65rem; }
    .drop { border: 1px dashed var(--border); border-radius: 8px; padding: 0.6rem 0.8rem; font-size: 0.85rem; color: var(--muted); }
    .err { color: var(--err); }
    .ok { color: var(--ok); }
  </style>
</head>
<body>
  <div class="wrap">
    <header>
      <div>
        <h1 id="modelTitle">DMN WebAssembly Runner</h1>
        <div id="modelMeta" class="meta">Zero-dependency WebAssembly execution in your browser</div>
      </div>
      <div class="row">
        <label class="file-btn">Load .wasm<input id="wasmFile" type="file" accept=".wasm" hidden /></label>
      </div>
    </header>
    <div id="dropZone" class="drop">Tip: Serve this folder over HTTP to auto-load <code>generated_dmn.wasm</code>, or drop any compiled DMN <code>.wasm</code> file here.</div>
    <div class="stats">
      <span class="pill" id="statStatus">Status: Loading...</span>
      <span class="pill" id="statSize">Size: —</span>
      <span class="pill" id="statLatency">Last eval: —</span>
      <span class="pill" id="statBench">1,000x: —</span>
    </div>
    <div class="grid">
      <section class="card">
        <div class="row" style="justify-content: space-between;">
          <strong>Inputs</strong>
          <div class="tabs">
            <button id="tabForm" class="secondary active" type="button">Form</button>
            <button id="tabJson" class="secondary" type="button">Raw JSON</button>
          </div>
        </div>
        <div id="formContainer"></div>
        <textarea id="jsonInput" hidden>{}</textarea>
        <div class="row">
          <button id="btnEval" type="button" disabled>Evaluate</button>
          <button id="btnBench" class="secondary" type="button" disabled>Run 1,000x Benchmark</button>
        </div>
      </section>
      <section class="card">
        <strong>Outputs</strong>
        <pre id="outputPre">Load a .wasm module to evaluate.</pre>
      </section>
    </div>
  </div>
  <script type="module">
    import { loadDmnWasm } from "./dmn_wasm_host.mjs";

    let engine = null;
    let schema = null;
    let mode = "form";

    const $ = (id) => document.getElementById(id);
    const defaultForType = (t) => {
      if (!t) return null;
      if (t.kind === "number") return 0;
      if (t.kind === "boolean") return false;
      if (t.kind === "string") return "";
      if (t.kind === "date") return "2026-01-01";
      if (t.kind === "list") return [];
      if (t.kind === "record") {
        const obj = {};
        for (const f of (t.fields || [])) obj[f.name] = defaultForType(f.type);
        return obj;
      }
      return null;
    };

    function buildDefaultPayload(s) {
      const obj = {};
      for (const inp of (s?.inputs || [])) obj[inp.name] = defaultForType(inp.type);
      return obj;
    }

    function renderFields(container, items, values, pathPrefix) {
      for (const item of items) {
        const path = pathPrefix ? `${pathPrefix}.${item.name}` : item.name;
        const t = item.type || { kind: "any" };
        if (t.kind === "record" && Array.isArray(t.fields) && t.fields.length) {
          const fs = document.createElement("fieldset");
          const lg = document.createElement("legend");
          lg.textContent = item.name;
          fs.appendChild(lg);
          renderFields(fs, t.fields, (values && values[item.name]) || {}, path);
          container.appendChild(fs);
        } else {
          const div = document.createElement("div");
          div.className = "field";
          const lbl = document.createElement("label");
          lbl.textContent = `${item.name} (${t.kind})`;
          div.appendChild(lbl);
          const cur = values ? values[item.name] : defaultForType(t);
          if (t.kind === "boolean") {
            const inp = document.createElement("input");
            inp.type = "checkbox";
            inp.checked = Boolean(cur);
            inp.dataset.path = path;
            inp.dataset.kind = "boolean";
            div.appendChild(inp);
          } else {
            const inp = document.createElement("input");
            inp.type = t.kind === "number" ? "number" : "text";
            inp.step = "any";
            inp.value = cur === null || cur === undefined ? "" : (typeof cur === "object" ? JSON.stringify(cur) : String(cur));
            inp.dataset.path = path;
            inp.dataset.kind = t.kind;
            div.appendChild(inp);
          }
          container.appendChild(div);
        }
      }
    }

    function readFormPayload() {
      const root = {};
      for (const el of $("formContainer").querySelectorAll("[data-path]")) {
        const parts = el.dataset.path.split(".");
        let cursor = root;
        for (let i = 0; i < parts.length - 1; i++) {
          cursor[parts[i]] = cursor[parts[i]] || {};
          cursor = cursor[parts[i]];
        }
        const key = parts[parts.length - 1];
        const kind = el.dataset.kind;
        if (kind === "boolean") cursor[key] = el.checked;
        else if (kind === "number") cursor[key] = el.value === "" ? null : Number(el.value);
        else if (kind === "list" || kind === "any") {
          try { cursor[key] = JSON.parse(el.value); } catch { cursor[key] = el.value; }
        } else cursor[key] = el.value;
      }
      return root;
    }

    function getPayload() {
      return mode === "json" ? JSON.parse($("jsonInput").value) : readFormPayload();
    }

    async function initBytes(bytes, label) {
      engine = await loadDmnWasm(bytes);
      schema = engine.schema();
      $("statSize").textContent = `Size: ${(bytes.byteLength / 1024).toFixed(1)} KB`;
      $("statStatus").textContent = `Status: Ready (${label})`;
      $("statStatus").className = "pill ok";
      $("modelTitle").textContent = schema?.model?.name || label;
      $("modelMeta").textContent = schema?.model?.namespace || "Standalone DMN WebAssembly";
      const defaults = buildDefaultPayload(schema);
      $("jsonInput").value = JSON.stringify(defaults, null, 2);
      $("formContainer").innerHTML = "";
      renderFields($("formContainer"), schema?.inputs || [], defaults, "");
      $("btnEval").disabled = false;
      $("btnBench").disabled = false;
      runEval();
    }

    function runEval() {
      if (!engine) return;
      try {
        const payload = getPayload();
        const t0 = performance.now();
        const out = engine.evaluate(payload);
        const ms = performance.now() - t0;
        $("statLatency").textContent = `Last eval: ${(ms * 1000).toFixed(1)} µs`;
        $("outputPre").textContent = JSON.stringify(out, null, 2);
      } catch (err) {
        $("outputPre").textContent = `Error: ${err.message}`;
      }
    }

    $("btnEval").addEventListener("click", runEval);
    $("btnBench").addEventListener("click", () => {
      if (!engine) return;
      const payload = getPayload();
      for (let i = 0; i < 50; i++) engine.evaluate(payload);
      const t0 = performance.now();
      for (let i = 0; i < 1000; i++) engine.evaluate(payload);
      const ms = performance.now() - t0;
      const ops = Math.round(1000 / (ms / 1000));
      $("statBench").textContent = `1,000x: ${ms.toFixed(2)} ms (${ops.toLocaleString()} evals/s)`;
    });

    $("tabForm").addEventListener("click", () => {
      mode = "form";
      $("tabForm").classList.add("active");
      $("tabJson").classList.remove("active");
      $("formContainer").hidden = false;
      $("jsonInput").hidden = true;
      try {
        const parsed = JSON.parse($("jsonInput").value);
        $("formContainer").innerHTML = "";
        renderFields($("formContainer"), schema?.inputs || [], parsed, "");
      } catch {}
    });
    $("tabJson").addEventListener("click", () => {
      mode = "json";
      $("tabJson").classList.add("active");
      $("tabForm").classList.remove("active");
      $("jsonInput").value = JSON.stringify(readFormPayload(), null, 2);
      $("formContainer").hidden = true;
      $("jsonInput").hidden = false;
    });

    $("wasmFile").addEventListener("change", async (e) => {
      const f = e.target.files?.[0];
      if (f) await initBytes(await f.arrayBuffer(), f.name);
    });
    $("dropZone").addEventListener("dragover", (e) => e.preventDefault());
    $("dropZone").addEventListener("drop", async (e) => {
      e.preventDefault();
      const f = e.dataTransfer?.files?.[0];
      if (f) await initBytes(await f.arrayBuffer(), f.name);
    });

    for (const candidate of ["./generated_dmn.wasm", "./target/wasm32-unknown-unknown/release/generated_dmn.wasm"]) {
      try {
        const res = await fetch(candidate);
        if (res.ok) {
          await initBytes(await res.arrayBuffer(), candidate);
          break;
        }
      } catch {}
    }
    if (!engine) {
      $("statStatus").textContent = "Status: Select or drop a .wasm file";
    }
  </script>
</body>
</html>
"#;

const WASM_ABI_RUNTIME: &str = r#"    /// Frozen `wasm_abi` contract major version (`1` as of v1.7.0).
    #[unsafe(no_mangle)]
    pub extern "C" fn dmn_abi_version() -> u32 {
        1
    }

    #[unsafe(no_mangle)]
    pub extern "C" fn dmn_alloc(len: usize) -> *mut u8 {
        let mut buf = Vec::<u8>::with_capacity(len.max(1));
        let ptr = buf.as_mut_ptr();
        std::mem::forget(buf);
        ptr
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn dmn_dealloc(ptr: *mut u8, len: usize) {
        if !ptr.is_null() {
            unsafe {
                let _ = Vec::from_raw_parts(ptr, 0, len.max(1));
            }
        }
    }

    /// Returns a packed `u64` (`(out_ptr << 32) | out_len`) pointing to a UTF-8 JSON
    /// schema describing the root model, its inputs (with types), and its decisions.
    /// Caller frees the returned buffer via `dmn_dealloc(out_ptr, out_len)`.
    #[unsafe(no_mangle)]
    pub extern "C" fn dmn_schema_json() -> u64 {
        let bytes = SCHEMA_JSON.as_bytes();
        let len = bytes.len();
        let out_ptr = dmn_alloc(len);
        unsafe {
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_ptr, len);
        }
        ((out_ptr as u64) << 32) | (len as u64)
    }

    pub fn schema_json_str() -> &'static str {
        SCHEMA_JSON
    }

    /// Evaluates a UTF-8 JSON object of input name -> value, returning a packed
    /// `u64` (`(out_ptr << 32) | out_len`) pointing to a UTF-8 JSON response
    /// `{"ok":true,"outputs":{...}}` or `{"ok":false,"error":"..."}`.
    /// Caller frees the returned buffer via `dmn_dealloc(out_ptr, out_len)`.
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn dmn_eval_json(in_ptr: *const u8, in_len: usize) -> u64 {
        let input_slice = if in_ptr.is_null() || in_len == 0 {
            b"{}"
        } else {
            unsafe { std::slice::from_raw_parts(in_ptr, in_len) }
        };
        let response = eval_json_str(std::str::from_utf8(input_slice).unwrap_or("{}"));
        let bytes = response.into_bytes();
        let len = bytes.len();
        let out_ptr = dmn_alloc(len);
        unsafe {
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_ptr, len);
        }
        ((out_ptr as u64) << 32) | (len as u64)
    }

    /// 64-bit pointer-safe C-ABI allocator for Linux `x86_64` / `aarch64`
    /// `cdylib` consumers (e.g., JDK 25 Panama FFM `DmnRustFfmEvaluator`).
    #[unsafe(no_mangle)]
    pub extern "C" fn dmn_ffm_alloc(len: usize) -> *mut u8 {
        dmn_alloc(len)
    }

    /// 64-bit pointer-safe C-ABI deallocator paired with `dmn_ffm_alloc` and
    /// `dmn_ffm_eval_json`.
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn dmn_ffm_dealloc(ptr: *mut u8, len: usize) {
        unsafe { dmn_dealloc(ptr, len) }
    }

    /// 64-bit pointer-safe C-ABI JSON evaluator for Linux `x86_64` / `aarch64`
    /// `cdylib` shared libraries (ADR-0023). Writes the UTF-8 output byte length
    /// to `out_len_ptr` and returns a pointer to the allocated UTF-8 JSON buffer
    /// (freed by the caller via `dmn_ffm_dealloc`).
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn dmn_ffm_eval_json(
        in_ptr: *const u8,
        in_len: usize,
        out_len_ptr: *mut usize,
    ) -> *mut u8 {
        let input_slice = if in_ptr.is_null() || in_len == 0 {
            b"{}"
        } else {
            unsafe { std::slice::from_raw_parts(in_ptr, in_len) }
        };
        let response = eval_json_str(std::str::from_utf8(input_slice).unwrap_or("{}"));
        let bytes = response.into_bytes();
        let len = bytes.len();
        let out_ptr = dmn_alloc(len);
        if !out_ptr.is_null() {
            unsafe {
                std::ptr::copy_nonoverlapping(bytes.as_ptr(), out_ptr, len);
            }
        }
        if !out_len_ptr.is_null() {
            unsafe {
                *out_len_ptr = len;
            }
        }
        out_ptr
    }

    pub fn eval_json_str(json_input: &str) -> String {
        let parsed = match parse_json(json_input) {
            Ok(Value::Record(map)) => map,
            Ok(_) => return error_json("Root JSON payload must be an object"),
            Err(msg) => return error_json(msg),
        };

        let schema_inputs = parse_json(SCHEMA_JSON).ok().and_then(|s| match s {
            Value::Record(mut m) => m.remove("inputs"),
            _ => None,
        });

        let mut inputs: BTreeMap<(&'static str, &'static str), Value> = BTreeMap::new();
        for &(name, ns, id) in ROOT_INPUTS {
            if let Some(v) = parsed.get(name).or_else(|| parsed.get(id)) {
                let type_schema = find_input_type_schema(schema_inputs.as_ref(), name, id);
                let coerced = coerce_json_value(v.clone(), type_schema);
                inputs.insert((ns, id), coerced);
            }
        }

        match evaluate(&inputs) {
            Ok(out_map) => {
                let mut out = String::from("{\"ok\":true,\"outputs\":{");
                let mut first = true;
                for &(name, ns, id) in ROOT_DECISIONS {
                    if let Some(val) = out_map.get(&(ns, id)) {
                        if !first {
                            out.push(',');
                        }
                        first = false;
                        write_json_string(&mut out, name);
                        out.push(':');
                        write_json_value(&mut out, val);
                    }
                }
                out.push_str("}}");
                out
            }
            Err(err) => error_json(&format!("{err:?}")),
        }
    }

    fn find_input_type_schema<'a>(
        schema_inputs: Option<&'a Value>,
        name: &str,
        id: &str,
    ) -> Option<&'a Value> {
        let Value::List(items) = schema_inputs? else {
            return None;
        };
        for item in items {
            if let Value::Record(map) = item {
                let name_matches = matches!(map.get("name"), Some(Value::Text(s)) if s.as_str() == name);
                let id_matches = matches!(map.get("id"), Some(Value::Text(s)) if s.as_str() == id);
                if name_matches || id_matches {
                    return map.get("type");
                }
            }
        }
        None
    }

    fn parse_iso_date(s: &str) -> Option<(i32, u32, u32)> {
        let trimmed = s.trim();
        let (neg, rest) = match trimmed.strip_prefix('-') {
            Some(r) => (true, r),
            None => (false, trimmed),
        };
        let mut parts = rest.split('-');
        let y: i32 = parts.next()?.parse().ok()?;
        let m: u32 = parts.next()?.parse().ok()?;
        let d: u32 = parts.next()?.parse().ok()?;
        if parts.next().is_some() {
            return None;
        }
        let year = if neg { -y } else { y };
        Some((year, m, d))
    }

    fn coerce_json_value(val: Value, type_schema: Option<&Value>) -> Value {
        // Unwrap exact-value codec envelopes: {"$dmnType": "...", "value": "..."}
        if let Value::Record(ref map) = val
            && map.len() == 2
            && let (Some(Value::Text(tag)), Some(Value::Text(raw))) =
                (map.get("$dmnType"), map.get("value"))
        {
            match tag.as_str() {
                "decimal" => {
                    if let Ok(num) = parse_json(raw.as_str()) {
                        return num;
                    }
                }
                "date" => {
                    if let Some((year, month, day)) = parse_iso_date(raw.as_str()) {
                        return Value::Date { year, month, day };
                    }
                }
                "time" => return Value::Time(raw.as_str().to_string()),
                "dateTime" => return Value::DateTime(raw.as_str().to_string()),
                "duration" => return Value::Duration(raw.as_str().to_string()),
                _ => {}
            }
        }

        let Some(Value::Record(schema_map)) = type_schema else {
            return val;
        };
        let kind = match schema_map.get("kind") {
            Some(Value::Text(k)) => k.as_str(),
            _ => return val,
        };
        match (kind, val) {
            ("date", Value::Text(s)) => {
                if let Some((year, month, day)) = parse_iso_date(s.as_str()) {
                    Value::Date { year, month, day }
                } else {
                    Value::Text(s)
                }
            }
            ("time", Value::Text(s)) => Value::Time(s.as_str().to_string()),
            ("dateTime", Value::Text(s)) => Value::DateTime(s.as_str().to_string()),
            ("duration", Value::Text(s)) => Value::Duration(s.as_str().to_string()),
            ("record", Value::Record(mut map)) => {
                if let Some(Value::List(fields)) = schema_map.get("fields") {
                    for f in fields {
                        if let Value::Record(fmap) = f
                            && let Some(Value::Text(fname)) = fmap.get("name")
                            && let Some(existing) = map.remove(fname.as_str())
                        {
                            let coerced = coerce_json_value(existing, fmap.get("type"));
                            map.insert(fname.as_str().to_string(), coerced);
                        }
                    }
                }
                Value::Record(map)
            }
            ("list", Value::List(items)) => {
                let elem_schema = schema_map.get("elementType");
                Value::List(
                    items
                        .into_iter()
                        .map(|item| coerce_json_value(item, elem_schema))
                        .collect(),
                )
            }
            (_, other) => other,
        }
    }

    fn error_json(msg: &str) -> String {
        let mut s = String::from("{\"ok\":false,\"error\":");
        write_json_string(&mut s, msg);
        s.push('}');
        s
    }

    fn write_json_string(out: &mut String, s: &str) {
        out.push('"');
        for ch in s.chars() {
            match ch {
                '"' => out.push_str("\\\""),
                '\\' => out.push_str("\\\\"),
                '\n' => out.push_str("\\n"),
                '\r' => out.push_str("\\r"),
                '\t' => out.push_str("\\t"),
                c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
                c => out.push(c),
            }
        }
        out.push('"');
    }

    fn write_json_number(out: &mut String, coeff: &str, scale: i32) {
        let (neg, digits) = match coeff.strip_prefix('-') {
            Some(rest) => (true, rest),
            None => (false, coeff),
        };
        if digits.is_empty() || digits == "0" {
            out.push('0');
            return;
        }
        if neg {
            out.push('-');
        }
        if scale <= 0 {
            out.push_str(digits);
            for _ in 0..(-scale) {
                out.push('0');
            }
        } else {
            let s = scale as usize;
            if digits.len() <= s {
                out.push_str("0.");
                for _ in 0..(s - digits.len()) {
                    out.push('0');
                }
                out.push_str(digits);
            } else {
                let split = digits.len() - s;
                out.push_str(&digits[..split]);
                out.push('.');
                out.push_str(&digits[split..]);
            }
        }
    }

    fn write_json_value(out: &mut String, val: &Value) {
        match val {
            Value::Null => out.push_str("null"),
            Value::Boolean(b) => out.push_str(if *b { "true" } else { "false" }),
            Value::Number { coefficient, scale } => write_json_number(out, coefficient.as_str(), *scale),
            Value::Text(s) => write_json_string(out, s.as_str()),
            Value::Date { year, month, day } => {
                write_json_string(out, &format!("{year:04}-{month:02}-{day:02}"));
            }
            Value::Time(s) | Value::DateTime(s) | Value::Duration(s) => {
                write_json_string(out, s.as_str())
            }
            Value::List(items) => {
                out.push('[');
                for (i, item) in items.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    write_json_value(out, item);
                }
                out.push(']');
            }
            Value::Record(map) => {
                out.push('{');
                for (i, (k, v)) in map.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    write_json_string(out, k);
                    out.push(':');
                    write_json_value(out, v);
                }
                out.push('}');
            }
            _ => out.push_str("null"),
        }
    }

    struct JsonParser<'a> {
        bytes: &'a [u8],
        pos: usize,
    }

    fn parse_json(input: &str) -> Result<Value, &'static str> {
        let mut p = JsonParser { bytes: input.as_bytes(), pos: 0 };
        let val = p.parse_value()?;
        p.skip_ws();
        if p.pos != p.bytes.len() {
            return Err("Trailing characters after JSON value");
        }
        Ok(val)
    }

    impl<'a> JsonParser<'a> {
        fn skip_ws(&mut self) {
            while self.pos < self.bytes.len() && matches!(self.bytes[self.pos], b' ' | b'\n' | b'\r' | b'\t') {
                self.pos += 1;
            }
        }

        fn peek(&self) -> Option<u8> {
            self.bytes.get(self.pos).copied()
        }

        fn parse_value(&mut self) -> Result<Value, &'static str> {
            self.skip_ws();
            match self.peek() {
                Some(b'{') => self.parse_object(),
                Some(b'[') => self.parse_array(),
                Some(b'"') => Ok(Value::Text(Coeff::from(self.parse_string()?))),
                Some(b't') => {
                    self.expect_bytes(b"true")?;
                    Ok(Value::Boolean(true))
                }
                Some(b'f') => {
                    self.expect_bytes(b"false")?;
                    Ok(Value::Boolean(false))
                }
                Some(b'n') => {
                    self.expect_bytes(b"null")?;
                    Ok(Value::Null)
                }
                Some(b'-' | b'0'..=b'9') => self.parse_number(),
                _ => Err("Unexpected token in JSON"),
            }
        }

        fn expect_bytes(&mut self, expected: &[u8]) -> Result<(), &'static str> {
            if self.bytes[self.pos..].starts_with(expected) {
                self.pos += expected.len();
                Ok(())
            } else {
                Err("Invalid JSON literal")
            }
        }

        fn parse_object(&mut self) -> Result<Value, &'static str> {
            self.pos += 1; // '{'
            let mut map = BTreeMap::new();
            self.skip_ws();
            if self.peek() == Some(b'}') {
                self.pos += 1;
                return Ok(Value::Record(map));
            }
            loop {
                self.skip_ws();
                let key = self.parse_string()?;
                self.skip_ws();
                if self.peek() != Some(b':') {
                    return Err("Expected ':' in JSON object");
                }
                self.pos += 1;
                let val = self.parse_value()?;
                map.insert(key, val);
                self.skip_ws();
                match self.peek() {
                    Some(b',') => self.pos += 1,
                    Some(b'}') => {
                        self.pos += 1;
                        return Ok(Value::Record(map));
                    }
                    _ => return Err("Expected ',' or '}' in JSON object"),
                }
            }
        }

        fn parse_array(&mut self) -> Result<Value, &'static str> {
            self.pos += 1; // '['
            let mut items = Vec::new();
            self.skip_ws();
            if self.peek() == Some(b']') {
                self.pos += 1;
                return Ok(Value::List(items));
            }
            loop {
                items.push(self.parse_value()?);
                self.skip_ws();
                match self.peek() {
                    Some(b',') => self.pos += 1,
                    Some(b']') => {
                        self.pos += 1;
                        return Ok(Value::List(items));
                    }
                    _ => return Err("Expected ',' or ']' in JSON array"),
                }
            }
        }

        fn parse_string(&mut self) -> Result<String, &'static str> {
            if self.peek() != Some(b'"') {
                return Err("Expected '\"'");
            }
            self.pos += 1;
            let mut out = String::new();
            while self.pos < self.bytes.len() {
                let b = self.bytes[self.pos];
                self.pos += 1;
                if b == b'"' {
                    return Ok(out);
                }
                if b == b'\\' {
                    let esc = *self.bytes.get(self.pos).ok_or("Unterminated escape")?;
                    self.pos += 1;
                    match esc {
                        b'"' => out.push('"'),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'b' => out.push('\u{0008}'),
                        b'f' => out.push('\u{000C}'),
                        b'u' => {
                            if self.pos + 4 > self.bytes.len() {
                                return Err("Invalid \\u escape");
                            }
                            let hex = std::str::from_utf8(&self.bytes[self.pos..self.pos + 4])
                                .map_err(|_| "Invalid hex")?;
                            let code = u32::from_str_radix(hex, 16).map_err(|_| "Invalid hex")?;
                            self.pos += 4;
                            if let Some(ch) = char::from_u32(code) {
                                out.push(ch);
                            }
                        }
                        _ => return Err("Unknown JSON escape"),
                    }
                } else {
                    let start = self.pos - 1;
                    while self.pos < self.bytes.len()
                        && self.bytes[self.pos] != b'"'
                        && self.bytes[self.pos] != b'\\'
                    {
                        self.pos += 1;
                    }
                    let chunk = std::str::from_utf8(&self.bytes[start..self.pos])
                        .map_err(|_| "Invalid UTF-8 in JSON string")?;
                    out.push_str(chunk);
                }
            }
            Err("Unterminated JSON string")
        }

        fn parse_number(&mut self) -> Result<Value, &'static str> {
            let start = self.pos;
            if self.peek() == Some(b'-') {
                self.pos += 1;
            }
            while self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_digit() {
                self.pos += 1;
            }
            if self.peek() == Some(b'.') {
                self.pos += 1;
                while self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_digit() {
                    self.pos += 1;
                }
            }
            if matches!(self.peek(), Some(b'e' | b'E')) {
                self.pos += 1;
                if matches!(self.peek(), Some(b'+' | b'-')) {
                    self.pos += 1;
                }
                while self.pos < self.bytes.len() && self.bytes[self.pos].is_ascii_digit() {
                    self.pos += 1;
                }
            }
            let raw = std::str::from_utf8(&self.bytes[start..self.pos]).map_err(|_| "Invalid number")?;
            let (neg, body) = match raw.strip_prefix('-') {
                Some(r) => (true, r),
                None => (false, raw),
            };
            let (mantissa, exp) = match body.find(['e', 'E']) {
                Some(idx) => {
                    let e: i32 = body[idx + 1..].parse().map_err(|_| "Invalid exponent")?;
                    (&body[..idx], e)
                }
                None => (body, 0),
            };
            let (int_part, frac_part) = match mantissa.find('.') {
                Some(idx) => (&mantissa[..idx], &mantissa[idx + 1..]),
                None => (mantissa, ""),
            };
            let mut digits = format!("{int_part}{frac_part}");
            let trimmed = digits.trim_start_matches('0');
            if trimmed.is_empty() {
                return Ok(Value::Number { coefficient: Coeff::from("0"), scale: 0 });
            }
            digits = trimmed.to_string();
            let scale = (frac_part.len() as i32) - exp;
            let coeff_str = if neg { format!("-{digits}") } else { digits };
            Ok(Value::Number { coefficient: Coeff::from(coeff_str), scale })
        }
    }
"#;
