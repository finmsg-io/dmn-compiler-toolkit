import * as crypto from "crypto";
import * as fs from "fs";
import * as vscode from "vscode";

export interface EvalTraceEntry {
  decision: string;
  decisionId: number;
  result: any;
  hitPolicy?: string;
  matchedRuleIds: number[];
  selectedRuleIds: number[];
  evaluatedDependencies: string[];
  usedDefaultOutput: boolean;
}

export interface NullOriginEntry {
  decision: string;
  reason: string;
  detail: string;
}

export interface RequiredInputEntry {
  name: string;
  typeRef: string;
}

export interface EvaluateResponse {
  ok: boolean;
  error?: string;
  modelName?: string;
  decisions?: string[];
  selectedDecision?: string;
  requiredInputs?: RequiredInputEntry[];
  results?: Record<string, any>;
  trace?: EvalTraceEntry[];
  nullOrigins?: NullOriginEntry[];
}

export interface CompareDelta {
  decision: string;
  baselineValue: any;
  candidateValue: any;
  outputChanged: boolean;
  traceChanged: boolean;
  baselineSelectedRules: number[];
  candidateSelectedRules: number[];
}

export interface CompareResponse {
  ok: boolean;
  error?: string;
  mode?: "duplicate_and_compare" | "threshold_diff";
  deltas?: CompareDelta[];
}

/**
 * Interactive "Try this decision" Webview controller (`R16-14` / IDEA-027 P0).
 *
 * Supports:
 * - Useful empty states ("Load example", "Open fixture")
 * - DRG-derived required inputs per selected decision
 * - Preserved inputs on parse/evaluation error (never clears user input)
 * - Rule-hit trace + "Why is this null?" null-origin summary
 * - `WorkspaceEdit`-backed reviewed inline test case save (native Undo/Redo)
 * - Duplicate-and-compare + pinned-baseline threshold diff
 */
export class TryDecisionController implements vscode.Disposable {
  private panel: vscode.WebviewPanel | undefined;
  private currentDoc: vscode.TextDocument | undefined;
  private pinnedBaselineSource: string | undefined;
  private lastResult: EvaluateResponse | undefined;
  private lastInputs: Record<string, any> | undefined;

  constructor(
    private readonly evalDecision: (uri: string, decision: string | undefined, inputs: Record<string, any>) => Promise<EvaluateResponse>,
    private readonly compareScenario: (
      uri: string,
      baselineInputs: Record<string, any>,
      candidateInputs: Record<string, any> | undefined,
      baselineSource: string | undefined
    ) => Promise<CompareResponse>,
    private readonly output: vscode.OutputChannel
  ) {}

  async show(doc: vscode.TextDocument): Promise<void> {
    this.currentDoc = doc;
    if (!this.panel) {
      this.panel = vscode.window.createWebviewPanel(
        "dmnTryDecision",
        "DMN: Try This Decision",
        { viewColumn: vscode.ViewColumn.Beside, preserveFocus: false },
        { enableScripts: true, retainContextWhenHidden: true }
      );
      this.panel.onDidDispose(() => {
        this.panel = undefined;
      });
      this.panel.webview.html = renderShellHtml();
      this.panel.webview.onDidReceiveMessage((msg) => {
        this.handleMessage(msg).catch((err) => {
          this.output.appendLine(`Try Decision error: ${err?.message ?? err}`);
          this.post({ type: "error", message: String(err?.message ?? err) });
        });
      });
    } else {
      this.panel.reveal(vscode.ViewColumn.Beside, false);
    }

    // Fetch initial model metadata (decisions + DRG-derived required inputs)
    const meta = await this.evalDecision(doc.uri.toString(), undefined, {});
    this.post({
      type: "init",
      fileName: doc.fileName,
      modelName: meta.modelName || doc.fileName,
      decisions: meta.decisions || [],
      requiredInputs: meta.requiredInputs || [],
      hasPinnedBaseline: Boolean(this.pinnedBaselineSource)
    });
  }

  private async handleMessage(msg: any): Promise<void> {
    if (!this.currentDoc) {
      this.post({ type: "error", message: "No active .decision document selected." });
      return;
    }
    const uri = this.currentDoc.uri.toString();

    if (msg?.type === "selectDecision") {
      const meta = await this.evalDecision(uri, msg.decision || undefined, {});
      this.post({
        type: "decisionMeta",
        decision: msg.decision || "",
        requiredInputs: meta.requiredInputs || []
      });
      return;
    }

    if (msg?.type === "evaluate") {
      const parsed = parseInputsSafely(String(msg.inputsJson ?? ""));
      if (!parsed.ok) {
        this.post({ type: "error", message: `Invalid input JSON (inputs preserved): ${parsed.error}` });
        return;
      }
      const res = await this.evalDecision(uri, msg.decision || undefined, parsed.value);
      this.lastInputs = parsed.value;
      this.lastResult = res;
      this.post({ type: "evalResult", result: res });
      return;
    }

    if (msg?.type === "openFixture") {
      const picked = await vscode.window.showOpenDialog({
        canSelectMany: false,
        openLabel: "Load Fixture",
        filters: { "JSON Fixtures": ["json"] }
      });
      if (!picked || picked.length === 0) {
        return;
      }
      try {
        const raw = fs.readFileSync(picked[0].fsPath, "utf8");
        const data = JSON.parse(raw);
        let inputsObj: any;
        if (data && data.schemaVersion === "fixture/v1" && Array.isArray(data.cases) && data.cases.length > 0) {
          inputsObj = data.cases[0].inputs;
        } else if (Array.isArray(data) && data.length > 0 && data[0]?.inputs) {
          inputsObj = data[0].inputs;
        } else if (data && typeof data === "object" && !Array.isArray(data)) {
          inputsObj = data;
        }
        if (!inputsObj || typeof inputsObj !== "object" || Array.isArray(inputsObj)) {
          this.post({ type: "error", message: "Selected fixture file does not contain a valid inputs object." });
          return;
        }
        this.post({ type: "setInputs", inputsJson: JSON.stringify(inputsObj, null, 2) });
      } catch (err: any) {
        this.post({ type: "error", message: `Failed to load fixture: ${err?.message ?? err}` });
      }
      return;
    }

    if (msg?.type === "saveReviewedCase") {
      await this.saveReviewedCaseViaWorkspaceEdit(String(msg.caseName || "").trim());
      return;
    }

    if (msg?.type === "pinBaseline") {
      this.pinnedBaselineSource = this.currentDoc.getText();
      this.post({ type: "baselinePinned", pinned: true });
      vscode.window.showInformationMessage("Pinned current .decision source as baseline for threshold diff.");
      return;
    }

    if (msg?.type === "compare") {
      const baseParsed = parseInputsSafely(String(msg.baselineJson ?? ""));
      if (!baseParsed.ok) {
        this.post({ type: "error", message: `Invalid Case A JSON (inputs preserved): ${baseParsed.error}` });
        return;
      }
      const mode = msg.mode === "threshold_diff" ? "threshold_diff" : "duplicate_and_compare";
      if (mode === "threshold_diff") {
        if (!this.pinnedBaselineSource) {
          this.post({ type: "error", message: "Pin a baseline snapshot first, edit a threshold, then compare." });
          return;
        }
        const res = await this.compareScenario(uri, baseParsed.value, baseParsed.value, this.pinnedBaselineSource);
        this.post({ type: "compareResult", result: res });
      } else {
        const candParsed = parseInputsSafely(String(msg.candidateJson ?? ""));
        if (!candParsed.ok) {
          this.post({ type: "error", message: `Invalid Case B JSON (inputs preserved): ${candParsed.error}` });
          return;
        }
        const res = await this.compareScenario(uri, baseParsed.value, candParsed.value, undefined);
        this.post({ type: "compareResult", result: res });
      }
    }
  }

  private async saveReviewedCaseViaWorkspaceEdit(requestedName: string): Promise<void> {
    if (!this.currentDoc || !this.lastResult?.ok || !this.lastInputs || !this.lastResult.results) {
      this.post({ type: "error", message: "Evaluate a decision successfully before saving a reviewed case." });
      return;
    }
    const name =
      requestedName ||
      (await vscode.window.showInputBox({
        prompt: "Name for the reviewed inline test case (undoable via Ctrl+Z)",
        value: "Reviewed policy case"
      }));
    if (!name) {
      return;
    }
    const block = renderDslTestBlock(name, this.lastInputs, this.lastResult.results);
    const endPos = this.currentDoc.positionAt(this.currentDoc.getText().length);
    const edit = new vscode.WorkspaceEdit();
    edit.insert(this.currentDoc.uri, endPos, "\n" + block);
    const applied = await vscode.workspace.applyEdit(edit);
    if (applied) {
      vscode.window.showInformationMessage(`Saved reviewed case "${name}" via WorkspaceEdit (Ctrl+Z to undo).`);
      this.post({ type: "savedCase", name });
    } else {
      this.post({ type: "error", message: "Failed to apply WorkspaceEdit to .decision document." });
    }
  }

  private post(message: any): void {
    this.panel?.webview.postMessage(message);
  }

  dispose(): void {
    this.panel?.dispose();
  }
}

function parseInputsSafely(raw: string): { ok: true; value: Record<string, any> } | { ok: false; error: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { ok: true, value: {} };
  }
  try {
    const parsed = JSON.parse(trimmed);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return { ok: false, error: "Inputs must be a JSON object." };
    }
    return { ok: true, value: parsed };
  } catch (err: any) {
    return { ok: false, error: err?.message ?? String(err) };
  }
}

function toFeelLiteral(value: any): string {
  if (value === null || value === undefined) {
    return "null";
  }
  if (typeof value === "boolean" || typeof value === "number") {
    return String(value);
  }
  if (typeof value === "string") {
    return JSON.stringify(value);
  }
  if (Array.isArray(value)) {
    return "[" + value.map(toFeelLiteral).join(", ") + "]";
  }
  if (typeof value === "object") {
    if (typeof value.$dmnType === "string" && typeof value.value === "string") {
      if (value.$dmnType === "decimal") {
        return value.value;
      }
      if (value.$dmnType === "date") {
        return `date(${JSON.stringify(value.value)})`;
      }
      if (value.$dmnType === "time") {
        return `time(${JSON.stringify(value.value)})`;
      }
      if (value.$dmnType === "dateTime") {
        return `date and time(${JSON.stringify(value.value)})`;
      }
      if (value.$dmnType === "duration") {
        return `duration(${JSON.stringify(value.value)})`;
      }
    }
    const entries = Object.entries(value).map(([k, v]) => `${k}: ${toFeelLiteral(v)}`);
    return `{ ${entries.join(", ")} }`;
  }
  return JSON.stringify(String(value));
}

export function renderDslTestBlock(
  name: string,
  inputs: Record<string, any>,
  results: Record<string, any>
): string {
  const lines: string[] = [];
  lines.push(`test ${JSON.stringify(name)} {`);
  for (const [k, v] of Object.entries(inputs)) {
    lines.push(`  given ${k} = ${toFeelLiteral(v)}`);
  }
  for (const [k, v] of Object.entries(results)) {
    lines.push(`  expect ${k} = ${toFeelLiteral(v)}`);
  }
  lines.push("}");
  lines.push("");
  return lines.join("\n");
}

function renderShellHtml(): string {
  const nonce = crypto.randomBytes(16).toString("hex");
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';" />
<style>
  body { font-family: var(--vscode-font-family); color: var(--vscode-foreground); background: var(--vscode-editor-background); padding: 14px; line-height: 1.45; }
  h2, h3 { margin: 0 0 8px 0; font-weight: 600; }
  .row { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; margin-bottom: 10px; }
  select, input, textarea, button { font-family: var(--vscode-editor-font-family); font-size: 12px; color: var(--vscode-input-foreground); background: var(--vscode-input-background); border: 1px solid var(--vscode-input-border, #555); border-radius: 3px; padding: 5px 8px; }
  button { background: var(--vscode-button-background); color: var(--vscode-button-foreground); border: none; cursor: pointer; }
  button.secondary { background: var(--vscode-button-secondaryBackground); color: var(--vscode-button-secondaryForeground); }
  textarea { width: 100%; min-height: 120px; box-sizing: border-box; resize: vertical; }
  .card { border: 1px solid var(--vscode-panel-border, #444); border-radius: 4px; padding: 10px; margin: 10px 0; }
  .error { border-color: var(--vscode-inputValidation-errorBorder, #f44); background: var(--vscode-inputValidation-errorBackground, rgba(255,0,0,0.1)); padding: 8px; border-radius: 4px; margin: 8px 0; }
  .warn { border-color: #d97706; background: rgba(217,119,6,0.12); padding: 8px; border-radius: 4px; margin: 8px 0; }
  .badge { display: inline-block; padding: 2px 6px; border-radius: 3px; font-size: 11px; margin-right: 4px; background: var(--vscode-badge-background); color: var(--vscode-badge-foreground); }
  table { width: 100%; border-collapse: collapse; font-size: 12px; margin-top: 6px; }
  th, td { border-bottom: 1px solid var(--vscode-panel-border, #444); text-align: left; padding: 5px; }
  .delta-changed { font-weight: 600; color: var(--vscode-charts-orange, #e69f00); }
  .hidden { display: none; }
</style>
</head>
<body>
  <h2 id="title">Try This Decision</h2>
  <div class="row">
    <label for="decisionSelect">Decision:</label>
    <select id="decisionSelect"><option value="">All decisions</option></select>
    <button id="btnExample" class="secondary">Load Example</button>
    <button id="btnFixture" class="secondary">Open Fixture...</button>
    <button id="btnPin" class="secondary">Pin Baseline (Threshold Diff)</button>
  </div>

  <div id="requiredInputsBox" class="card">
    <strong>Required Inputs (DRG-derived):</strong> <span id="reqList">Loading...</span>
  </div>

  <div id="errorBox" class="error hidden"></div>

  <div class="card">
    <div class="row" style="justify-content:space-between;">
      <strong>Inputs (JSON)</strong>
      <div>
        <button id="btnEval">Evaluate + Trace</button>
        <button id="btnDup" class="secondary">Duplicate &amp; Compare</button>
        <button id="btnThresholdDiff" class="secondary hidden">Compare vs. Pinned Baseline</button>
      </div>
    </div>
    <textarea id="inputsArea" placeholder="Click 'Load Example' or 'Open Fixture...' to start"></textarea>
  </div>

  <div id="compareBox" class="card hidden">
    <div class="row" style="justify-content:space-between;">
      <strong>Variant B Inputs (Duplicate &amp; Compare)</strong>
      <button id="btnRunCompare">Run Side-by-Side Compare</button>
    </div>
    <textarea id="variantArea"></textarea>
  </div>

  <div id="resultsCard" class="card hidden">
    <div class="row" style="justify-content:space-between;">
      <h3>Outcome &amp; Rule Trace</h3>
      <div class="row" style="margin:0;">
        <input id="caseNameInput" type="text" placeholder="Reviewed case name" />
        <button id="btnSaveCase">Save Reviewed Case (WorkspaceEdit)</button>
      </div>
    </div>
    <pre id="resultsPre"></pre>
    <div id="nullOriginsBox" class="warn hidden"></div>
    <table>
      <thead><tr><th>Decision</th><th>Result</th><th>Hit Policy</th><th>Matched Rules</th><th>Selected Rules</th><th>Dependencies</th></tr></thead>
      <tbody id="traceBody"></tbody>
    </table>
  </div>

  <div id="deltaCard" class="card hidden">
    <h3 id="deltaTitle">Scenario Comparison</h3>
    <table>
      <thead><tr><th>Decision</th><th>Baseline</th><th>Candidate</th><th>Selected Rules</th><th>Status</th></tr></thead>
      <tbody id="deltaBody"></tbody>
    </table>
  </div>

<script nonce="${nonce}">
  const vscode = acquireVsCodeApi();
  let requiredInputs = [];

  const el = (id) => document.getElementById(id);
  const showError = (msg) => { el('errorBox').textContent = msg; el('errorBox').classList.remove('hidden'); };
  const clearError = () => { el('errorBox').classList.add('hidden'); };

  function renderRequiredInputs(list) {
    requiredInputs = list || [];
    if (!requiredInputs.length) {
      el('reqList').textContent = 'None detected';
      return;
    }
    el('reqList').innerHTML = requiredInputs.map(r => '<span class="badge">' + r.name + ': ' + r.typeRef + '</span>').join(' ');
  }

  function buildExampleFromRequired() {
    const obj = {};
    for (const r of requiredInputs) {
      const t = (r.typeRef || '').toLowerCase();
      if (t === 'number') obj[r.name] = 1000;
      else if (t === 'boolean') obj[r.name] = false;
      else if (t === 'string') obj[r.name] = 'STANDARD';
      else obj[r.name] = {};
    }
    return JSON.stringify(obj, null, 2);
  }

  el('decisionSelect').addEventListener('change', () => {
    vscode.postMessage({ type: 'selectDecision', decision: el('decisionSelect').value });
  });
  el('btnExample').addEventListener('click', () => {
    clearError();
    el('inputsArea').value = buildExampleFromRequired();
  });
  el('btnFixture').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'openFixture' });
  });
  el('btnPin').addEventListener('click', () => {
    vscode.postMessage({ type: 'pinBaseline' });
  });
  el('btnEval').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'evaluate', decision: el('decisionSelect').value, inputsJson: el('inputsArea').value });
  });
  el('btnDup').addEventListener('click', () => {
    el('variantArea').value = el('inputsArea').value;
    el('compareBox').classList.remove('hidden');
  });
  el('btnRunCompare').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'compare', mode: 'duplicate_and_compare', baselineJson: el('inputsArea').value, candidateJson: el('variantArea').value });
  });
  el('btnThresholdDiff').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'compare', mode: 'threshold_diff', baselineJson: el('inputsArea').value });
  });
  el('btnSaveCase').addEventListener('click', () => {
    vscode.postMessage({ type: 'saveReviewedCase', caseName: el('caseNameInput').value });
  });

  window.addEventListener('message', (event) => {
    const msg = event.data;
    if (msg.type === 'init') {
      el('title').textContent = 'Try This Decision — ' + (msg.modelName || msg.fileName);
      const sel = el('decisionSelect');
      sel.innerHTML = '<option value="">All decisions</option>' + (msg.decisions || []).map(d => '<option value="' + d + '">' + d + '</option>').join('');
      renderRequiredInputs(msg.requiredInputs);
      if (msg.hasPinnedBaseline) el('btnThresholdDiff').classList.remove('hidden');
    } else if (msg.type === 'decisionMeta') {
      renderRequiredInputs(msg.requiredInputs);
    } else if (msg.type === 'setInputs') {
      el('inputsArea').value = msg.inputsJson;
    } else if (msg.type === 'baselinePinned') {
      el('btnThresholdDiff').classList.remove('hidden');
    } else if (msg.type === 'error') {
      showError(msg.message);
    } else if (msg.type === 'evalResult') {
      const r = msg.result;
      if (!r.ok) {
        showError('Evaluation error (inputs preserved): ' + (r.error || 'Unknown error'));
        return;
      }
      clearError();
      el('resultsCard').classList.remove('hidden');
      el('resultsPre').textContent = JSON.stringify(r.results, null, 2);
      const nullBox = el('nullOriginsBox');
      if (r.nullOrigins && r.nullOrigins.length) {
        nullBox.classList.remove('hidden');
        nullBox.innerHTML = '<strong>Why is this null?</strong><ul>' + r.nullOrigins.map(n => '<li><b>' + n.decision + '</b> [' + n.reason + ']: ' + n.detail + '</li>').join('') + '</ul>';
      } else {
        nullBox.classList.add('hidden');
      }
      el('traceBody').innerHTML = (r.trace || []).map(t =>
        '<tr><td>' + t.decision + '</td><td>' + JSON.stringify(t.result) + '</td><td>' + (t.hitPolicy || '-') + '</td><td>' + JSON.stringify(t.matchedRuleIds) + '</td><td>' + JSON.stringify(t.selectedRuleIds) + '</td><td>' + (t.evaluatedDependencies || []).join(', ') + '</td></tr>'
      ).join('');
    } else if (msg.type === 'compareResult') {
      const r = msg.result;
      if (!r.ok) {
        showError('Comparison error (inputs preserved): ' + (r.error || 'Unknown error'));
        return;
      }
      clearError();
      el('deltaCard').classList.remove('hidden');
      el('deltaTitle').textContent = r.mode === 'threshold_diff' ? 'Threshold Diff (Pinned Baseline vs. Current Editor)' : 'Duplicate & Compare (Case A vs. Case B)';
      el('deltaBody').innerHTML = (r.deltas || []).map(d => {
        const status = d.outputChanged ? '<span class="delta-changed">OUTPUT_CHANGED</span>' : (d.traceChanged ? 'TRACE_CHANGED' : 'UNCHANGED');
        return '<tr><td>' + d.decision + '</td><td>' + JSON.stringify(d.baselineValue) + '</td><td>' + JSON.stringify(d.candidateValue) + '</td><td>' + JSON.stringify(d.baselineSelectedRules) + ' → ' + JSON.stringify(d.candidateSelectedRules) + '</td><td>' + status + '</td></tr>';
      }).join('');
    }
  });
</script>
</body>
</html>`;
}
