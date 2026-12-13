// Zero-dependency interactive DMN WebAssembly Playground widget.
// Resolves dmn_wasm_host.mjs, manifest.json, and .wasm binaries relative to import.meta.url.
import { loadDmnWasm } from "./dmn_wasm_host.mjs";

const STYLES = `
.dmn-pg {
  --pg-bg: #0f172a;
  --pg-surface: #1e293b;
  --pg-border: rgba(148, 163, 184, 0.28);
  --pg-text: #f8fafc;
  --pg-muted: #94a3b8;
  --pg-accent: #0284c7;
  --pg-accent-text: #ffffff;
  --pg-code-bg: #0b1120;
  --pg-code-text: #e2e8f0;
  --pg-ok: #16a34a;
  --pg-err: #dc2626;
  font-family: var(--sl-font, var(--md-text-font-family, system-ui, -apple-system, sans-serif));
  color: var(--pg-text);
  display: grid;
  gap: 0.9rem;
}
.dmn-pg[data-pg-theme="light"] {
  --pg-bg: #ffffff;
  --pg-surface: #f8fafc;
  --pg-border: #cbd5e1;
  --pg-text: #0f172a;
  --pg-muted: #475569;
  --pg-accent: #0284c7;
  --pg-accent-text: #ffffff;
  --pg-code-bg: #f1f5f9;
  --pg-code-text: #0f172a;
  --pg-ok: #15803d;
  --pg-err: #b91c1c;
}
.dmn-pg * { box-sizing: border-box; }
.dmn-pg-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  align-items: center;
  justify-content: space-between;
}
.dmn-pg-group { display: flex; flex-wrap: wrap; gap: 0.45rem; align-items: center; }
.dmn-pg-btn {
  appearance: none;
  border: 1px solid var(--pg-border);
  background: var(--pg-surface);
  color: var(--pg-text);
  border-radius: 7px;
  padding: 0.42rem 0.78rem;
  font-size: 0.85rem;
  font-weight: 600;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}
.dmn-pg-btn:hover:not(:disabled) { border-color: var(--pg-accent); }
.dmn-pg-btn.primary {
  background: var(--pg-accent);
  border-color: var(--pg-accent);
  color: var(--pg-accent-text);
}
.dmn-pg-btn.active {
  background: var(--pg-accent);
  border-color: var(--pg-accent);
  color: var(--pg-accent-text);
}
.dmn-pg-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.dmn-pg-desc {
  margin: 0;
  font-size: 0.88rem;
  color: var(--pg-muted);
}
.dmn-pg-drop {
  border: 1px dashed var(--pg-border);
  border-radius: 8px;
  padding: 0.55rem 0.8rem;
  font-size: 0.82rem;
  color: var(--pg-muted);
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 0.5rem;
}
.dmn-pg-drop.dragover { border-color: var(--pg-accent); }
.dmn-pg-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  font-size: 0.8rem;
}
.dmn-pg-pill {
  background: var(--pg-surface);
  border: 1px solid var(--pg-border);
  border-radius: 999px;
  padding: 0.2rem 0.65rem;
  color: var(--pg-muted);
}
.dmn-pg-pill.ok { color: var(--pg-ok); border-color: rgba(22, 163, 74, 0.45); }
.dmn-pg-pill.err { color: var(--pg-err); border-color: rgba(220, 38, 38, 0.45); }
.dmn-pg-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.05fr) minmax(0, 0.95fr);
  gap: 0.9rem;
}
@media (max-width: 860px) { .dmn-pg-grid { grid-template-columns: 1fr; } }
.dmn-pg-card {
  background: var(--pg-surface);
  border: 1px solid var(--pg-border);
  border-radius: 10px;
  padding: 0.95rem;
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
}
.dmn-pg-form {
  display: grid;
  gap: 0.55rem;
  max-height: 440px;
  overflow: auto;
  padding-right: 0.2rem;
}
.dmn-pg-field { display: grid; gap: 0.22rem; }
.dmn-pg-field.bool { display: flex; align-items: center; gap: 0.5rem; }
.dmn-pg-field label { font-size: 0.82rem; color: var(--pg-muted); }
.dmn-pg-field input[type="text"],
.dmn-pg-field input[type="number"],
.dmn-pg-textarea {
  width: 100%;
  background: var(--pg-bg);
  color: var(--pg-text);
  border: 1px solid var(--pg-border);
  border-radius: 6px;
  padding: 0.42rem 0.58rem;
  font-family: var(--md-code-font-family, ui-monospace, SFMono-Regular, monospace);
  font-size: 0.85rem;
}
.dmn-pg-textarea { min-height: 260px; resize: vertical; }
.dmn-pg-fieldset {
  border: 1px solid var(--pg-border);
  border-radius: 8px;
  padding: 0.65rem;
  margin: 0;
  display: grid;
  gap: 0.5rem;
}
.dmn-pg-fieldset legend {
  font-size: 0.8rem;
  font-weight: 700;
  color: var(--pg-accent);
  padding: 0 0.35rem;
}
.dmn-pg-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.83rem;
}
.dmn-pg-table th, .dmn-pg-table td {
  text-align: left;
  padding: 0.38rem 0.5rem;
  border-bottom: 1px solid var(--pg-border);
  vertical-align: top;
}
.dmn-pg-table th { color: var(--pg-muted); font-weight: 600; }
.dmn-pg-table td code {
  font-size: 0.82rem;
  word-break: break-word;
  background: var(--pg-code-bg);
  color: var(--pg-code-text);
  padding: 0.15rem 0.45rem;
  border-radius: 0.35rem;
  border: 1px solid var(--pg-border);
}
.dmn-pg-pre {
  margin: 0;
  background: var(--pg-code-bg);
  color: var(--pg-code-text);
  border: 1px solid var(--pg-border);
  border-radius: 6px;
  padding: 0.7rem;
  overflow: auto;
  max-height: 300px;
  font-family: var(--sl-font-mono, var(--md-code-font-family, ui-monospace, SFMono-Regular, monospace));
  font-size: 0.82rem;
}
.dmn-pg-select {
  background: var(--pg-bg);
  color: var(--pg-text);
  border: 1px solid var(--pg-border);
  border-radius: 6px;
  padding: 0.32rem 0.55rem;
  font-size: 0.82rem;
  font-family: inherit;
}
.dmn-pg-source-pre {
  max-height: 380px;
  white-space: pre;
  tab-size: 2;
  color: var(--pg-text);
}
.dmn-pg-link-btn {
  text-decoration: none;
  display: inline-flex;
  align-items: center;
  gap: 0.3rem;
}
.dmn-pg-link-btn[aria-disabled="true"] {
  opacity: 0.45;
  pointer-events: none;
}
.dmn-pg.maximized {
  position: fixed;
  inset: 0;
  z-index: 2147483000;
  background: var(--pg-bg);
  padding: 1.25rem 1.5rem;
  overflow: auto;
  align-content: start;
}
.dmn-pg.maximized .dmn-pg-bar:first-child {
  position: sticky;
  top: 0;
  z-index: 10;
  background: var(--pg-bg);
  padding: 0.4rem 0 0.65rem;
  border-bottom: 1px solid var(--pg-border);
}
.dmn-pg.maximized .dmn-pg-form {
  max-height: 55vh;
}
.dmn-pg.maximized .dmn-pg-source-pre {
  max-height: 50vh;
}
body.dmn-pg-maximized header,
body.dmn-pg-maximized nav.sidebar,
body.dmn-pg-maximized .sidebar-pane {
  visibility: hidden !important;
}
`;

function defaultForType(t) {
  if (!t) return null;
  if (t.kind === "number") return 0;
  if (t.kind === "boolean") return false;
  if (t.kind === "string") return "";
  if (t.kind === "date") return "2026-01-01";
  if (t.kind === "list") return [];
  if (t.kind === "record") {
    const obj = {};
    for (const f of t.fields || []) obj[f.name] = defaultForType(f.type);
    return obj;
  }
  return null;
}

function buildDefaultPayload(schema) {
  const obj = {};
  for (const inp of schema?.inputs || []) {
    obj[inp.name] = defaultForType(inp.type);
  }
  return obj;
}

function escapeHtml(str) {
  return String(str)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;");
}

export async function mountDmnPlayground(rootEl, options = {}) {
  if (!rootEl) throw new Error("mountDmnPlayground requires a root element");

  if (!document.getElementById("dmn-wasm-playground-styles")) {
    const style = document.createElement("style");
    style.id = "dmn-wasm-playground-styles";
    style.textContent = STYLES;
    document.head.appendChild(style);
  }

  rootEl.innerHTML = `
    <div class="dmn-pg" data-testid="dmn-playground">
      <div class="dmn-pg-bar">
        <div class="dmn-pg-group" data-testid="model-switcher"></div>
        <div class="dmn-pg-group">
          <label class="dmn-pg-btn" style="display:inline-flex;align-items:center;gap:0.35rem;">
            Load custom .wasm
            <input type="file" accept=".wasm" hidden data-testid="wasm-file-input" />
          </label>
          <button type="button" class="dmn-pg-btn" data-testid="btn-theme" title="Toggle Light / Dark theme">&#x2600; Light</button>
          <button type="button" class="dmn-pg-btn" data-testid="btn-maximize" title="Expand playground to full screen (Esc to restore)">&#x26F6; Maximize</button>
        </div>
      </div>
      <p class="dmn-pg-desc" data-testid="model-description">Loading benchmark models...</p>
      <div class="dmn-pg-drop" data-testid="drop-zone">
        <span>Drag &amp; drop any <code>dmn-generator-rust --target wasm</code> binary here (also works as a <code>file://</code> fallback).</span>
        <span data-testid="model-namespace"></span>
      </div>
      <div class="dmn-pg-stats">
        <span class="dmn-pg-pill" data-testid="stat-status">Status: Initializing...</span>
        <span class="dmn-pg-pill" data-testid="stat-size">Size: —</span>
        <span class="dmn-pg-pill" data-testid="stat-schema">Schema: —</span>
        <span class="dmn-pg-pill" data-testid="stat-latency">Last eval: —</span>
        <span class="dmn-pg-pill" data-testid="stat-bench">1,000x: —</span>
      </div>
      <div class="dmn-pg-group" data-testid="preset-bar"></div>
      <div class="dmn-pg-grid">
        <section class="dmn-pg-card">
          <div class="dmn-pg-bar">
            <strong>Inputs</strong>
            <div class="dmn-pg-group">
              <button type="button" class="dmn-pg-btn active" data-testid="tab-form">Form</button>
              <button type="button" class="dmn-pg-btn" data-testid="tab-json">Raw JSON</button>
            </div>
          </div>
          <div class="dmn-pg-form" data-testid="form-container"></div>
          <textarea class="dmn-pg-textarea" data-testid="json-input" hidden>{}</textarea>
          <div class="dmn-pg-group">
            <button type="button" class="dmn-pg-btn primary" data-testid="btn-eval" disabled>Evaluate</button>
            <button type="button" class="dmn-pg-btn" data-testid="btn-bench" disabled>Run 1,000x Benchmark</button>
            <button type="button" class="dmn-pg-btn" data-testid="btn-bench-1m" disabled>Run 1,000,000 Benchmark</button>
          </div>
        </section>
        <section class="dmn-pg-card">
          <div class="dmn-pg-bar">
            <strong>Decision Outputs</strong>
            <span style="font-size:0.78rem;color:var(--pg-muted);">Exact IEEE-754 DECIMAL128</span>
          </div>
          <div style="overflow:auto;max-height:220px;">
            <table class="dmn-pg-table" data-testid="output-table">
              <thead><tr><th>Decision</th><th>Value</th></tr></thead>
              <tbody></tbody>
            </table>
          </div>
          <pre class="dmn-pg-pre" data-testid="output-json">Load a .wasm module to evaluate.</pre>
        </section>
      </div>
      <section class="dmn-pg-card" data-testid="artifacts-panel">
        <div class="dmn-pg-bar">
          <div class="dmn-pg-group">
            <strong>Model Source &amp; Artifacts</strong>
            <button type="button" class="dmn-pg-btn active" data-testid="src-tab-decision">.decision DSL</button>
            <button type="button" class="dmn-pg-btn" data-testid="src-tab-dmn">.dmn XML</button>
            <button type="button" class="dmn-pg-btn" data-testid="src-tab-schema">Schema JSON</button>
            <select class="dmn-pg-select" data-testid="src-file-select" hidden></select>
          </div>
          <div class="dmn-pg-group">
            <button type="button" class="dmn-pg-btn" data-testid="btn-copy-source">Copy</button>
            <a class="dmn-pg-btn dmn-pg-link-btn" data-testid="dl-decision" download aria-disabled="true">&#x2B07; .decision</a>
            <a class="dmn-pg-btn dmn-pg-link-btn" data-testid="dl-dmn" download aria-disabled="true">&#x2B07; .dmn</a>
            <a class="dmn-pg-btn dmn-pg-link-btn" data-testid="dl-dmnir" download aria-disabled="true">&#x2B07; .dmnir</a>
            <a class="dmn-pg-btn dmn-pg-link-btn" data-testid="dl-wasm" download aria-disabled="true">&#x2B07; .wasm</a>
          </div>
        </div>
        <pre class="dmn-pg-pre dmn-pg-source-pre" data-testid="source-viewer">Select a model to inspect its .decision DSL, DMN XML, or schema.</pre>
      </section>
    </div>
  `;

  const q = (testId) => rootEl.querySelector(`[data-testid="${testId}"]`);
  const pgEl = q("dmn-playground");
  const switcherEl = q("model-switcher");
  const btnThemeEl = q("btn-theme");
  const btnMaximizeEl = q("btn-maximize");
  const descEl = q("model-description");
  const nsEl = q("model-namespace");
  const dropEl = q("drop-zone");
  const fileEl = q("wasm-file-input");
  const statusEl = q("stat-status");
  const sizeEl = q("stat-size");
  const schemaEl = q("stat-schema");
  const latencyEl = q("stat-latency");
  const benchEl = q("stat-bench");
  const presetBarEl = q("preset-bar");
  const formEl = q("form-container");
  const jsonEl = q("json-input");
  const tabFormEl = q("tab-form");
  const tabJsonEl = q("tab-json");
  const btnEvalEl = q("btn-eval");
  const btnBenchEl = q("btn-bench");
  const btnBench1mEl = q("btn-bench-1m");
  const tableBodyEl = q("output-table").querySelector("tbody");
  const outputJsonEl = q("output-json");
  const srcTabDecisionEl = q("src-tab-decision");
  const srcTabDmnEl = q("src-tab-dmn");
  const srcTabSchemaEl = q("src-tab-schema");
  const srcFileSelectEl = q("src-file-select");
  const btnCopySourceEl = q("btn-copy-source");
  const dlDecisionEl = q("dl-decision");
  const dlDmnEl = q("dl-dmn");
  const dlDmnirEl = q("dl-dmnir");
  const dlWasmEl = q("dl-wasm");
  const sourceViewerEl = q("source-viewer");

  let manifest = { models: [] };
  let activeModelId = null;
  let activeModelMeta = null;
  let engine = null;
  let schema = null;
  let mode = "form";
  let sourceTab = "decision";
  let activeSourceFile = null;
  let bench1mCancelled = false;
  let bench1mRunning = false;
  const sourceCache = new Map();

  function detectHostTheme() {
    const dt = document.documentElement.dataset.theme;
    if (dt === "light" || dt === "dark") return dt;
    return "light";
  }

  function applyPgTheme(theme) {
    pgEl.dataset.pgTheme = theme;
    btnThemeEl.innerHTML = theme === "light" ? "&#x263E; Dark" : "&#x2600; Light";
    btnThemeEl.title = theme === "light" ? "Switch to Dark theme" : "Switch to Light theme";
  }

  applyPgTheme(detectHostTheme());
  new MutationObserver(() => {
    const dt = document.documentElement.dataset.theme;
    if (dt === "light" || dt === "dark") applyPgTheme(dt);
  }).observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme"] });

  btnThemeEl.addEventListener("click", () => {
    const next = pgEl.dataset.pgTheme === "light" ? "dark" : "light";
    applyPgTheme(next);
  });

  function renderFields(container, items, values, pathPrefix) {
    for (const item of items) {
      const path = pathPrefix ? `${pathPrefix}.${item.name}` : item.name;
      const t = item.type || { kind: "any" };
      if (t.kind === "record" && Array.isArray(t.fields) && t.fields.length) {
        const fs = document.createElement("fieldset");
        fs.className = "dmn-pg-fieldset";
        const lg = document.createElement("legend");
        lg.textContent = item.name;
        fs.appendChild(lg);
        renderFields(fs, t.fields, (values && values[item.name]) || {}, path);
        container.appendChild(fs);
      } else {
        const div = document.createElement("div");
        div.className = t.kind === "boolean" ? "dmn-pg-field bool" : "dmn-pg-field";
        const cur = values && item.name in values ? values[item.name] : defaultForType(t);
        if (t.kind === "boolean") {
          const inp = document.createElement("input");
          inp.type = "checkbox";
          inp.checked = Boolean(cur);
          inp.dataset.path = path;
          inp.dataset.kind = "boolean";
          const lbl = document.createElement("label");
          lbl.textContent = `${item.name} (boolean)`;
          div.appendChild(inp);
          div.appendChild(lbl);
        } else {
          const lbl = document.createElement("label");
          lbl.textContent = `${item.name} (${t.kind})`;
          const inp = document.createElement("input");
          inp.type = t.kind === "number" ? "number" : "text";
          inp.step = "any";
          inp.value =
            cur === null || cur === undefined
              ? ""
              : typeof cur === "object"
                ? JSON.stringify(cur)
                : String(cur);
          inp.dataset.path = path;
          inp.dataset.kind = t.kind;
          div.appendChild(lbl);
          div.appendChild(inp);
        }
        container.appendChild(div);
      }
    }
  }

  function setPayload(payload) {
    jsonEl.value = JSON.stringify(payload, null, 2);
    formEl.innerHTML = "";
    renderFields(formEl, schema?.inputs || [], payload, "");
  }

  function readFormPayload() {
    const root = {};
    for (const el of formEl.querySelectorAll("[data-path]")) {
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
        try {
          cursor[key] = JSON.parse(el.value);
        } catch {
          cursor[key] = el.value;
        }
      } else {
        cursor[key] = el.value;
      }
    }
    return root;
  }

  function getPayload() {
    return mode === "json" ? JSON.parse(jsonEl.value) : readFormPayload();
  }

  function renderOutputs(outputs) {
    tableBodyEl.innerHTML = "";
    for (const [k, v] of Object.entries(outputs || {})) {
      const tr = document.createElement("tr");
      tr.innerHTML = `<td>${escapeHtml(k)}</td><td><code>${escapeHtml(JSON.stringify(v))}</code></td>`;
      tableBodyEl.appendChild(tr);
    }
    outputJsonEl.textContent = JSON.stringify(outputs, null, 2);
  }

  function evaluateNow() {
    if (!engine) return;
    try {
      const payload = getPayload();
      const t0 = performance.now();
      const outputs = engine.evaluate(payload);
      const ms = performance.now() - t0;
      latencyEl.textContent = `Last eval: ${(ms * 1000).toFixed(1)} µs`;
      statusEl.textContent = `Status: Ready`;
      statusEl.className = "dmn-pg-pill ok";
      renderOutputs(outputs);
    } catch (err) {
      statusEl.textContent = `Status: Error`;
      statusEl.className = "dmn-pg-pill err";
      outputJsonEl.textContent = `Error: ${err.message}`;
    }
  }

  async function loadWasmBytes(bytes, meta = {}) {
    statusEl.textContent = "Status: Instantiating WASM...";
    statusEl.className = "dmn-pg-pill";
    engine = await loadDmnWasm(bytes);
    schema = engine.schema();
    sizeEl.textContent = `Size: ${(bytes.byteLength / 1024).toFixed(1)} KB (${bytes.byteLength.toLocaleString()} B)`;
    const inCount = schema?.inputs?.length ?? 0;
    const decCount = schema?.decisions?.length ?? 0;
    schemaEl.textContent = `Schema: ${inCount} inputs · ${decCount} decisions`;
    nsEl.textContent = schema?.model?.namespace || "";
    descEl.textContent =
      meta.description ||
      `Loaded custom WebAssembly module (${schema?.model?.name || meta.title || "custom.wasm"}).`;
    benchEl.textContent = "1,000x: —";
    btnEvalEl.disabled = false;
    btnBenchEl.disabled = false;
    btnBench1mEl.disabled = false;

    presetBarEl.innerHTML = "";
    const presets = meta.presets || [];
    if (presets.length) {
      const label = document.createElement("span");
      label.style.fontSize = "0.82rem";
      label.style.color = "var(--pg-muted)";
      label.textContent = "Presets:";
      presetBarEl.appendChild(label);
      presets.forEach((p, idx) => {
        const b = document.createElement("button");
        b.type = "button";
        b.className = "dmn-pg-btn";
        b.textContent = p.name;
        b.dataset.testid = `preset-${idx}`;
        b.addEventListener("click", () => {
          setPayload(p.inputs);
          evaluateNow();
        });
        presetBarEl.appendChild(b);
      });
      setPayload(presets[0].inputs);
    } else {
      setPayload(buildDefaultPayload(schema));
    }
    evaluateNow();
    activeModelMeta = meta || {};
    updateArtifactsPanel(activeModelMeta);
  }

  function setDownloadLink(el, fileName, labelText) {
    if (labelText) el.textContent = labelText;
    if (fileName) {
      el.href = new URL(`./${fileName}`, import.meta.url).href;
      el.download = fileName;
      el.removeAttribute("aria-disabled");
    } else {
      el.removeAttribute("href");
      el.setAttribute("aria-disabled", "true");
    }
  }

  function sourceFilesForTab() {
    if (sourceTab === "decision") {
      if (Array.isArray(activeModelMeta?.decisionFiles) && activeModelMeta.decisionFiles.length) {
        return activeModelMeta.decisionFiles;
      }
      return activeModelMeta?.decisionFile ? [activeModelMeta.decisionFile] : [];
    }
    if (sourceTab === "dmn") {
      if (Array.isArray(activeModelMeta?.dmnFiles) && activeModelMeta.dmnFiles.length) {
        return activeModelMeta.dmnFiles;
      }
      return activeModelMeta?.dmnFile ? [activeModelMeta.dmnFile] : [];
    }
    return [];
  }

  async function renderSourceView() {
    srcTabDecisionEl.classList.toggle("active", sourceTab === "decision");
    srcTabDmnEl.classList.toggle("active", sourceTab === "dmn");
    srcTabSchemaEl.classList.toggle("active", sourceTab === "schema");

    if (sourceTab === "schema") {
      srcFileSelectEl.hidden = true;
      sourceViewerEl.textContent = schema
        ? JSON.stringify(schema, null, 2)
        : "No schema loaded.";
      return;
    }

    const files = sourceFilesForTab();
    if (!files.length) {
      srcFileSelectEl.hidden = true;
      sourceViewerEl.textContent =
        "Source files (.decision / .dmn) are bundled for the showcase models. For custom .wasm uploads, view the embedded Schema JSON tab.";
      return;
    }

    if (files.length > 1) {
      srcFileSelectEl.hidden = false;
      if (!activeSourceFile || !files.includes(activeSourceFile)) {
        activeSourceFile = files[0];
      }
      srcFileSelectEl.innerHTML = "";
      for (const f of files) {
        const opt = document.createElement("option");
        opt.value = f;
        opt.textContent = f.split("/").pop();
        opt.selected = f === activeSourceFile;
        srcFileSelectEl.appendChild(opt);
      }
    } else {
      srcFileSelectEl.hidden = true;
      activeSourceFile = files[0];
    }

    const fileName = activeSourceFile;
    if (sourceCache.has(fileName)) {
      sourceViewerEl.textContent = sourceCache.get(fileName);
      return;
    }

    sourceViewerEl.textContent = `Loading ${fileName}...`;
    try {
      const res = await fetch(new URL(`./${fileName}`, import.meta.url));
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const text = await res.text();
      sourceCache.set(fileName, text);
      if (activeSourceFile === fileName) {
        sourceViewerEl.textContent = text;
      }
    } catch (err) {
      sourceViewerEl.textContent = `Could not load ${fileName}: ${err?.message ?? err}`;
    }
  }

  function updateArtifactsPanel(meta) {
    const decCount = Array.isArray(meta?.decisionFiles) ? meta.decisionFiles.length : 1;
    const dmnCount = Array.isArray(meta?.dmnFiles) ? meta.dmnFiles.length : 1;
    setDownloadLink(
      dlDecisionEl,
      meta?.decisionFile,
      decCount > 1 ? `\u2B07 .decision (ZIP · ${decCount} files)` : "\u2B07 .decision"
    );
    setDownloadLink(
      dlDmnEl,
      meta?.dmnFile,
      dmnCount > 1 ? `\u2B07 .dmn (ZIP · ${dmnCount} files)` : "\u2B07 .dmn"
    );
    setDownloadLink(dlDmnirEl, meta?.dmnirFile, "\u2B07 .dmnir");
    setDownloadLink(dlWasmEl, meta?.wasmFile, "\u2B07 .wasm");
    activeSourceFile = null;
    if (!meta?.decisionFile && sourceTab !== "schema") {
      sourceTab = "schema";
    }
    renderSourceView();
  }

  const anchorEl = document.createComment("dmn-pg-anchor");

  function setMaximized(next) {
    if (next) {
      if (pgEl.parentNode === rootEl) {
        rootEl.insertBefore(anchorEl, pgEl);
      }
      document.body.appendChild(pgEl);
      pgEl.classList.add("maximized");
      document.body.classList.add("dmn-pg-maximized");
      document.body.style.overflow = "hidden";
      btnMaximizeEl.classList.add("primary");
      btnMaximizeEl.innerHTML = "&#x2715; Exit Full Screen";
      btnMaximizeEl.title = "Switch back to normal view (Esc)";
    } else {
      pgEl.classList.remove("maximized");
      document.body.classList.remove("dmn-pg-maximized");
      document.body.style.overflow = "";
      if (anchorEl.parentNode === rootEl) {
        rootEl.insertBefore(pgEl, anchorEl);
        anchorEl.remove();
      } else if (pgEl.parentNode !== rootEl) {
        rootEl.appendChild(pgEl);
      }
      btnMaximizeEl.classList.remove("primary");
      btnMaximizeEl.innerHTML = "&#x26F6; Maximize";
      btnMaximizeEl.title = "Expand playground to full screen (Esc to restore)";
    }
  }

  btnMaximizeEl.addEventListener("click", () => {
    setMaximized(!pgEl.classList.contains("maximized"));
  });

  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && pgEl.classList.contains("maximized")) {
      setMaximized(false);
    }
  });

  srcTabDecisionEl.addEventListener("click", () => {
    sourceTab = "decision";
    activeSourceFile = null;
    renderSourceView();
  });
  srcTabDmnEl.addEventListener("click", () => {
    sourceTab = "dmn";
    activeSourceFile = null;
    renderSourceView();
  });
  srcTabSchemaEl.addEventListener("click", () => {
    sourceTab = "schema";
    activeSourceFile = null;
    renderSourceView();
  });
  srcFileSelectEl.addEventListener("change", () => {
    activeSourceFile = srcFileSelectEl.value;
    renderSourceView();
  });
  btnCopySourceEl.addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText(sourceViewerEl.textContent || "");
      const prev = btnCopySourceEl.textContent;
      btnCopySourceEl.textContent = "Copied!";
      setTimeout(() => {
        btnCopySourceEl.textContent = prev;
      }, 1500);
    } catch {}
  });

  async function selectManifestModel(modelId) {
    const model = manifest.models.find((m) => m.id === modelId);
    if (!model) return;
    activeModelId = modelId;
    for (const btn of switcherEl.querySelectorAll("button[data-model-id]")) {
      btn.classList.toggle("active", btn.dataset.modelId === modelId);
    }
    const wasmUrl = new URL(`./${model.wasmFile}`, import.meta.url);
    const res = await fetch(wasmUrl);
    if (!res.ok) throw new Error(`Failed to fetch ${model.wasmFile} (${res.status})`);
    await loadWasmBytes(await res.arrayBuffer(), model);
  }

  btnEvalEl.addEventListener("click", evaluateNow);
  btnBenchEl.addEventListener("click", () => {
    if (!engine) return;
    const payload = getPayload();
    for (let i = 0; i < 50; i++) engine.evaluate(payload);
    const t0 = performance.now();
    for (let i = 0; i < 1000; i++) engine.evaluate(payload);
    const ms = Math.max(performance.now() - t0, 0.001);
    const ops = Math.round(1000 / (ms / 1000));
    const avgUs = (ms * 1000) / 1000;
    benchEl.textContent = `1,000x: ${ms.toFixed(2)} ms (${ops.toLocaleString()} evals/s · ${avgUs.toFixed(1)} µs/eval)`;
  });

  btnBench1mEl.addEventListener("click", async () => {
    if (!engine) return;
    if (bench1mRunning) {
      bench1mCancelled = true;
      return;
    }
    bench1mRunning = true;
    bench1mCancelled = false;
    btnBenchEl.disabled = true;
    btnEvalEl.disabled = true;
    btnBench1mEl.textContent = "Stop 1,000,000 Benchmark";

    const total = 1_000_000;
    const chunk = 10_000;
    const payload = getPayload();
    for (let i = 0; i < 50; i++) engine.evaluate(payload);

    let done = 0;
    let computeMs = 0;
    while (done < total && !bench1mCancelled) {
      const batch = Math.min(chunk, total - done);
      const t0 = performance.now();
      for (let i = 0; i < batch; i++) engine.evaluate(payload);
      computeMs += performance.now() - t0;
      done += batch;
      const opsSoFar = Math.round(done / Math.max(computeMs / 1000, 0.0001));
      benchEl.textContent = `1,000,000x: ${done.toLocaleString()} / 1,000,000 (${opsSoFar.toLocaleString()} evals/s)...`;
      await new Promise((r) => setTimeout(r, 0));
    }

    const ms = Math.max(computeMs, 0.001);
    const ops = Math.round(done / (ms / 1000));
    const avgUs = (ms * 1000) / Math.max(done, 1);
    benchEl.textContent = bench1mCancelled
      ? `Stopped at ${done.toLocaleString()}: ${(ms / 1000).toFixed(2)} s (${ops.toLocaleString()} evals/s · ${avgUs.toFixed(1)} µs/eval)`
      : `1,000,000x: ${(ms / 1000).toFixed(2)} s (${ops.toLocaleString()} evals/s · ${avgUs.toFixed(1)} µs/eval)`;

    bench1mRunning = false;
    btnBench1mEl.textContent = "Run 1,000,000 Benchmark";
    btnBenchEl.disabled = false;
    btnEvalEl.disabled = false;
  });

  tabFormEl.addEventListener("click", () => {
    mode = "form";
    tabFormEl.classList.add("active");
    tabJsonEl.classList.remove("active");
    formEl.hidden = false;
    jsonEl.hidden = true;
    try {
      const parsed = JSON.parse(jsonEl.value);
      formEl.innerHTML = "";
      renderFields(formEl, schema?.inputs || [], parsed, "");
    } catch {}
  });
  tabJsonEl.addEventListener("click", () => {
    mode = "json";
    tabJsonEl.classList.add("active");
    tabFormEl.classList.remove("active");
    jsonEl.value = JSON.stringify(readFormPayload(), null, 2);
    formEl.hidden = true;
    jsonEl.hidden = false;
  });

  async function handleCustomFile(file) {
    if (!file) return;
    activeModelId = null;
    for (const btn of switcherEl.querySelectorAll("button[data-model-id]")) {
      btn.classList.remove("active");
    }
    await loadWasmBytes(await file.arrayBuffer(), { title: file.name });
  }

  fileEl.addEventListener("change", (e) => handleCustomFile(e.target.files?.[0]));
  dropEl.addEventListener("dragover", (e) => {
    e.preventDefault();
    dropEl.classList.add("dragover");
  });
  dropEl.addEventListener("dragleave", () => dropEl.classList.remove("dragover"));
  dropEl.addEventListener("drop", (e) => {
    e.preventDefault();
    dropEl.classList.remove("dragover");
    handleCustomFile(e.dataTransfer?.files?.[0]);
  });

  try {
    const manifestUrl = options.manifestUrl || new URL("./manifest.json", import.meta.url);
    const res = await fetch(manifestUrl);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    manifest = await res.json();
    for (const m of manifest.models || []) {
      const b = document.createElement("button");
      b.type = "button";
      b.className = "dmn-pg-btn";
      b.dataset.modelId = m.id;
      b.dataset.testid = `model-${m.id}`;
      b.textContent = `${m.tier}: ${m.title}`;
      b.addEventListener("click", () => selectManifestModel(m.id));
      switcherEl.appendChild(b);
    }
    if (manifest.models?.length) {
      await selectManifestModel(options.initialModelId || manifest.models[0].id);
    }
  } catch (err) {
    statusEl.textContent = "Status: Load a .wasm file (HTTP fetch unavailable)";
    descEl.textContent =
      "Serve this directory over HTTP to auto-load Small/Medium/Big benchmark models, or use 'Load custom .wasm' above.";
  }

  return { selectManifestModel, evaluateNow };
}
