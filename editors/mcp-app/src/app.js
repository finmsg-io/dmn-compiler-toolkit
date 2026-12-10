import {
  App,
  applyDocumentTheme,
  applyHostStyleVariables,
} from "@modelcontextprotocol/ext-apps";

const $ = (id) => document.getElementById(id);

const app = new App({ name: "dmn-workbench", version: "1.5.0" }, {});

let currentPath = "";
let currentDrg = null;
let lastEval = null;
let selectedNodeId = null;

function setStatus(text, kind = "") {
  const el = $("statusPill");
  el.textContent = text;
  el.className = kind ? `pill ${kind}` : "pill";
}

function parseToolPayload(res) {
  if (!res) return null;
  if (res.structuredContent) return res.structuredContent;
  const text = res.content?.find((c) => c.type === "text")?.text;
  if (text) {
    try {
      return JSON.parse(text);
    } catch {
      return { text };
    }
  }
  return null;
}

function showTab(name) {
  for (const [tabId, panelId, key] of [
    ["tabDrg", "panelDrg", "drg"],
    ["tabEval", "panelEval", "eval"],
    ["tabCheck", "panelCheck", "check"],
    ["tabConvert", "panelConvert", "convert"],
  ]) {
    $(tabId).classList.toggle("active", key === name);
    $(panelId).hidden = key !== name;
  }
}

function renderDrgSvg(drg) {
  const wrap = $("drgWrap");
  if (!drg || !drg.ok || !Array.isArray(drg.nodes)) {
    wrap.innerHTML = `<div style="padding:12px" class="muted">${drg?.error || "No DRG data available."}</div>`;
    return;
  }

  $("drgMeta").textContent = `${drg.modelName || currentPath} · ${drg.nodes.length} nodes · ${(drg.edges || []).length} edges`;
  $("drgMermaid").textContent = drg.mermaid || "";

  const layers = { input: [], bkm: [], decision: [] };
  for (const n of drg.nodes) {
    const k = String(n.kind || "decision").toLowerCase();
    if (k.includes("input")) layers.input.push(n);
    else if (k.includes("bkm")) layers.bkm.push(n);
    else layers.decision.push(n);
  }

  const colOrder = [
    ["Inputs", layers.input, "#0369a1", "#0c4a6e"],
    ["BKMs", layers.bkm, "#7c3aed", "#3b0764"],
    ["Decisions", layers.decision, "#059669", "#064e3b"],
  ].filter(([, list]) => list.length > 0);

  const nodeW = 190;
  const nodeH = 44;
  const gapX = 90;
  const gapY = 18;
  const padX = 24;
  const padY = 34;

  const pos = new Map();
  let maxRows = 1;
  colOrder.forEach(([, list], colIdx) => {
    maxRows = Math.max(maxRows, list.length);
    list.forEach((n, rowIdx) => {
      const x = padX + colIdx * (nodeW + gapX);
      const y = padY + rowIdx * (nodeH + gapY);
      pos.set(n.id, { x, y, n });
    });
  });

  const width = Math.max(520, padX * 2 + colOrder.length * nodeW + Math.max(0, colOrder.length - 1) * gapX);
  const height = Math.max(220, padY * 2 + maxRows * nodeH + Math.max(0, maxRows - 1) * gapY);

  const svgParts = [
    `<svg class="drg" viewBox="0 0 ${width} ${height}" width="${width}" height="${height}" xmlns="http://www.w3.org/2000/svg">`,
    `<defs><marker id="arr" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M0,1 L9,5 L0,9 z" fill="#64748b"/></marker></defs>`,
  ];

  // Column headers
  colOrder.forEach(([title], colIdx) => {
    const x = padX + colIdx * (nodeW + gapX);
    svgParts.push(`<text x="${x}" y="20" fill="#94a3b8" font-size="11" font-weight="700">${title}</text>`);
  });

  // Edges
  for (const e of drg.edges || []) {
    const from = pos.get(e.from);
    const to = pos.get(e.to);
    if (!from || !to) continue;
    const x1 = from.x + nodeW;
    const y1 = from.y + nodeH / 2;
    const x2 = to.x;
    const y2 = to.y + nodeH / 2;
    const mx = (x1 + x2) / 2;
    const stroke = selectedNodeId && (e.from === selectedNodeId || e.to === selectedNodeId) ? "#38bdf8" : "#64748b";
    svgParts.push(
      `<path d="M ${x1} ${y1} C ${mx} ${y1}, ${mx} ${y2}, ${x2} ${y2}" fill="none" stroke="${stroke}" stroke-width="${stroke === "#38bdf8" ? 2.2 : 1.3}" marker-end="url(#arr)" />`
    );
  }

  // Nodes
  for (const [, list, stroke, fill] of colOrder) {
    for (const n of list) {
      const p = pos.get(n.id);
      const label = (n.name || n.id || "").slice(0, 24);
      const sub = (n.typeRef || n.kind || "").slice(0, 24);
      const sel = n.id === selectedNodeId ? " selected" : "";
      svgParts.push(
        `<g class="node${sel}" data-node-id="${escapeAttr(n.id)}">` +
          `<rect x="${p.x}" y="${p.y}" width="${nodeW}" height="${nodeH}" rx="8" fill="${fill}" stroke="${stroke}" />` +
          `<text x="${p.x + 10}" y="${p.y + 18}" fill="#f8fafc" font-size="12" font-weight="600">${escapeXml(label)}</text>` +
          `<text x="${p.x + 10}" y="${p.y + 34}" fill="#cbd5e1" font-size="10.5">${escapeXml(sub)}</text>` +
          `</g>`
      );
    }
  }

  svgParts.push("</svg>");
  wrap.innerHTML = svgParts.join("");

  for (const g of wrap.querySelectorAll("g.node")) {
    g.addEventListener("click", () => {
      selectedNodeId = g.dataset.nodeId;
      const node = drg.nodes.find((x) => x.id === selectedNodeId);
      const incoming = (drg.edges || []).filter((e) => e.to === selectedNodeId).map((e) => e.from);
      const outgoing = (drg.edges || []).filter((e) => e.from === selectedNodeId).map((e) => e.to);
      $("nodeInfo").textContent = node
        ? `Selected: ${node.name} (${node.kind}, type: ${node.typeRef || "any"}) · depends on [${incoming.join(", ") || "none"}] · used by [${outgoing.join(", ") || "none"}]`
        : "";
      renderDrgSvg(drg);
    });
  }
}

function escapeXml(s) {
  return String(s).replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
}
function escapeAttr(s) {
  return escapeXml(s).replaceAll('"', "&quot;");
}

function populateModelSelect(models, selected) {
  const sel = $("modelSelect");
  sel.innerHTML = "";
  for (const m of models || []) {
    const opt = document.createElement("option");
    opt.value = m.path;
    opt.textContent = m.path;
    if (m.path === selected) opt.selected = true;
    sel.appendChild(opt);
  }
  if (selected) currentPath = selected;
  else if (models?.length) currentPath = models[0].path;
}

function seedInputTemplate(drg) {
  if (!drg?.nodes) return;
  const obj = {};
  for (const n of drg.nodes) {
    if (String(n.kind || "").toLowerCase().includes("input")) {
      const t = String(n.typeRef || "").toLowerCase();
      if (t.includes("number")) obj[n.name] = 0;
      else if (t.includes("boolean")) obj[n.name] = false;
      else obj[n.name] = "";
    }
  }
  $("evalInputs").value = JSON.stringify(obj, null, 2);
}

async function loadModel(modelPath) {
  if (!modelPath) return;
  currentPath = modelPath;
  selectedNodeId = null;
  setStatus("Loading model...");
  try {
    const drgRes = await app.callServerTool({
      name: "dmn_drg_graph",
      arguments: { path: modelPath },
    });
    currentDrg = parseToolPayload(drgRes);
    renderDrgSvg(currentDrg);
    seedInputTemplate(currentDrg);
    setStatus("Ready", "ok");
  } catch (err) {
    setStatus("Error", "err");
    $("drgMeta").textContent = err.message || String(err);
  }
}

async function refreshModels() {
  setStatus("Listing models...");
  try {
    const res = await app.callServerTool({ name: "dmn_list_models", arguments: {} });
    const data = parseToolPayload(res);
    populateModelSelect(data?.models || [], currentPath || data?.models?.[0]?.path);
    if (currentPath) await loadModel(currentPath);
    else setStatus("No models found");
  } catch (err) {
    setStatus("Error", "err");
  }
}

async function runEvaluate() {
  if (!currentPath) return;
  setStatus("Evaluating...");
  try {
    const inputs = JSON.parse($("evalInputs").value || "{}");
    const res = await app.callServerTool({
      name: "dmn_evaluate",
      arguments: { path: currentPath, inputs },
    });
    const data = parseToolPayload(res);
    lastEval = data;
    $("evalOut").textContent = JSON.stringify(data, null, 2);
    const tbody = $("evalTable").querySelector("tbody");
    tbody.innerHTML = "";
    for (const [k, v] of Object.entries(data?.results || {})) {
      const tr = document.createElement("tr");
      tr.innerHTML = `<td>${escapeXml(k)}</td><td><code>${escapeXml(JSON.stringify(v))}</code></td>`;
      tbody.appendChild(tr);
    }
    setStatus(data?.ok ? "Evaluated" : "Eval error", data?.ok ? "ok" : "err");
  } catch (err) {
    $("evalOut").textContent = `Error: ${err.message || err}`;
    setStatus("Error", "err");
  }
}

async function runCheck() {
  if (!currentPath) return;
  setStatus("Checking...");
  const res = await app.callServerTool({ name: "dmn_check", arguments: { path: currentPath } });
  const data = parseToolPayload(res);
  $("checkSummary").textContent = data?.ok
    ? `Valid (${data.modelCount} model(s), 0 diagnostics)`
    : `Diagnostics: ${(data?.diagnostics || []).length}`;
  $("checkOut").textContent = JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Valid" : "Diagnostics", data?.ok ? "ok" : "err");
}

async function runTests() {
  if (!currentPath) return;
  setStatus("Running tests...");
  const res = await app.callServerTool({ name: "dmn_test", arguments: { path: currentPath } });
  const data = parseToolPayload(res);
  $("checkSummary").textContent = data?.ok
    ? `Tests passed (${data.passed}/${data.total})`
    : `Test status: ${data?.error || `${data?.passed ?? 0}/${data?.total ?? 0}`}`;
  $("checkOut").textContent = JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Tests passed" : "Test issue", data?.ok ? "ok" : "err");
}

async function runConvert() {
  if (!currentPath) return;
  setStatus("Converting...");
  const res = await app.callServerTool({
    name: "dmn_convert_to_decision",
    arguments: { path: currentPath },
  });
  const data = parseToolPayload(res);
  $("convertOut").textContent = data?.dsl || JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Converted" : "Convert error", data?.ok ? "ok" : "err");
}

function applyWorkbenchPayload(data) {
  if (!data) return;
  if (Array.isArray(data.models)) {
    populateModelSelect(data.models, data.selectedPath || data.models[0]?.path);
  }
  if (data.drg) {
    currentDrg = data.drg;
    renderDrgSvg(currentDrg);
    seedInputTemplate(currentDrg);
  }
  setStatus("Ready", "ok");
}

// Register handlers BEFORE connect()
app.ontoolinput = ({ arguments: args }) => {
  if (args?.path) currentPath = args.path;
  setStatus("Loading workbench...");
};
app.ontoolresult = (result) => {
  applyWorkbenchPayload(parseToolPayload(result));
};
app.onhostcontextchanged = (ctx) => {
  if (ctx?.theme) applyDocumentTheme(ctx.theme);
  if (ctx?.styles?.variables) applyHostStyleVariables(ctx.styles.variables);
};

$("tabDrg").addEventListener("click", () => showTab("drg"));
$("tabEval").addEventListener("click", () => showTab("eval"));
$("tabCheck").addEventListener("click", () => showTab("check"));
$("tabConvert").addEventListener("click", () => showTab("convert"));
$("btnToggleMermaid").addEventListener("click", () => {
  const pre = $("drgMermaid");
  pre.hidden = !pre.hidden;
  $("btnToggleMermaid").textContent = pre.hidden ? "Show Mermaid" : "Hide Mermaid";
});
$("modelSelect").addEventListener("change", (e) => loadModel(e.target.value));
$("btnRefresh").addEventListener("click", refreshModels);
$("btnRunEval").addEventListener("click", runEvaluate);
$("btnRunCheck").addEventListener("click", runCheck);
$("btnRunTests").addEventListener("click", runTests);
$("btnConvert").addEventListener("click", runConvert);
$("btnAttach").addEventListener("click", async () => {
  const summary = {
    model: currentPath,
    nodes: currentDrg?.nodes?.length ?? 0,
    edges: currentDrg?.edges?.length ?? 0,
    lastEvaluation: lastEval?.results || null,
  };
  await app.updateModelContext({
    content: [
      {
        type: "text",
        text: `DMN Workbench context for ${currentPath}:\n${JSON.stringify(summary, null, 2)}`,
        _meta: { "com.google.antigravity/ui": { label: `DMN: ${currentPath}` } },
      },
    ],
  });
  setStatus("Attached to chat", "ok");
});

async function main() {
  await app.connect();
  const ctx = app.getHostContext();
  if (ctx?.theme) applyDocumentTheme(ctx.theme);
  if (ctx?.styles?.variables) applyHostStyleVariables(ctx.styles.variables);
  const caps = app.getHostCapabilities();
  if (caps?.updateModelContext) {
    $("btnAttach").hidden = false;
  }
  if (!currentDrg) {
    await refreshModels();
  }
}

main().catch((err) => {
  setStatus("Connect failed", "err");
  $("drgMeta").textContent = err?.message || String(err);
});
