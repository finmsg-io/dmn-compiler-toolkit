import * as crypto from "crypto";
import * as vscode from "vscode";

export interface LspRange {
  start: { line: number; character: number };
  end: { line: number; character: number };
}

export interface DrgNode {
  id: string;
  name: string;
  kind: "input" | "decision" | "bkm" | "imported_bkm" | "imported_decision" | "imported_input";
  typeRef: string;
  importAlias?: string;
  uri: string;
  range: LspRange;
}

export interface DrgEdge {
  from: string;
  to: string;
  kind: "information" | "knowledge";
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
    this.panel.webview.html = renderDrgHtml(graph);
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

  // Compute topological layer from bottom (0 = inputs/BKMs) to top (decisions)
  const depth = new Map<string, number>();
  const visiting = new Set<string>();
  const getDepth = (id: string): number => {
    if (depth.has(id)) {
      return depth.get(id)!;
    }
    if (visiting.has(id)) {
      return 1;
    }
    visiting.add(id);
    const n = nodeMap.get(id);
    const preds = incoming.get(id) || [];
    let d = 0;
    if (n && (n.kind === "input" || n.kind === "imported_input" || n.kind === "bkm" || n.kind === "imported_bkm")) {
      d = preds.length === 0 ? 0 : Math.max(...preds.map(getDepth)) + 1;
    } else if (preds.length > 0) {
      d = Math.max(...preds.map(getDepth)) + 1;
    } else {
      d = 1;
    }
    visiting.delete(id);
    depth.set(id, d);
    return d;
  };

  for (const n of graph.nodes) {
    getDepth(n.id);
  }

  const maxDepth = Math.max(0, ...Array.from(depth.values()));
  const rows = new Map<number, DrgNode[]>();
  for (const n of graph.nodes) {
    const d = depth.get(n.id) ?? 0;
    const rowIdx = maxDepth - d; // DMN bottom-to-top: highest decisions on top (row 0)
    if (!rows.has(rowIdx)) {
      rows.set(rowIdx, []);
    }
    rows.get(rowIdx)!.push(n);
  }

  const nodeW = 200;
  const nodeH = 52;
  const gapX = 36;
  const gapY = 64;
  const padX = 32;
  const padY = 32;

  let maxRowCols = 1;
  for (const list of rows.values()) {
    maxRowCols = Math.max(maxRowCols, list.length);
  }
  const totalWidth = Math.max(480, padX * 2 + maxRowCols * nodeW + (maxRowCols - 1) * gapX);
  const rowCount = Math.max(1, maxDepth + 1);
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

function renderDrgHtml(graph: DrgGraph): string {
  const nonce = crypto.randomBytes(16).toString("hex");
  const layout = computeLayeredLayout(graph);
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
      const dash = isKnowledge ? 'stroke-dasharray="6 4"' : "";
      const cls = isKnowledge ? "edge-knowledge" : "edge-info";
      const marker = isKnowledge ? "url(#arrow-knowledge)" : "url(#arrow-info)";
      return `<path class="edge ${cls}" d="M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}" ${dash} marker-end="${marker}" />`;
    })
    .join("\n");

  const nodesSvg = layout.nodes
    .map((ln) => {
      const n = ln.node;
      const rx = n.kind === "input" || n.kind === "imported_input" ? 26 : n.kind.includes("bkm") ? 8 : 4;
      const cls =
        n.kind === "input"
          ? "node-input"
          : n.kind === "decision"
          ? "node-decision"
          : n.kind === "bkm"
          ? "node-bkm"
          : "node-imported";
      const badge = n.kind.replace("_", " ");
      const typeLabel = n.typeRef ? `: ${n.typeRef}` : "";
      const payload = escapeHtml(JSON.stringify({ uri: n.uri, range: n.range }));
      return `<g class="node ${cls}" data-nav="${payload}" tabindex="0" role="button">
  <rect x="${ln.x}" y="${ln.y}" width="${ln.w}" height="${ln.h}" rx="${rx}" ry="${rx}" />
  <text class="node-title" x="${ln.x + ln.w / 2}" y="${ln.y + 22}" text-anchor="middle">${escapeHtml(n.name)}</text>
  <text class="node-sub" x="${ln.x + ln.w / 2}" y="${ln.y + 40}" text-anchor="middle">${escapeHtml(badge + typeLabel)}</text>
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
  .toolbar { display: flex; gap: 8px; }
  button { background: var(--vscode-button-secondaryBackground); color: var(--vscode-button-secondaryForeground); border: none; padding: 4px 10px; border-radius: 3px; cursor: pointer; font-size: 12px; }
  button:hover { background: var(--vscode-button-secondaryHoverBackground); }
  .stale-banner { background: var(--vscode-inputValidation-warningBackground); border: 1px solid var(--vscode-inputValidation-warningBorder); padding: 6px 10px; border-radius: 3px; margin-bottom: 10px; font-size: 12px; }
  .legend { display: flex; gap: 14px; font-size: 11px; opacity: 0.85; margin-bottom: 10px; flex-wrap: wrap; }
  .legend span { display: inline-flex; align-items: center; gap: 5px; }
  .swatch { width: 12px; height: 12px; border-radius: 3px; display: inline-block; border: 1.5px solid currentColor; }
  .canvas { overflow: auto; border: 1px solid var(--vscode-panel-border); border-radius: 4px; padding: 8px; }
  svg { display: block; margin: 0 auto; }
  .edge { fill: none; stroke-width: 1.7; }
  .edge-info { stroke: #4caf50; }
  .edge-knowledge { stroke: #fb8c00; }
  .node { cursor: pointer; }
  .node rect { stroke-width: 1.8; transition: filter 0.12s ease; }
  .node:hover rect { filter: brightness(1.12); stroke-width: 2.4; }
  .node-input rect { fill: #e3f2fd; stroke: #1565c0; }
  .node-decision rect { fill: #e8f5e9; stroke: #2e7d32; }
  .node-bkm rect { fill: #fff3e0; stroke: #ef6c00; }
  .node-imported rect { fill: #f3e5f5; stroke: #6a1b9a; stroke-dasharray: 5 3; }
  .node-title { font-size: 12px; font-weight: 600; fill: #1a1a1a; pointer-events: none; }
  .node-sub { font-size: 10px; fill: #444; pointer-events: none; }
  details { margin-top: 12px; }
  summary { cursor: pointer; font-size: 12px; opacity: 0.85; }
  pre { background: var(--vscode-textBlockQuote-background); padding: 10px; border-radius: 4px; overflow: auto; font-size: 11px; }
</style>
</head>
<body>
  <div class="header">
    <div>
      <h2>${escapeHtml(graph.modelName)}</h2>
      <div class="ns">${escapeHtml(graph.namespace)} · Read-only DRG (click any node to jump to source)</div>
    </div>
    <div class="toolbar">
      <button id="copyMermaidBtn" type="button">Copy Mermaid</button>
    </div>
  </div>
  ${staleBanner}
  <div class="legend">
    <span><i class="swatch" style="background:#e3f2fd;color:#1565c0;border-radius:6px"></i>Input</span>
    <span><i class="swatch" style="background:#e8f5e9;color:#2e7d32"></i>Decision</span>
    <span><i class="swatch" style="background:#fff3e0;color:#ef6c00"></i>BKM</span>
    <span><i class="swatch" style="background:#f3e5f5;color:#6a1b9a"></i>Imported</span>
  </div>
  <div class="canvas">
    <svg width="${layout.width}" height="${layout.height}" viewBox="0 0 ${layout.width} ${layout.height}">
      <defs>
        <marker id="arrow-info" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto">
          <path d="M 0 0 L 10 5 L 0 10 z" fill="#4caf50" />
        </marker>
        <marker id="arrow-knowledge" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto">
          <path d="M 0 0 L 10 5 L 0 10 z" fill="#fb8c00" />
        </marker>
      </defs>
      ${edgesSvg}
      ${nodesSvg}
    </svg>
  </div>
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
  </script>
</body>
</html>`;
}
