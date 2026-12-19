import * as crypto from "crypto";
import * as vscode from "vscode";

export interface LspRange {
  start: { line: number; character: number };
  end: { line: number; character: number };
}

export interface DrgNode {
  id: string;
  name: string;
  kind:
    | "input"
    | "decision"
    | "bkm"
    | "decision_service"
    | "knowledge_source"
    | "imported_bkm"
    | "imported_decision"
    | "imported_input"
    | "imported_decision_service";
  typeRef: string;
  importAlias?: string;
  uri: string;
  range: LspRange;
}

export interface DrgEdge {
  from: string;
  to: string;
  kind: "information" | "knowledge" | "authority";
}

export interface DrgGraph {
  uri: string;
  modelName: string;
  namespace: string;
  stale: boolean;
  mermaid: string;
  nodes: DrgNode[];
  edges: DrgEdge[];
}

/**
 * Strictly read-only, one-way DRG Webview preview. Renders the semantic graph
 * returned by `dmn-lsp` (`dmn/drgGraph`) as an offline interactive SVG +
 * Mermaid view with click-to-source navigation. Never mutates `.decision`
 * files or persists diagram coordinates.
 */
export class DrgPreviewController implements vscode.Disposable {
  private panel: vscode.WebviewPanel | undefined;
  private currentUri: string | undefined;
  private refreshTimer: NodeJS.Timeout | undefined;
  private lastMermaid = "";
  private lastZoom = 1;
  private lastCanvasHeight = 420;

  constructor(
    private readonly fetchGraph: (uri: string) => Promise<DrgGraph | null>,
    private readonly output: vscode.OutputChannel
  ) {}

  async show(doc: vscode.TextDocument): Promise<void> {
    this.currentUri = doc.uri.toString();
    if (!this.panel) {
      this.panel = vscode.window.createWebviewPanel(
        "dmnDrgPreview",
        "DMN Decision Graph (DRG)",
        { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true },
        { enableScripts: true, retainContextWhenHidden: true }
      );
      this.panel.onDidDispose(() => {
        this.panel = undefined;
      });
      this.panel.webview.onDidReceiveMessage(async (msg: any) => {
        if (msg?.type === "navigate" && msg.uri && msg.range) {
          await this.navigateTo(msg.uri, msg.range);
        } else if (msg?.type === "copyMermaid" && this.lastMermaid) {
          await vscode.env.clipboard.writeText(this.lastMermaid);
          vscode.window.showInformationMessage("Copied DRG Mermaid diagram to clipboard.");
        } else if (msg?.type === "viewState") {
          if (typeof msg.zoom === "number" && Number.isFinite(msg.zoom) && msg.zoom >= 0.35 && msg.zoom <= 2.5) {
            this.lastZoom = msg.zoom;
          }
          if (typeof msg.canvasHeight === "number" && Number.isFinite(msg.canvasHeight) && msg.canvasHeight >= 160) {
            this.lastCanvasHeight = Math.round(msg.canvasHeight);
          }
        }
      });
    } else {
      this.panel.reveal(vscode.ViewColumn.Beside, true);
    }
    await this.refresh(this.currentUri);
  }

  scheduleRefresh(uri: string): void {
    if (!this.panel) {
      return;
    }
    this.currentUri = uri;
    if (this.refreshTimer) {
      clearTimeout(this.refreshTimer);
    }
    this.refreshTimer = setTimeout(() => {
      this.refresh(uri).catch((err) => this.output.appendLine(`DRG refresh error: ${err?.message ?? err}`));
    }, 250);
  }

  private async refresh(uri: string): Promise<void> {
    if (!this.panel) {
      return;
    }
    const graph = await this.fetchGraph(uri);
    if (!this.panel) {
      return;
    }
    if (!graph) {
      this.panel.webview.html = renderEmptyHtml("No valid DRG available yet. Fix syntax errors to render the graph.");
      return;
    }
    this.lastMermaid = graph.mermaid || "";
    this.panel.title = `DRG: ${graph.modelName}`;
    this.panel.webview.html = renderDrgHtml(graph, this.lastZoom, this.lastCanvasHeight);
  }

  private async navigateTo(uriStr: string, range: LspRange): Promise<void> {
    try {
      const uri = vscode.Uri.parse(uriStr);
      const doc = await vscode.workspace.openTextDocument(uri);
      const editor = await vscode.window.showTextDocument(doc, {
        viewColumn: vscode.ViewColumn.One,
        preserveFocus: false
      });
      const target = new vscode.Range(
        range.start.line,
        range.start.character,
        range.end.line,
        range.end.character
      );
      editor.selection = new vscode.Selection(target.start, target.end);
      editor.revealRange(target, vscode.TextEditorRevealType.InCenterIfOutsideViewport);
    } catch (err: any) {
      this.output.appendLine(`DRG navigation failed for ${uriStr}: ${err?.message ?? err}`);
    }
  }

  dispose(): void {
    if (this.refreshTimer) {
      clearTimeout(this.refreshTimer);
    }
    this.panel?.dispose();
  }
}

function escapeHtml(s: string): string {
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function renderEmptyHtml(message: string): string {
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline';">
<style>
  body { font-family: var(--vscode-font-family); color: var(--vscode-foreground); padding: 24px; }
</style>
</head>
<body><p>${escapeHtml(message)}</p></body>
</html>`;
}

interface LayoutNode {
  node: DrgNode;
  x: number;
  y: number;
  w: number;
  h: number;
  layer: number;
}

function isInputKind(kind: DrgNode["kind"]): boolean {
  return kind === "input" || kind === "imported_input";
}

function isImportedKind(kind: DrgNode["kind"]): boolean {
  return kind.startsWith("imported_");
}

function baseDmnKind(kind: DrgNode["kind"]): "input" | "decision" | "bkm" | "decision_service" | "knowledge_source" {
  switch (kind) {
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

function computeLayeredLayout(graph: DrgGraph): { nodes: LayoutNode[]; width: number; height: number } {
  const nodeMap = new Map<string, DrgNode>();
  for (const n of graph.nodes) {
    nodeMap.set(n.id, n);
  }
  const incoming = new Map<string, string[]>();
  for (const n of graph.nodes) {
    incoming.set(n.id, []);
  }
  for (const e of graph.edges) {
    incoming.get(e.to)?.push(e.from);
  }

  // Compute topological layer from bottom to top:
  // - Input Data is ALWAYS pinned to layer 0 (bottom-most row).
  // - All other DMN building blocks (BKMs, Decisions, Decision Services, Knowledge Sources)
  //   are strictly placed above Input Data (layer >= 1).
  const depth = new Map<string, number>();
  const visiting = new Set<string>();
  const getDepth = (id: string): number => {
    if (depth.has(id)) {
      return depth.get(id)!;
    }
    const n = nodeMap.get(id);
    if (n && isInputKind(n.kind)) {
      depth.set(id, 0);
      return 0;
    }
    if (visiting.has(id)) {
      return 1;
    }
    visiting.add(id);
    const preds = incoming.get(id) || [];
    const d = preds.length > 0 ? Math.max(1, Math.max(...preds.map(getDepth)) + 1) : 1;
    visiting.delete(id);
    depth.set(id, d);
    return d;
  };

  for (const n of graph.nodes) {
    getDepth(n.id);
  }

  const allDepths = Array.from(depth.values());
  const minDepth = allDepths.length > 0 ? Math.min(...allDepths) : 0;
  const maxDepth = allDepths.length > 0 ? Math.max(...allDepths) : 0;
  const rowCount = Math.max(1, maxDepth - minDepth + 1);

  const rows = new Map<number, DrgNode[]>();
  for (const n of graph.nodes) {
    const d = depth.get(n.id) ?? minDepth;
    const rowIdx = maxDepth - d; // DMN bottom-to-top: top decisions in row 0, Input Data in bottom row
    if (!rows.has(rowIdx)) {
      rows.set(rowIdx, []);
    }
    rows.get(rowIdx)!.push(n);
  }

  const nodeW = 210;
  const nodeH = 58;
  const gapX = 36;
  const gapY = 68;
  const padX = 32;
  const padY = 32;

  let maxRowCols = 1;
  for (const list of rows.values()) {
    maxRowCols = Math.max(maxRowCols, list.length);
  }
  const totalWidth = Math.max(520, padX * 2 + maxRowCols * nodeW + (maxRowCols - 1) * gapX);
  const totalHeight = padY * 2 + rowCount * nodeH + (rowCount - 1) * gapY;

  const placed: LayoutNode[] = [];
  for (let r = 0; r < rowCount; r++) {
    const list = rows.get(r) || [];
    const rowWidth = list.length * nodeW + Math.max(0, list.length - 1) * gapX;
    const startX = (totalWidth - rowWidth) / 2;
    const y = padY + r * (nodeH + gapY);
    list.forEach((node, idx) => {
      placed.push({
        node,
        x: startX + idx * (nodeW + gapX),
        y,
        w: nodeW,
        h: nodeH,
        layer: maxDepth - r
      });
    });
  }
  return { nodes: placed, width: totalWidth, height: totalHeight };
}

function renderDmnShapeSvg(ln: LayoutNode): string {
  const { x, y, w, h, node } = ln;
  const base = baseDmnKind(node.kind);
  switch (base) {
    case "input": {
      // OMG DMN Input Data: stadium / pill shape (semicircular ends)
      const r = h / 2;
      return `<rect class="dmn-shape" x="${x}" y="${y}" width="${w}" height="${h}" rx="${r}" ry="${r}" />`;
    }
    case "bkm": {
      // OMG DMN Business Knowledge Model: rectangle with top-left and bottom-right 45° clipped corners
      const c = 14;
      const pts = [
        `${x + c},${y}`,
        `${x + w},${y}`,
        `${x + w},${y + h - c}`,
        `${x + w - c},${y + h}`,
        `${x},${y + h}`,
        `${x},${y + c}`
      ].join(" ");
      return `<polygon class="dmn-shape" points="${pts}" />`;
    }
    case "decision_service": {
      // OMG DMN Decision Service: rounded container with horizontal divider (output vs. encapsulated)
      const midY = y + h / 2;
      return `<rect class="dmn-shape" x="${x}" y="${y}" width="${w}" height="${h}" rx="12" ry="12" />
  <line class="dmn-divider" x1="${x}" y1="${midY}" x2="${x + w}" y2="${midY}" />`;
    }
    case "knowledge_source": {
      // OMG DMN Knowledge Source: rectangle with wavy bottom edge
      const waveY = y + h - 6;
      const d = `M ${x} ${y} L ${x + w} ${y} L ${x + w} ${waveY} C ${x + w * 0.75} ${y + h + 6}, ${x + w * 0.25} ${y + h - 14}, ${x} ${waveY} Z`;
      return `<path class="dmn-shape" d="${d}" />`;
    }
    case "decision":
    default: {
      // OMG DMN Decision: crisp rectangle with subtle top-left table icon (KIE Sandbox look & feel)
      const ix = x + 8;
      const iy = y + 8;
      return `<rect class="dmn-shape" x="${x}" y="${y}" width="${w}" height="${h}" rx="2" ry="2" />
  <g class="dmn-icon" transform="translate(${ix}, ${iy})">
    <rect x="0" y="0" width="12" height="10" rx="1" />
    <line x1="0" y1="3.5" x2="12" y2="3.5" />
    <line x1="4.5" y1="3.5" x2="4.5" y2="10" />
  </g>`;
    }
  }
}

function renderDrgHtml(graph: DrgGraph, initialZoom = 1, initialCanvasHeight = 420): string {
  const nonce = crypto.randomBytes(16).toString("hex");
  const layout = computeLayeredLayout(graph);
  const clampedZoom = Math.min(2.5, Math.max(0.35, Math.round(initialZoom * 100) / 100));
  const clampedHeight = Math.max(160, Math.round(initialCanvasHeight));
  const scaledW = Math.round(layout.width * clampedZoom);
  const scaledH = Math.round(layout.height * clampedZoom);
  const posById = new Map<string, LayoutNode>();
  for (const ln of layout.nodes) {
    posById.set(ln.node.id, ln);
  }

  const edgesSvg = graph.edges
    .map((e) => {
      const from = posById.get(e.from);
      const to = posById.get(e.to);
      if (!from || !to) {
        return "";
      }
      const x1 = from.x + from.w / 2;
      const y1 = from.y;
      const x2 = to.x + to.w / 2;
      const y2 = to.y + to.h;
      const midY = (y1 + y2) / 2;
      const isKnowledge = e.kind === "knowledge";
      const isAuthority = e.kind === "authority";
      const dash = isKnowledge || isAuthority ? 'stroke-dasharray="6 4"' : "";
      const cls = isKnowledge ? "edge-knowledge" : isAuthority ? "edge-authority" : "edge-info";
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
      const cls = `node-${base}${importedCls}`;
      const badge = n.kind.replace(/_/g, " ");
      const typeLabel = n.typeRef ? `: ${n.typeRef}` : "";
      const payload = escapeHtml(JSON.stringify({ uri: n.uri, range: n.range }));
      const shapeSvg = renderDmnShapeSvg(ln);
      return `<g class="node ${cls}" data-nav="${payload}" tabindex="0" role="button" filter="url(#dmn-shadow)">
  ${shapeSvg}
  <text class="node-title" x="${ln.x + ln.w / 2}" y="${ln.y + 25}" text-anchor="middle">${escapeHtml(n.name)}</text>
  <text class="node-sub" x="${ln.x + ln.w / 2}" y="${ln.y + 43}" text-anchor="middle">${escapeHtml(badge + typeLabel)}</text>
</g>`;
    })
    .join("\n");

  const staleBanner = graph.stale
    ? `<div class="stale-banner">Showing last valid DRG — current editor buffer has syntax errors.</div>`
    : "";

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';">
<style>
  body { font-family: var(--vscode-font-family); color: var(--vscode-foreground); background: var(--vscode-editor-background); margin: 0; padding: 14px; }
  .header { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px; border-bottom: 1px solid var(--vscode-panel-border); padding-bottom: 8px; }
  .header h2 { margin: 0; font-size: 14px; font-weight: 600; }
  .header .ns { font-size: 11px; opacity: 0.75; }
  .toolbar { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
  .zoom-label { font-size: 11px; opacity: 0.85; min-width: 36px; text-align: center; }
  button { background: var(--vscode-button-secondaryBackground); color: var(--vscode-button-secondaryForeground); border: none; padding: 4px 10px; border-radius: 3px; cursor: pointer; font-size: 12px; }
  button:hover { background: var(--vscode-button-secondaryHoverBackground); }
  .stale-banner { background: var(--vscode-inputValidation-warningBackground); border: 1px solid var(--vscode-inputValidation-warningBorder); padding: 6px 10px; border-radius: 3px; margin-bottom: 10px; font-size: 12px; }
  .legend { display: flex; gap: 16px; font-size: 11px; opacity: 0.9; margin-bottom: 10px; flex-wrap: wrap; align-items: center; }
  .legend span { display: inline-flex; align-items: center; gap: 6px; }
  .canvas { overflow: auto; border: 1px solid var(--vscode-panel-border); border-radius: 4px; padding: 8px; background: radial-gradient(circle, rgba(128,128,128,0.16) 1px, transparent 1px); background-size: 16px 16px; height: ${clampedHeight}px; min-height: 160px; max-height: 85vh; resize: vertical; }
  .canvas-resizer { height: 8px; cursor: ns-resize; display: flex; align-items: center; justify-content: center; user-select: none; margin-top: 2px; }
  .canvas-resizer::after { content: ""; width: 48px; height: 3px; border-radius: 999px; background: var(--vscode-panel-border, #666); }
  .canvas-resizer:hover::after { background: var(--vscode-focusBorder, #38bdf8); }
  svg.drg-svg { display: block; margin: 0 auto; }
  .edge { fill: none; stroke-width: 1.7; }
  .edge-info { stroke: #2e7d32; }
  .edge-knowledge { stroke: #d97706; }
  .edge-authority { stroke: #6b7280; }
  .node { cursor: pointer; }
  .node .dmn-shape { stroke-width: 1.8; transition: filter 0.12s ease, stroke-width 0.12s ease; }
  .node:hover .dmn-shape { filter: brightness(0.96); stroke-width: 2.4; }
  .node-decision .dmn-shape { fill: #f1f8f2; stroke: #2e7d32; }
  .node-input .dmn-shape { fill: #eef6fd; stroke: #1565c0; }
  .node-bkm .dmn-shape { fill: #fff7eb; stroke: #d97706; }
  .node-decision_service .dmn-shape { fill: #f5f3ff; stroke: #5b21b6; }
  .node-knowledge_source .dmn-shape { fill: #f9fafb; stroke: #4b5563; }
  .node-imported .dmn-shape { stroke-dasharray: 6 3; }
  .dmn-divider { stroke: #5b21b6; stroke-width: 1.2; opacity: 0.7; }
  .dmn-icon rect, .dmn-icon line { fill: none; stroke: #2e7d32; stroke-width: 1.1; opacity: 0.75; }
  .node-title { font-size: 12px; font-weight: 600; fill: #1a1a1a; pointer-events: none; }
  .node-sub { font-size: 10px; fill: #4a4a4a; pointer-events: none; }
  details { margin-top: 12px; }
  summary { cursor: pointer; font-size: 12px; opacity: 0.85; }
  pre { background: var(--vscode-textBlockQuote-background); padding: 10px; border-radius: 4px; overflow: auto; font-size: 11px; }
</style>
</head>
<body>
  <div class="header">
    <div>
      <h2>${escapeHtml(graph.modelName)}</h2>
      <div class="ns">${escapeHtml(graph.namespace)} · Read-only DMN DRG (click any node to jump to source)</div>
    </div>
    <div class="toolbar">
      <button id="zoomOutBtn" type="button" title="Zoom out (Ctrl + scroll down)">−</button>
      <span id="zoomLabel" class="zoom-label">${Math.round(clampedZoom * 100)}%</span>
      <button id="zoomInBtn" type="button" title="Zoom in (Ctrl + scroll up)">+</button>
      <button id="zoomFitBtn" type="button" title="Fit graph to panel width">Fit</button>
      <button id="zoomResetBtn" type="button" title="Reset zoom to 100%">Reset</button>
      <button id="copyMermaidBtn" type="button">Copy Mermaid</button>
    </div>
  </div>
  ${staleBanner}
  <div class="legend">
    <span><svg width="24" height="14" viewBox="0 0 24 14"><rect x="1" y="1" width="22" height="12" rx="1.5" fill="#f1f8f2" stroke="#2e7d32" stroke-width="1.5"/></svg>Decision</span>
    <span><svg width="24" height="14" viewBox="0 0 24 14"><polygon points="5,1 23,1 23,9 19,13 1,13 1,5" fill="#fff7eb" stroke="#d97706" stroke-width="1.5"/></svg>BKM</span>
    <span><svg width="24" height="14" viewBox="0 0 24 14"><rect x="1" y="1" width="22" height="12" rx="6" ry="6" fill="#eef6fd" stroke="#1565c0" stroke-width="1.5"/></svg>Input Data</span>
    <span><svg width="24" height="14" viewBox="0 0 24 14"><rect x="1" y="1" width="22" height="12" rx="1.5" fill="#f1f8f2" stroke="#2e7d32" stroke-width="1.5" stroke-dasharray="4 2"/></svg>Imported</span>
    <span><svg width="24" height="12" viewBox="0 0 24 12"><line x1="1" y1="6" x2="18" y2="6" stroke="#2e7d32" stroke-width="1.5"/><polygon points="17,2.5 23,6 17,9.5" fill="#2e7d32"/></svg>Info Req</span>
    <span><svg width="24" height="12" viewBox="0 0 24 12"><line x1="1" y1="6" x2="19" y2="6" stroke="#d97706" stroke-width="1.5" stroke-dasharray="4 2"/><path d="M 16 2.5 L 22 6 L 16 9.5" fill="none" stroke="#d97706" stroke-width="1.5"/></svg>Knowledge Req</span>
  </div>
  <div id="drgCanvas" class="canvas">
    <svg id="drgSvg" class="drg-svg" width="${scaledW}" height="${scaledH}" viewBox="0 0 ${layout.width} ${layout.height}">
      <defs>
        <filter id="dmn-shadow" x="-8%" y="-8%" width="116%" height="124%">
          <feDropShadow dx="0" dy="1.5" stdDeviation="1.8" flood-color="#000000" flood-opacity="0.14" />
        </filter>
        <marker id="arrow-info" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto">
          <path d="M 0 1 L 9 5 L 0 9 z" fill="#2e7d32" />
        </marker>
        <marker id="arrow-knowledge" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="8" markerHeight="8" orient="auto">
          <path d="M 1 1 L 9 5 L 1 9" fill="none" stroke="#d97706" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
        </marker>
        <marker id="arrow-authority" viewBox="0 0 10 10" refX="5" refY="5" markerWidth="7" markerHeight="7" orient="auto">
          <circle cx="5" cy="5" r="3.2" fill="#6b7280" />
        </marker>
      </defs>
      ${edgesSvg}
      ${nodesSvg}
    </svg>
  </div>
  <div id="canvasResizer" class="canvas-resizer" title="Drag to resize graph height"></div>
  <details>
    <summary>Mermaid source (${graph.nodes.length} nodes, ${graph.edges.length} edges)</summary>
    <pre>${escapeHtml(graph.mermaid)}</pre>
  </details>
  <script nonce="${nonce}">
    const vscode = acquireVsCodeApi();
    document.querySelectorAll('.node[data-nav]').forEach((el) => {
      const go = () => {
        const nav = JSON.parse(el.getAttribute('data-nav'));
        vscode.postMessage({ type: 'navigate', uri: nav.uri, range: nav.range });
      };
      el.addEventListener('click', go);
      el.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); go(); } });
    });
    document.getElementById('copyMermaidBtn')?.addEventListener('click', () => {
      vscode.postMessage({ type: 'copyMermaid' });
    });

    // Zoom controls (buttons + Ctrl/Cmd + mouse wheel)
    const baseW = ${layout.width};
    const baseH = ${layout.height};
    const svgEl = document.getElementById('drgSvg');
    const canvasEl = document.getElementById('drgCanvas');
    const zoomLabel = document.getElementById('zoomLabel');
    let zoom = ${clampedZoom};
    let canvasHeight = ${clampedHeight};
    function persistViewState() {
      vscode.postMessage({ type: 'viewState', zoom, canvasHeight });
    }
    function applyZoom(next) {
      zoom = Math.min(2.5, Math.max(0.35, Math.round(next * 100) / 100));
      if (svgEl) {
        svgEl.setAttribute('width', String(Math.round(baseW * zoom)));
        svgEl.setAttribute('height', String(Math.round(baseH * zoom)));
      }
      if (zoomLabel) zoomLabel.textContent = Math.round(zoom * 100) + '%';
      persistViewState();
    }
    document.getElementById('zoomOutBtn')?.addEventListener('click', () => applyZoom(zoom - 0.15));
    document.getElementById('zoomInBtn')?.addEventListener('click', () => applyZoom(zoom + 0.15));
    document.getElementById('zoomResetBtn')?.addEventListener('click', () => applyZoom(1));
    document.getElementById('zoomFitBtn')?.addEventListener('click', () => {
      if (!canvasEl) return;
      const availW = Math.max(200, canvasEl.clientWidth - 20);
      applyZoom(availW / baseW);
    });
    canvasEl?.addEventListener('wheel', (e) => {
      if (!e.ctrlKey && !e.metaKey) return;
      e.preventDefault();
      applyZoom(zoom + (e.deltaY < 0 ? 0.1 : -0.1));
    }, { passive: false });

    // Draggable vertical resize handle + CSS resize persistence
    const resizer = document.getElementById('canvasResizer');
    if (resizer && canvasEl) {
      let startY = 0;
      let startH = 0;
      const onMove = (e) => {
        const nextH = Math.max(160, Math.min(window.innerHeight * 0.85, startH + (e.clientY - startY)));
        canvasHeight = Math.round(nextH);
        canvasEl.style.height = canvasHeight + 'px';
      };
      const onUp = () => {
        window.removeEventListener('mousemove', onMove);
        window.removeEventListener('mouseup', onUp);
        persistViewState();
      };
      resizer.addEventListener('mousedown', (e) => {
        e.preventDefault();
        startY = e.clientY;
        startH = canvasEl.getBoundingClientRect().height;
        window.addEventListener('mousemove', onMove);
        window.addEventListener('mouseup', onUp);
      });
    }
    if (canvasEl && typeof ResizeObserver !== 'undefined') {
      let roTimer = null;
      new ResizeObserver(() => {
        const h = Math.round(canvasEl.getBoundingClientRect().height);
        if (h >= 160 && h !== canvasHeight) {
          canvasHeight = h;
          if (roTimer) clearTimeout(roTimer);
          roTimer = setTimeout(persistViewState, 150);
        }
      }).observe(canvasEl);
    }
  </script>
</body>
</html>`;
}
