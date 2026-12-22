import {
  App,
  applyDocumentTheme,
  applyHostStyleVariables,
} from "@modelcontextprotocol/ext-apps";

const $ = (id) => document.getElementById(id);

const app = new App({ name: "dmn-workbench", version: "1.7.0" }, {});

let currentPath = "";
let activeTab = "eval";
let currentDrg = null;
let lastEval = null;
let lastCheck = null;
let lastDiff = null;
let lastConvert = null;
let selectedNodeId = null;
let currentDslSource = "";
let drgZoom = 1;
let lastSvgWidth = 520;

function isDecisionFile(path) {
  return typeof path === "string" && path.toLowerCase().endsWith(".decision");
}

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
  activeTab = name;
  for (const [tabId, panelId, key] of [
    ["tabEval", "panelEval", "eval"],
    ["tabCheck", "panelCheck", "check"],
    ["tabDiff", "panelDiff", "diff"],
    ["tabConvert", "panelConvert", "convert"],
    ["tabPreview", "panelPreview", "preview"],
    ["tabImportKql", "panelImportKql", "importKql"],
  ]) {
    $(tabId).classList.toggle("active", key === name);
    $(panelId).hidden = key !== name;
  }
}

function syncModelCapabilities() {
  const isDsl = isDecisionFile(currentPath);
  $("btnRunTests").disabled = !isDsl;
  $("btnFormat").disabled = !isDsl;
  const notice = $("checkNotice");
  if (currentPath && !isDsl) {
    notice.textContent =
      "Inline tests and .decision formatting apply only to .decision DSL files. Use the Convert & Export tab to convert this .dmn model first.";
    notice.hidden = false;
  } else {
    notice.hidden = true;
  }
  if (currentPath && !isDsl) {
    $("convertOutPath").value = currentPath.replace(/\.(dmn|xml|dmnir)$/i, ".decision");
  } else {
    $("convertOutPath").value = "";
  }
}

function applyDrgZoom() {
  const svg = $("drgWrap").querySelector("svg.drg");
  if (svg) {
    svg.style.transform = `scale(${drgZoom})`;
  }
  $("zoomLabel").textContent = `${Math.round(drgZoom * 100)}%`;
}

function fitDrgToWidth() {
  const wrap = $("drgWrap");
  if (!wrap || !lastSvgWidth) return;
  const avail = Math.max(200, wrap.clientWidth - 16);
  drgZoom = Math.min(1.5, Math.max(0.4, avail / lastSvgWidth));
  applyDrgZoom();
}

function isInputKind(kind) {
  const k = String(kind || "").toLowerCase();
  return k === "input" || k === "imported_input";
}

function isImportedKind(kind) {
  return String(kind || "").toLowerCase().startsWith("imported_");
}

function baseDmnKind(kind) {
  switch (String(kind || "").toLowerCase()) {
    case "input":
    case "imported_input":
      return "input";
    case "bkm":
    case "imported_bkm":
      return "bkm";
    case "decision_service":
    case "imported_decision_service":
      return "decision_service";
    case "knowledge_source":
      return "knowledge_source";
    case "decision":
    case "imported_decision":
    default:
      return "decision";
  }
}

function computeLayeredLayout(drg) {
  const nodes = drg.nodes || [];
  const edges = drg.edges || [];
  const nodeMap = new Map();
  const incoming = new Map();
  for (const n of nodes) {
    nodeMap.set(n.id, n);
    incoming.set(n.id, []);
  }
  for (const e of edges) {
    incoming.get(e.to)?.push(e.from);
  }

  const depth = new Map();
  const visiting = new Set();
  const getDepth = (id) => {
    if (depth.has(id)) return depth.get(id);
    const n = nodeMap.get(id);
    if (n && isInputKind(n.kind)) {
      depth.set(id, 0);
      return 0;
    }
    if (visiting.has(id)) return 1;
    visiting.add(id);
    const preds = incoming.get(id) || [];
    const d = preds.length > 0 ? Math.max(1, Math.max(...preds.map(getDepth)) + 1) : 1;
    visiting.delete(id);
    depth.set(id, d);
    return d;
  };
  for (const n of nodes) getDepth(n.id);

  const allDepths = Array.from(depth.values());
  const minDepth = allDepths.length > 0 ? Math.min(...allDepths) : 0;
  const maxDepth = allDepths.length > 0 ? Math.max(...allDepths) : 0;
  const rowCount = Math.max(1, maxDepth - minDepth + 1);

  const rows = new Map();
  for (const n of nodes) {
    const d = depth.get(n.id) ?? minDepth;
    const rowIdx = maxDepth - d; // DMN bottom-to-top: top decisions in row 0, Input Data at bottom
    if (!rows.has(rowIdx)) rows.set(rowIdx, []);
    rows.get(rowIdx).push(n);
  }

  const nodeW = 210;
  const nodeH = 58;
  const gapX = 36;
  const gapY = 68;
  const padX = 32;
  const padY = 32;

  let maxRowCols = 1;
  for (const list of rows.values()) maxRowCols = Math.max(maxRowCols, list.length);
  const totalWidth = Math.max(520, padX * 2 + maxRowCols * nodeW + (maxRowCols - 1) * gapX);
  const totalHeight = padY * 2 + rowCount * nodeH + (rowCount - 1) * gapY;

  const placed = [];
  for (let r = 0; r < rowCount; r++) {
    const list = rows.get(r) || [];
    const rowWidth = list.length * nodeW + Math.max(0, list.length - 1) * gapX;
    const startX = (totalWidth - rowWidth) / 2;
    const y = padY + r * (nodeH + gapY);
    list.forEach((node, idx) => {
      placed.push({ node, x: startX + idx * (nodeW + gapX), y, w: nodeW, h: nodeH, layer: maxDepth - r });
    });
  }
  return { nodes: placed, width: totalWidth, height: totalHeight };
}

function renderDmnShapeSvg(ln) {
  const { x, y, w, h, node } = ln;
  switch (baseDmnKind(node.kind)) {
    case "input": {
      const r = h / 2;
      return `<rect class="dmn-shape" x="${x}" y="${y}" width="${w}" height="${h}" rx="${r}" ry="${r}" />`;
    }
    case "bkm": {
      const c = 14;
      const pts = [
        `${x + c},${y}`,
        `${x + w},${y}`,
        `${x + w},${y + h - c}`,
        `${x + w - c},${y + h}`,
        `${x},${y + h}`,
        `${x},${y + c}`,
      ].join(" ");
      return `<polygon class="dmn-shape" points="${pts}" />`;
    }
    case "decision_service": {
      const midY = y + h / 2;
      return (
        `<rect class="dmn-shape" x="${x}" y="${y}" width="${w}" height="${h}" rx="12" ry="12" />` +
        `<line class="dmn-divider" x1="${x}" y1="${midY}" x2="${x + w}" y2="${midY}" />`
      );
    }
    case "knowledge_source": {
      const waveY = y + h - 6;
      const d = `M ${x} ${y} L ${x + w} ${y} L ${x + w} ${waveY} C ${x + w * 0.75} ${y + h + 6}, ${x + w * 0.25} ${y + h - 14}, ${x} ${waveY} Z`;
      return `<path class="dmn-shape" d="${d}" />`;
    }
    case "decision":
    default: {
      const ix = x + 8;
      const iy = y + 8;
      return (
        `<rect class="dmn-shape" x="${x}" y="${y}" width="${w}" height="${h}" rx="2" ry="2" />` +
        `<g class="dmn-icon" transform="translate(${ix}, ${iy})">` +
        `<rect x="0" y="0" width="12" height="10" rx="1" />` +
        `<line x1="0" y1="3.5" x2="12" y2="3.5" />` +
        `<line x1="4.5" y1="3.5" x2="4.5" y2="10" />` +
        `</g>`
      );
    }
  }
}

function renderDrgSvg(drg) {
  const wrap = $("drgWrap");
  if (!drg || !drg.ok || !Array.isArray(drg.nodes)) {
    wrap.innerHTML = `<div style="padding:12px" class="muted">${escapeXml(drg?.error || "No DRG data available.")}</div>`;
    return;
  }

  $("drgMeta").textContent = `${drg.modelName || currentPath} · ${drg.nodes.length} nodes · ${(drg.edges || []).length} edges`;
  $("drgMermaid").textContent = drg.mermaid || "";

  const layout = computeLayeredLayout(drg);
  lastSvgWidth = layout.width;
  const posById = new Map();
  for (const ln of layout.nodes) posById.set(ln.node.id, ln);

  const evalResults = lastEval?.ok ? lastEval.results || {} : null;

  const edgesSvg = (drg.edges || [])
    .map((e) => {
      const from = posById.get(e.from);
      const to = posById.get(e.to);
      if (!from || !to) return "";
      const x1 = from.x + from.w / 2;
      const y1 = from.y;
      const x2 = to.x + to.w / 2;
      const y2 = to.y + to.h;
      const midY = (y1 + y2) / 2;
      const isKnowledge = e.kind === "knowledge";
      const isAuthority = e.kind === "authority";
      const dash = isKnowledge || isAuthority ? 'stroke-dasharray="6 4"' : "";
      const isSel = selectedNodeId && (e.from === selectedNodeId || e.to === selectedNodeId);
      const cls = `${isKnowledge ? "edge-knowledge" : isAuthority ? "edge-authority" : "edge-info"}${isSel ? " edge-selected" : ""}`;
      const marker = isKnowledge
        ? "url(#arrow-knowledge)"
        : isAuthority
          ? "url(#arrow-authority)"
          : "url(#arrow-info)";
      return `<path class="edge ${cls}" d="M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}" ${dash} marker-end="${marker}" />`;
    })
    .join("\n");

  const nodesSvg = layout.nodes
    .map((ln) => {
      const n = ln.node;
      const base = baseDmnKind(n.kind);
      const importedCls = isImportedKind(n.kind) ? " node-imported" : "";
      const selCls = n.id === selectedNodeId ? " selected" : "";
      const cls = `node-${base}${importedCls}${selCls}`;
      const badge = String(n.kind || base).replace(/_/g, " ");
      const typeLabel = n.typeRef ? `: ${n.typeRef}` : "";
      const title = (n.name || n.id || "").slice(0, 26);
      const sub = (badge + typeLabel).slice(0, 28);
      const shapeSvg = renderDmnShapeSvg(ln);
      let evalBadge = "";
      if (evalResults && Object.prototype.hasOwnProperty.call(evalResults, n.name)) {
        const val = evalResults[n.name];
        const isNull = val === null || val === undefined;
        const bFill = isNull ? "#d97706" : "#16a34a";
        const bTxt = isNull ? "null" : "ok";
        evalBadge =
          `<rect x="${ln.x + ln.w - 34}" y="${ln.y + 5}" width="28" height="14" rx="7" fill="${bFill}" />` +
          `<text x="${ln.x + ln.w - 20}" y="${ln.y + 15}" text-anchor="middle" fill="#fff" font-size="9" font-weight="700">${bTxt}</text>`;
      }
      return (
        `<g class="node ${cls}" data-node-id="${escapeAttr(n.id)}" filter="url(#dmn-shadow)">` +
        shapeSvg +
        `<text class="node-title" x="${ln.x + ln.w / 2}" y="${ln.y + 25}" text-anchor="middle">${escapeXml(title)}</text>` +
        `<text class="node-sub" x="${ln.x + ln.w / 2}" y="${ln.y + 43}" text-anchor="middle">${escapeXml(sub)}</text>` +
        evalBadge +
        `</g>`
      );
    })
    .join("\n");

  wrap.innerHTML =
    `<svg class="drg" viewBox="0 0 ${layout.width} ${layout.height}" width="${layout.width}" height="${layout.height}" xmlns="http://www.w3.org/2000/svg">` +
    `<defs>` +
    `<filter id="dmn-shadow" x="-8%" y="-8%" width="116%" height="124%"><feDropShadow dx="0" dy="1.5" stdDeviation="1.8" flood-color="#000000" flood-opacity="0.14" /></filter>` +
    `<marker id="arrow-info" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M 0 1 L 9 5 L 0 9 z" fill="#2e7d32" /></marker>` +
    `<marker id="arrow-knowledge" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="8" markerHeight="8" orient="auto"><path d="M 1 1 L 9 5 L 1 9" fill="none" stroke="#d97706" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" /></marker>` +
    `<marker id="arrow-authority" viewBox="0 0 10 10" refX="5" refY="5" markerWidth="7" markerHeight="7" orient="auto"><circle cx="5" cy="5" r="3.2" fill="#6b7280" /></marker>` +
    `</defs>` +
    edgesSvg +
    nodesSvg +
    `</svg>`;
  applyDrgZoom();

  for (const g of wrap.querySelectorAll("g.node")) {
    g.addEventListener("click", () => {
      selectedNodeId = g.dataset.nodeId;
      const node = drg.nodes.find((x) => x.id === selectedNodeId);
      const incoming = (drg.edges || []).filter((e) => e.to === selectedNodeId).map((e) => e.from);
      const outgoing = (drg.edges || []).filter((e) => e.from === selectedNodeId).map((e) => e.to);
      const evalPart =
        node && evalResults && Object.prototype.hasOwnProperty.call(evalResults, node.name)
          ? ` · last value: ${JSON.stringify(evalResults[node.name])}`
          : "";
      $("nodeInfo").textContent = node
        ? `Selected: ${node.name} (${node.kind}, type: ${node.typeRef || "any"}) · depends on [${incoming.join(", ") || "none"}] · used by [${outgoing.join(", ") || "none"}]${evalPart}`
        : "";
      highlightCodeForNode(node);
      renderDrgSvg(drg);
    });
  }
}

function renderDecisionCode(text, label) {
  currentDslSource = text || "";
  $("decisionCodeLabel").textContent = label || ".decision source";
  const pane = $("decisionCode");
  if (!currentDslSource) {
    pane.innerHTML = `<div style="padding:10px" class="muted">No .decision source loaded.</div>`;
    return;
  }
  const lines = currentDslSource.split(/\r?\n/);
  pane.innerHTML = lines
    .map(
      (line, idx) =>
        `<div class="code-line" data-line="${idx}"><span class="code-ln">${idx + 1}</span><span class="code-txt">${escapeXml(line || " ")}</span></div>`
    )
    .join("");
  for (const row of pane.querySelectorAll(".code-line")) {
    row.addEventListener("click", () => {
      const lineIdx = Number(row.dataset.line);
      if (!currentDrg?.nodes) return;
      const match = currentDrg.nodes.find((n) => {
        const s = n.range?.start?.line;
        const e = n.range?.end?.line ?? s;
        return typeof s === "number" && lineIdx >= s && lineIdx <= e;
      });
      if (match) {
        selectedNodeId = match.id;
        highlightCodeForNode(match, false);
        renderDrgSvg(currentDrg);
      }
    });
  }
}

function highlightCodeForNode(node, scrollIntoView = true) {
  const pane = $("decisionCode");
  if (!pane) return;
  for (const el of pane.querySelectorAll(".code-line.active")) {
    el.classList.remove("active");
  }
  if (!node || !currentDslSource) return;
  let startLine = node.range?.start?.line;
  let endLine = node.range?.end?.line;
  const lines = currentDslSource.split(/\r?\n/);
  // Fallback if range is missing or out-of-bounds: locate declaration by name
  if (typeof startLine !== "number" || startLine < 0 || startLine >= lines.length) {
    const escaped = String(node.name || "").replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    const rx = new RegExp(`^\\s*(input|decision|bkm|service)\\s+("?)${escaped}\\2\\b`);
    const found = lines.findIndex((l) => rx.test(l));
    if (found >= 0) {
      startLine = found;
      endLine = found;
    }
  }
  if (typeof startLine !== "number" || startLine < 0) return;
  if (typeof endLine !== "number" || endLine < startLine) endLine = startLine;
  let firstEl = null;
  for (let i = startLine; i <= Math.min(endLine, lines.length - 1); i++) {
    const row = pane.querySelector(`.code-line[data-line="${i}"]`);
    if (row) {
      row.classList.add("active");
      if (!firstEl) firstEl = row;
    }
  }
  if (firstEl && scrollIntoView && !$("decisionCodeWrap").hidden) {
    firstEl.scrollIntoView({ behavior: "smooth", block: "center" });
  }
}

async function loadDecisionSource(modelPath, drg) {
  if (drg?.dslSource) {
    renderDecisionCode(drg.dslSource, isDecisionFile(modelPath) ? modelPath : `${modelPath} (as .decision)`);
    return;
  }
  try {
    if (isDecisionFile(modelPath)) {
      const res = await app.callServerTool({ name: "dmn_format", arguments: { path: modelPath } });
      const data = parseToolPayload(res);
      renderDecisionCode(data?.formatted || "", modelPath);
    } else {
      const res = await app.callServerTool({ name: "dmn_convert_to_decision", arguments: { path: modelPath } });
      const data = parseToolPayload(res);
      renderDecisionCode(data?.dsl || "", `${modelPath} (converted to .decision)`);
    }
  } catch {
    renderDecisionCode("", ".decision source unavailable");
  }
}

function escapeXml(s) {
  return String(s).replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
}
function escapeAttr(s) {
  return escapeXml(s).replaceAll('"', "&quot;");
}

function populateSelect(sel, models, selected) {
  sel.innerHTML = "";
  for (const m of models || []) {
    const opt = document.createElement("option");
    opt.value = m.path;
    opt.textContent = m.path;
    if (m.path === selected) opt.selected = true;
    sel.appendChild(opt);
  }
}

function populateModelSelect(models, selected) {
  populateSelect($("modelSelect"), models, selected);
  populateSelect($("diffBaseline"), models, selected);
  populateSelect($("diffCandidate"), models, selected);
  if (selected) currentPath = selected;
  else if (models?.length) currentPath = models[0].path;
  syncModelCapabilities();
}

function seedInputTemplate(drg) {
  if (!drg?.nodes) return;
  const obj = {};
  for (const n of drg.nodes) {
    if (String(n.kind || "").toLowerCase().includes("input")) {
      const t = String(n.typeRef || "").toLowerCase();
      if (t === "number") obj[n.name] = 100;
      else if (t === "boolean") obj[n.name] = false;
      else if (t === "date") obj[n.name] = "2026-01-01";
      else if (t === "string") obj[n.name] = "STANDARD";
      else obj[n.name] = {};
    }
  }
  $("evalInputs").value = JSON.stringify(obj, null, 2);
}

async function loadModel(modelPath) {
  if (!modelPath) return;
  currentPath = modelPath;
  selectedNodeId = null;
  lastEval = null;
  lastCheck = null;
  lastConvert = null;
  syncModelCapabilities();
  setStatus("Loading model...");
  try {
    const drgRes = await app.callServerTool({
      name: "dmn_drg_graph",
      arguments: { path: modelPath },
    });
    currentDrg = parseToolPayload(drgRes);
    renderDrgSvg(currentDrg);
    seedInputTemplate(currentDrg);
    await loadDecisionSource(modelPath, currentDrg);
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
      arguments: { path: currentPath, inputs, trace: true },
    });
    const data = parseToolPayload(res);
    lastEval = data;
    $("evalOut").textContent = JSON.stringify(data, null, 2);
    const tbody = $("evalTable").querySelector("tbody");
    tbody.innerHTML = "";
    if (!data?.ok) {
      tbody.innerHTML = `<tr><td colspan="2" class="delta-err">${escapeXml(data?.error || "Evaluation failed")}</td></tr>`;
      $("evalTraceSection").hidden = true;
      setStatus("Eval error", "err");
      return;
    }
    for (const [k, v] of Object.entries(data?.results || {})) {
      const tr = document.createElement("tr");
      tr.innerHTML = `<td>${escapeXml(k)}</td><td><code>${escapeXml(JSON.stringify(v))}</code></td>`;
      tbody.appendChild(tr);
    }
    const trace = Array.isArray(data?.trace) ? data.trace : [];
    const traceBody = $("traceTable").querySelector("tbody");
    traceBody.innerHTML = "";
    if (trace.length) {
      $("evalTraceSection").hidden = false;
      for (const t of trace) {
        const tr = document.createElement("tr");
        tr.innerHTML =
          `<td>${escapeXml(t.decision || "")}</td>` +
          `<td><code>${escapeXml(JSON.stringify(t.result))}</code></td>` +
          `<td>${escapeXml(t.hitPolicy || "-")}</td>` +
          `<td>${escapeXml(JSON.stringify(t.matchedRuleIds || []))}</td>` +
          `<td>${escapeXml(JSON.stringify(t.selectedRuleIds || []))}</td>` +
          `<td>${escapeXml((t.evaluatedDependencies || []).join(", "))}</td>`;
        traceBody.appendChild(tr);
      }
    } else {
      $("evalTraceSection").hidden = true;
    }
    if (currentDrg) renderDrgSvg(currentDrg);
    setStatus("Evaluated", "ok");
  } catch (err) {
    $("evalOut").textContent = `Error: ${err.message || err}`;
    $("evalTable").querySelector("tbody").innerHTML =
      `<tr><td colspan="2" class="delta-err">${escapeXml(err.message || String(err))}</td></tr>`;
    $("evalTraceSection").hidden = true;
    setStatus("Error", "err");
  }
}

async function runCheck() {
  if (!currentPath) return;
  setStatus("Checking...");
  const res = await app.callServerTool({ name: "dmn_check", arguments: { path: currentPath } });
  const data = parseToolPayload(res);
  lastCheck = { kind: "check", data };
  $("checkSummary").textContent = data?.ok
    ? `Valid (${data.modelCount ?? 1} model(s), 0 diagnostics)`
    : `Diagnostics: ${(data?.diagnostics || []).length}`;
  $("checkOut").textContent = JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Valid" : "Diagnostics", data?.ok ? "ok" : "err");
}

async function runTests() {
  if (!currentPath) return;
  if (!isDecisionFile(currentPath)) {
    $("checkSummary").textContent = "Inline tests require a .decision file";
    $("checkOut").textContent =
      "Inline test blocks (test \"...\" { ... }) are only supported in .decision DSL files.\nConvert this .dmn XML model in the Convert & Export tab first.";
    setStatus("Unsupported for .dmn", "warn");
    return;
  }
  setStatus("Running tests...");
  const res = await app.callServerTool({ name: "dmn_test", arguments: { path: currentPath } });
  const data = parseToolPayload(res);
  lastCheck = { kind: "test", data };
  $("checkSummary").textContent = data?.ok
    ? `Tests passed (${data.passed}/${data.total})`
    : `Test status: ${data?.error || `${data?.passed ?? 0}/${data?.total ?? 0}`}`;
  $("checkOut").textContent = JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Tests passed" : "Test issue", data?.ok ? "ok" : "err");
}

async function runFormat() {
  if (!currentPath || !isDecisionFile(currentPath)) return;
  setStatus("Formatting...");
  const res = await app.callServerTool({ name: "dmn_format", arguments: { path: currentPath } });
  const data = parseToolPayload(res);
  lastCheck = { kind: "format", data };
  $("checkSummary").textContent = data?.ok ? "Formatted .decision source" : `Format error: ${data?.error || ""}`;
  $("checkOut").textContent = data?.formatted || JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Formatted" : "Format error", data?.ok ? "ok" : "err");
}

async function runSynthesize() {
  if (!currentPath) return;
  setStatus("Synthesizing...");
  const res = await app.callServerTool({
    name: "dmn_synthesize_scenarios",
    arguments: { path: currentPath },
  });
  const data = parseToolPayload(res);
  lastCheck = { kind: "synthesize", data };
  $("checkSummary").textContent = data?.ok
    ? `Synthesized ${data.scenarioCount ?? (data.scenarios?.length || 0)} scenario(s) (${data.reachableRules ?? "?"}/${data.totalRules ?? "?"} rules)`
    : `Synthesis error: ${data?.error || ""}`;
  $("checkOut").textContent = data?.renderedDslTests || JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Synthesized" : "Synth error", data?.ok ? "ok" : "err");
}

async function runDiff() {
  const baselinePath = $("diffBaseline").value;
  const candidatePath = $("diffCandidate").value;
  const datasetPath = $("diffDatasetPath").value.trim();
  const inlineRaw = $("diffDatasetInline").value.trim();
  if (!baselinePath || !candidatePath) return;
  const args = { baselinePath, candidatePath };
  if (datasetPath) {
    args.datasetPath = datasetPath;
  } else if (inlineRaw) {
    try {
      args.dataset = JSON.parse(inlineRaw);
    } catch (err) {
      $("diffSummary").textContent = `Invalid inline dataset JSON: ${err.message}`;
      setStatus("Diff error", "err");
      return;
    }
  } else {
    $("diffSummary").textContent = "Provide either a workspace-relative fixture file path or an inline JSON array of cases.";
    setStatus("Missing fixture", "warn");
    return;
  }

  setStatus("Diffing policies...");
  const res = await app.callServerTool({ name: "dmn_diff_policy", arguments: args });
  const data = parseToolPayload(res);
  lastDiff = data;
  if (!data?.ok) {
    $("diffSummary").textContent = `Diff error: ${data?.error || "Unknown error"}`;
    $("diffTableWrap").hidden = true;
    $("diffOut").hidden = false;
    $("diffOut").textContent = JSON.stringify(data, null, 2);
    setStatus("Diff error", "err");
    return;
  }
  $("diffSummary").textContent =
    `Total: ${data.totalCases ?? 0} · Output changed: ${data.outputChangedCases ?? 0} · Trace-only: ${data.traceOnlyChangedCases ?? 0} · Unchanged: ${data.unchangedCases ?? 0} · Errors: ${data.errorCases ?? 0}`;
  const tbody = $("diffTable").querySelector("tbody");
  tbody.innerHTML = "";
  const cases = data.cases || data.deltas || [];
  if (cases.length) {
    $("diffTableWrap").hidden = false;
    $("diffOut").hidden = true;
    for (const c of cases) {
      const status = String(c.status || c.kind || "UNCHANGED");
      const cls = status.includes("ERROR")
        ? "delta-err"
        : status.includes("CHANGED")
          ? "delta-changed"
          : "delta-ok";
      const tr = document.createElement("tr");
      tr.innerHTML =
        `<td>${escapeXml(c.id || c.caseId || "")}</td>` +
        `<td class="${cls}">${escapeXml(status)}</td>` +
        `<td><code>${escapeXml(JSON.stringify(c.baselineOutputs ?? c.baseline ?? null))}</code></td>` +
        `<td><code>${escapeXml(JSON.stringify(c.candidateOutputs ?? c.candidate ?? null))}</code></td>`;
      tbody.appendChild(tr);
    }
  } else {
    $("diffTableWrap").hidden = true;
    $("diffOut").hidden = false;
    $("diffOut").textContent = JSON.stringify(data, null, 2);
  }
  setStatus("Diff complete", "ok");
}

async function runConvert(saveToDisk = false) {
  if (!currentPath) return;
  setStatus(saveToDisk ? "Saving .decision..." : "Converting...");
  const args = { path: currentPath };
  if (saveToDisk) {
    const outPath = $("convertOutPath").value.trim();
    if (!outPath) {
      $("convertOut").textContent = "Enter a workspace-relative output path (e.g. model.decision) before saving.";
      setStatus("Missing outPath", "warn");
      return;
    }
    args.outPath = outPath;
  }
  const res = await app.callServerTool({ name: "dmn_convert_to_decision", arguments: args });
  const data = parseToolPayload(res);
  lastConvert = { kind: "decision", data };
  $("convertOut").textContent = data?.dsl || JSON.stringify(data, null, 2);
  setStatus(data?.ok ? (saveToDisk ? "Saved .decision" : "Converted") : "Convert error", data?.ok ? "ok" : "err");
}

async function runCompileIr() {
  if (!currentPath) return;
  setStatus("Compiling DMNIR...");
  const res = await app.callServerTool({ name: "dmn_compile_dmnir", arguments: { path: currentPath } });
  const data = parseToolPayload(res);
  lastConvert = { kind: "dmnir", data };
  $("convertOut").textContent = JSON.stringify(data, null, 2);
  setStatus(data?.ok ? "Compiled DMNIR" : "Compile error", data?.ok ? "ok" : "err");
}

async function runExportXml() {
  if (!currentPath) return;
  const dmnVersion = $("exportXmlVersion").value || "1.6";
  setStatus(`Exporting DMN ${dmnVersion}...`);
  const res = await app.callServerTool({
    name: "dmn_export_dmn_xml",
    arguments: { path: currentPath, dmnVersion },
  });
  const data = parseToolPayload(res);
  lastConvert = { kind: "xml", data };
  $("convertOut").textContent = data?.xml || JSON.stringify(data, null, 2);
  setStatus(data?.ok ? `Exported DMN ${dmnVersion}` : "Export error", data?.ok ? "ok" : "err");
}

async function copyText(text, btn) {
  try {
    await navigator.clipboard.writeText(text || "");
    const prev = btn.textContent;
    btn.textContent = "Copied!";
    setTimeout(() => {
      btn.textContent = prev;
    }, 1200);
  } catch {
    setStatus("Clipboard blocked", "warn");
  }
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
    loadDecisionSource(currentPath, currentDrg);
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

$("tabEval").addEventListener("click", () => showTab("eval"));
$("tabCheck").addEventListener("click", () => showTab("check"));
$("tabDiff").addEventListener("click", () => showTab("diff"));
$("tabConvert").addEventListener("click", () => showTab("convert"));
$("tabPreview").addEventListener("click", () => {
  showTab("preview");
  runPreviewTarget();
});

$("btnToggleCode").addEventListener("click", () => {
  const wrap = $("decisionCodeWrap");
  wrap.hidden = !wrap.hidden;
  $("drgSplit").classList.toggle("code-hidden", wrap.hidden);
  $("btnToggleCode").textContent = wrap.hidden ? "Show .decision" : "Hide .decision";
});

$("btnCopyDecision").addEventListener("click", () => copyText(currentDslSource, $("btnCopyDecision")));

$("btnToggleDrg").addEventListener("click", () => {
  const body = $("drgBody");
  body.hidden = !body.hidden;
  $("btnToggleDrg").textContent = body.hidden ? "Show Graph" : "Hide Graph";
});

// Vertical drag-resize handle for DRG Graph panel
(() => {
  const resizer = $("drgResizer");
  const wrap = $("drgWrap");
  let startY = 0;
  let startH = 0;
  const onMove = (e) => {
    const nextH = Math.max(150, Math.min(window.innerHeight * 0.8, startH + (e.clientY - startY)));
    wrap.style.height = `${Math.round(nextH)}px`;
  };
  const onUp = () => {
    window.removeEventListener("mousemove", onMove);
    window.removeEventListener("mouseup", onUp);
  };
  resizer.addEventListener("mousedown", (e) => {
    e.preventDefault();
    startY = e.clientY;
    startH = wrap.getBoundingClientRect().height;
    window.addEventListener("mousemove", onMove);
    window.addEventListener("mouseup", onUp);
  });
})();

$("btnZoomOut").addEventListener("click", () => {
  drgZoom = Math.max(0.4, Math.round((drgZoom - 0.15) * 100) / 100);
  applyDrgZoom();
});
$("btnZoomIn").addEventListener("click", () => {
  drgZoom = Math.min(2.0, Math.round((drgZoom + 0.15) * 100) / 100);
  applyDrgZoom();
});
$("btnZoomFit").addEventListener("click", fitDrgToWidth);
$("btnToggleMermaid").addEventListener("click", () => {
  const pre = $("drgMermaid");
  pre.hidden = !pre.hidden;
  $("btnToggleMermaid").textContent = pre.hidden ? "Show Mermaid" : "Hide Mermaid";
});

$("modelSelect").addEventListener("change", (e) => loadModel(e.target.value));
$("btnRefresh").addEventListener("click", refreshModels);
$("btnLoadExample").addEventListener("click", () => seedInputTemplate(currentDrg));
$("btnRunEval").addEventListener("click", runEvaluate);
$("btnToggleEvalRaw").addEventListener("click", () => {
  $("evalOut").hidden = !$("evalOut").hidden;
});
$("btnRunCheck").addEventListener("click", runCheck);
$("btnRunTests").addEventListener("click", runTests);
$("btnFormat").addEventListener("click", runFormat);
$("btnSynthesize").addEventListener("click", runSynthesize);
$("btnCopyCheck").addEventListener("click", () => copyText($("checkOut").textContent, $("btnCopyCheck")));
$("btnRunDiff").addEventListener("click", runDiff);
$("btnConvert").addEventListener("click", () => runConvert(false));
$("btnSaveConverted").addEventListener("click", () => runConvert(true));
$("btnCompileIr").addEventListener("click", runCompileIr);
$("btnExportXml").addEventListener("click", runExportXml);
$("btnCopyConvert").addEventListener("click", () => copyText($("convertOut").textContent, $("btnCopyConvert")));
$("btnRunPreview").addEventListener("click", runPreviewTarget);
$("previewTarget").addEventListener("change", runPreviewTarget);
$("previewMode").addEventListener("change", runPreviewTarget);
$("btnCopyPreview").addEventListener("click", () => copyText($("previewOut").textContent, $("btnCopyPreview")));
$("tabImportKql").addEventListener("click", () => showTab("importKql"));
$("btnRunCounterfactual").addEventListener("click", runCounterfactual);
$("btnRunImportKql").addEventListener("click", runImportKql);
$("btnCopyImportKql").addEventListener("click", () => copyText($("importKqlOut").textContent, $("btnCopyImportKql")));

async function runCounterfactual() {
  if (!currentPath) return;
  const decision = $("cfDecision").value.trim();
  const desiredRaw = $("cfDesired").value.trim();
  if (!decision || !desiredRaw) {
    $("cfOut").hidden = false;
    $("cfOut").textContent = "Enter both Decision name and Desired JSON output (e.g. \"APPROVED\" or true).";
    return;
  }
  let inputs = {};
  let desiredOutput;
  try {
    inputs = JSON.parse($("evalInputs").value || "{}");
    desiredOutput = JSON.parse(desiredRaw);
  } catch (e) {
    $("cfOut").hidden = false;
    $("cfOut").textContent = `Invalid JSON: ${e.message}`;
    return;
  }
  const immutable = ($("cfImmutable").value || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  setStatus("Solving counterfactual...");
  try {
    const res = await app.callServerTool({
      name: "dmn_counterfactual",
      arguments: { path: currentPath, decision, inputs, desiredOutput, immutable },
    });
    const data = parseToolPayload(res);
    $("cfOut").hidden = false;
    $("cfOut").textContent = JSON.stringify(data, null, 2);
    setStatus(data?.ok ? `Counterfactual: ${data.status}` : `Counterfactual: ${data?.status || "none"}`, data?.ok ? "ok" : "warn");
  } catch (err) {
    $("cfOut").hidden = false;
    $("cfOut").textContent = `Error: ${err?.message || err}`;
    setStatus("Counterfactual error", "err");
  }
}

async function runImportKql() {
  const kql = $("importKqlInput").value.trim();
  if (!kql) {
    $("importKqlOut").textContent = "Paste a KQL query above first.";
    return;
  }
  const modelName = $("importKqlModelName").value.trim() || "ImportedKqlPolicy";
  setStatus("Lifting KQL to .decision...");
  try {
    const res = await app.callServerTool({
      name: "dmn_import_kql",
      arguments: { kql, modelName },
    });
    const data = parseToolPayload(res);
    if (data?.ok && data?.dsl) {
      const diagCount = Array.isArray(data.diagnostics) ? data.diagnostics.length : 0;
      $("importKqlMeta").textContent = `Lifted ${data.decisions?.length ?? 0} decision(s), ${diagCount} diagnostic(s).`;
      $("importKqlOut").textContent = data.dsl;
      setStatus("KQL lifted", "ok");
    } else {
      $("importKqlMeta").textContent = "KQL import reported errors.";
      $("importKqlOut").textContent = JSON.stringify(data, null, 2);
      setStatus("KQL import failed", "warn");
    }
  } catch (err) {
    $("importKqlOut").textContent = `Error: ${err?.message || err}`;
    setStatus("KQL import error", "err");
  }
}

async function runPreviewTarget() {
  if (!currentPath) return;
  const target = $("previewTarget").value || "kql";
  const mode = $("previewMode").value || "tabular";
  setStatus(`Previewing ${target}...`);
  try {
    const res = await app.callServerTool({
      name: "dmn_preview_target",
      arguments: { path: currentPath, target, mode },
    });
    const data = parseToolPayload(res);
    const pill = $("previewPreflightPill");
    if (data?.preflight) {
      const compatible = Boolean(data.preflight.compatible);
      pill.textContent = compatible
        ? `Preflight OK (${target})`
        : `Preflight: ${data.preflight.warningCount ?? 0} warning(s)`;
      pill.className = `pill ${compatible ? "ok" : "warn"}`;
    } else {
      pill.textContent = "Preflight N/A";
      pill.className = "pill";
    }
    if (data?.ok && data?.code) {
      $("previewMeta").textContent = `${target.toUpperCase()} (${data.bytes ?? data.code.length} bytes, ${data.extension || ""})`;
      $("previewOut").textContent = data.code;
      setStatus(`Previewed ${target}`, "ok");
    } else {
      $("previewMeta").textContent = data?.cliCommand ? `CLI fallback: ${data.cliCommand}` : "Target preview unavailable";
      $("previewOut").textContent = data?.error || JSON.stringify(data, null, 2);
      setStatus("Preview info", "warn");
    }
  } catch (err) {
    $("previewOut").textContent = `Error: ${err?.message || err}`;
    setStatus("Preview error", "err");
  }
}

$("btnAttach").addEventListener("click", async () => {
  const payload = {
    model: currentPath,
    activeTab,
    drg: currentDrg ? { nodes: currentDrg.nodes?.length ?? 0, edges: currentDrg.edges?.length ?? 0 } : null,
  };
  if (lastEval) {
    payload.lastEvaluation = { ok: lastEval.ok, results: lastEval.results, trace: lastEval.trace, error: lastEval.error };
  }
  if (lastCheck) {
    payload.lastCheck = lastCheck;
  }
  if (lastDiff) {
    payload.lastDiff = {
      totalCases: lastDiff.totalCases,
      outputChangedCases: lastDiff.outputChangedCases,
      errorCases: lastDiff.errorCases,
    };
  }
  if (lastConvert?.kind === "decision" && lastConvert.data?.dsl) {
    payload.convertedDsl = lastConvert.data.dsl;
  }
  await app.updateModelContext({
    content: [
      {
        type: "text",
        text: `DMN Workbench context for ${currentPath}:\n${JSON.stringify(payload, null, 2)}`,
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
