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

export interface TryDecisionCallbacks {
  evalDecision: (uri: string, decision: string | undefined, inputs: Record<string, any>) => Promise<EvaluateResponse>;
  compareScenario: (
    uri: string,
    baselineInputs: Record<string, any>,
    candidateInputs: Record<string, any> | undefined,
    baselineSource: string | undefined
  ) => Promise<CompareResponse>;
  inputSchema: (uri: string, decision: string | undefined) => Promise<any>;
  stepBoundary: (
    uri: string,
    baseInputs: Record<string, any>,
    fieldPath: string,
    start: string,
    end: string,
    step: string,
    decision: string | undefined
  ) => Promise<any>;
  sanitizePayload: (uri: string, payloadJson: string, caseId: string) => Promise<any>;
  explainOverlaps: (uri: string) => Promise<any>;
  counterfactual: (
    uri: string,
    inputs: Record<string, any>,
    decision: string,
    targetOutput: any,
    immutableFields: string[]
  ) => Promise<any>;
  traceReplay: (uri: string, inputs: Record<string, any>) => Promise<any>;
  updateRuleGutters: (uri: string, inputs: Record<string, any>) => Promise<void>;
}

const SESSION_STATE_KEY = "dmn.tryDecision.session.v1";

/**
 * Interactive "Try this decision" Webview controller (`R16-14` P0 + `R16-16..R16-20` P1).
 */
export class TryDecisionController implements vscode.Disposable {
  private panel: vscode.WebviewPanel | undefined;
  private currentDoc: vscode.TextDocument | undefined;
  private pinnedBaselineSource: string | undefined;
  private lastResult: EvaluateResponse | undefined;
  private lastInputs: Record<string, any> | undefined;

  constructor(
    private readonly callbacks: TryDecisionCallbacks,
    private readonly workspaceState: vscode.Memento,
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

    // Fetch initial model metadata + compiler-derived input schema + restore saved session
    const saved = this.workspaceState.get<{ uri?: string; decision?: string; inputsJson?: string }>(SESSION_STATE_KEY);
    const restoredDecision = saved?.uri === doc.uri.toString() ? saved.decision || "" : "";
    const restoredInputs = saved?.uri === doc.uri.toString() ? saved.inputsJson || "" : "";
    const [meta, schema] = await Promise.all([
      this.callbacks.evalDecision(doc.uri.toString(), restoredDecision || undefined, {}),
      this.callbacks.inputSchema(doc.uri.toString(), restoredDecision || undefined)
    ]);
    this.post({
      type: "init",
      fileName: doc.fileName,
      modelName: meta.modelName || doc.fileName,
      decisions: meta.decisions || [],
      selectedDecision: restoredDecision,
      restoredInputs,
      requiredInputs: meta.requiredInputs || [],
      schema: schema?.ok ? schema : null,
      hasPinnedBaseline: Boolean(this.pinnedBaselineSource)
    });
  }

  private saveSession(decision: string, inputsJson: string): void {
    if (!this.currentDoc) {
      return;
    }
    this.workspaceState.update(SESSION_STATE_KEY, {
      uri: this.currentDoc.uri.toString(),
      decision,
      inputsJson
    });
  }

  private async handleMessage(msg: any): Promise<void> {
    if (!this.currentDoc) {
      this.post({ type: "error", message: "No active .decision document selected." });
      return;
    }
    const uri = this.currentDoc.uri.toString();

    if (msg?.type === "selectDecision") {
      const [meta, schema] = await Promise.all([
        this.callbacks.evalDecision(uri, msg.decision || undefined, {}),
        this.callbacks.inputSchema(uri, msg.decision || undefined)
      ]);
      this.post({
        type: "decisionMeta",
        decision: msg.decision || "",
        requiredInputs: meta.requiredInputs || [],
        schema: schema?.ok ? schema : null
      });
      return;
    }

    if (msg?.type === "evaluate") {
      const rawJson = String(msg.inputsJson ?? "");
      this.saveSession(String(msg.decision || ""), rawJson);
      const parsed = parseInputsSafely(rawJson);
      if (!parsed.ok) {
        this.post({ type: "error", message: `Invalid input JSON (inputs preserved): ${parsed.error}` });
        return;
      }
      const res = await this.callbacks.evalDecision(uri, msg.decision || undefined, parsed.value);
      this.lastInputs = parsed.value;
      this.lastResult = res;
      this.post({ type: "evalResult", result: res });
      if (res.ok) {
        await this.callbacks.updateRuleGutters(uri, parsed.value);
      }
      return;
    }

    if (msg?.type === "stepBoundary") {
      const parsed = parseInputsSafely(String(msg.inputsJson ?? ""));
      if (!parsed.ok) {
        this.post({ type: "error", message: `Invalid base JSON (inputs preserved): ${parsed.error}` });
        return;
      }
      const res = await this.callbacks.stepBoundary(
        uri,
        parsed.value,
        String(msg.fieldPath || ""),
        String(msg.start || "0"),
        String(msg.end || "0"),
        String(msg.step || "1"),
        msg.decision || undefined
      );
      this.post({ type: "stepResult", result: res });
      return;
    }

    if (msg?.type === "sanitizePayload") {
      const res = await this.callbacks.sanitizePayload(uri, String(msg.inputsJson ?? "{}"), "sanitized-case-1");
      if (!res?.ok) {
        this.post({ type: "error", message: `Sanitize failed (inputs preserved): ${res?.error || "Unknown error"}` });
        return;
      }
      const firstInputs = res.fixture?.cases?.[0]?.inputs ?? {};
      const formatted = JSON.stringify(firstInputs, null, 2);
      this.saveSession(String(msg.decision || ""), formatted);
      this.post({
        type: "sanitized",
        inputsJson: formatted,
        redactedPaths: res.redactedPaths || [],
        floatWarnings: res.floatPrecisionWarnings || []
      });
      return;
    }

    if (msg?.type === "exportRedacted") {
      const res = await this.callbacks.sanitizePayload(uri, String(msg.inputsJson ?? "{}"), "exported-case-1");
      if (!res?.ok) {
        this.post({ type: "error", message: `Export failed: ${res?.error || "Unknown error"}` });
        return;
      }
      const report = {
        model: this.currentDoc.fileName,
        fixture: res.fixture,
        redactedPaths: res.redactedPaths || [],
        results: this.lastResult?.results ?? {}
      };
      await vscode.env.clipboard.writeText(JSON.stringify(report, null, 2));
      vscode.window.showInformationMessage(
        `Copied redacted case report to clipboard (${(res.redactedPaths || []).length} PII field(s) redacted).`
      );
      return;
    }

    if (msg?.type === "explainOverlaps") {
      const res = await this.callbacks.explainOverlaps(uri);
      this.post({ type: "overlapsResult", result: res });
      return;
    }

    if (msg?.type === "counterfactual") {
      const parsed = parseInputsSafely(String(msg.inputsJson ?? ""));
      if (!parsed.ok) {
        this.post({ type: "error", message: `Invalid input JSON (inputs preserved): ${parsed.error}` });
        return;
      }
      let desired: any;
      try {
        desired = JSON.parse(String(msg.targetOutputJson ?? "null"));
      } catch (err: any) {
        this.post({ type: "error", message: `Invalid target output JSON: ${err?.message ?? err}` });
        return;
      }
      const immutable = String(msg.immutableFields || "")
        .split(",")
        .map((s) => s.trim())
        .filter(Boolean);
      const res = await this.callbacks.counterfactual(uri, parsed.value, String(msg.decision || ""), desired, immutable);
      this.post({ type: "counterfactualResult", result: res });
      return;
    }

    if (msg?.type === "traceReplay") {
      const parsed = parseInputsSafely(String(msg.inputsJson ?? ""));
      if (!parsed.ok) {
        this.post({ type: "error", message: `Invalid input JSON (inputs preserved): ${parsed.error}` });
        return;
      }
      const res = await this.callbacks.traceReplay(uri, parsed.value);
      this.post({ type: "traceReplayResult", result: res });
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
        const extracted = extractFixtureCases(data);
        if (!extracted.ok) {
          this.post({ type: "error", message: extracted.error });
          return;
        }
        let chosen = extracted.cases[0];
        if (extracted.cases.length > 1) {
          const selection = await vscode.window.showQuickPick(
            extracted.cases.map((c, idx) => ({
              label: c.id || `Case ${idx + 1}`,
              description: c.description || "",
              caseData: c
            })),
            { placeHolder: "Select a fixture case to load into Inputs (JSON)" }
          );
          if (!selection) {
            return;
          }
          chosen = selection.caseData;
        }
        this.post({ type: "setInputs", inputsJson: JSON.stringify(chosen.inputs, null, 2) });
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
        const res = await this.callbacks.compareScenario(uri, baseParsed.value, baseParsed.value, this.pinnedBaselineSource);
        this.post({ type: "compareResult", result: res });
      } else {
        const candParsed = parseInputsSafely(String(msg.candidateJson ?? ""));
        if (!candParsed.ok) {
          this.post({ type: "error", message: `Invalid Case B JSON (inputs preserved): ${candParsed.error}` });
          return;
        }
        const res = await this.callbacks.compareScenario(uri, baseParsed.value, candParsed.value, undefined);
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

export interface ExtractedFixtureCase {
  id?: string;
  description?: string;
  inputs: Record<string, any>;
}

const FIXTURE_CASE_KEYS = new Set([
  "id",
  "description",
  "inputs",
  "decisions",
  "expected",
  "expectedError",
  "tags",
  "provenance"
]);

function isPlainObject(value: unknown): value is Record<string, any> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

export function extractFixtureCases(
  data: any
): { ok: true; cases: ExtractedFixtureCase[] } | { ok: false; error: string } {
  // 1. Unwrap exported redacted case report: { model, fixture: { schemaVersion, cases }, redactedPaths, results }
  if (isPlainObject(data) && isPlainObject(data.fixture)) {
    return extractFixtureCases(data.fixture);
  }

  // 2. Standard fixture/v1 (or any fixture container with a `cases` array)
  if (isPlainObject(data) && (typeof data.schemaVersion === "string" || Array.isArray(data.cases))) {
    if (!Array.isArray(data.cases) || data.cases.length === 0) {
      return { ok: false, error: "Selected fixture file does not contain any cases." };
    }
    const cases: ExtractedFixtureCase[] = [];
    for (const c of data.cases) {
      if (isPlainObject(c) && isPlainObject(c.inputs)) {
        cases.push({
          id: typeof c.id === "string" ? c.id : undefined,
          description: typeof c.description === "string" ? c.description : undefined,
          inputs: c.inputs
        });
      }
    }
    if (cases.length === 0) {
      return { ok: false, error: "Selected fixture file has no cases with a valid inputs object." };
    }
    return { ok: true, cases };
  }

  // 3. Legacy bare array of { id, inputs } cases
  if (Array.isArray(data)) {
    const cases: ExtractedFixtureCase[] = [];
    for (const c of data) {
      if (isPlainObject(c) && isPlainObject(c.inputs)) {
        cases.push({
          id: typeof c.id === "string" ? c.id : undefined,
          description: typeof c.description === "string" ? c.description : undefined,
          inputs: c.inputs
        });
      }
    }
    if (cases.length === 0) {
      return { ok: false, error: "Selected fixture array does not contain any cases with a valid inputs object." };
    }
    return { ok: true, cases };
  }

  // 4. Single fixture case object: { id?, inputs: { ... }, expected?, ... }
  if (
    isPlainObject(data) &&
    isPlainObject(data.inputs) &&
    Object.keys(data).every((k) => FIXTURE_CASE_KEYS.has(k))
  ) {
    return {
      ok: true,
      cases: [
        {
          id: typeof data.id === "string" ? data.id : undefined,
          description: typeof data.description === "string" ? data.description : undefined,
          inputs: data.inputs
        }
      ]
    };
  }

  // 5. Raw inputs JSON object
  if (isPlainObject(data)) {
    return { ok: true, cases: [{ inputs: data }] };
  }

  return { ok: false, error: "Selected fixture file does not contain a valid inputs object." };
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
    const entries = Object.entries(value).map(([k, v]) => `${JSON.stringify(k)}: ${toFeelLiteral(v)}`);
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
    lines.push(`  given ${JSON.stringify(k)} = ${toFeelLiteral(v)}`);
  }
  for (const [k, v] of Object.entries(results)) {
    lines.push(`  expect ${JSON.stringify(k)} = ${toFeelLiteral(v)}`);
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
    <button id="btnSanitize" class="secondary">Sanitize Payload</button>
    <button id="btnExportRedacted" class="secondary">Export Redacted</button>
    <button id="btnOverlaps" class="secondary">Explain Overlaps</button>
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
      <div>
        <button id="btnRunCompare">Run Side-by-Side Compare</button>
        <button id="btnCloseCompare" class="secondary">Close Compare</button>
      </div>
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
    <div class="row" style="justify-content:space-between;">
      <h3 id="deltaTitle" style="margin:0;">Scenario Comparison</h3>
      <button id="btnCloseDelta" class="secondary">Close</button>
    </div>
    <table>
      <thead><tr><th>Decision</th><th>Baseline</th><th>Candidate</th><th>Selected Rules</th><th>Status</th></tr></thead>
      <tbody id="deltaBody"></tbody>
    </table>
  </div>

  <div class="card">
    <h3>Exact-Decimal Boundary Stepper</h3>
    <div class="row">
      <input id="stepField" type="text" placeholder="Field path (e.g. Amount)" />
      <input id="stepStart" type="text" placeholder="Start (e.g. 9999.99)" style="width:110px;" />
      <input id="stepEnd" type="text" placeholder="End (e.g. 10000.01)" style="width:110px;" />
      <input id="stepInc" type="text" placeholder="Step (e.g. 0.01)" style="width:90px;" />
      <button id="btnStep" class="secondary">Step Threshold</button>
    </div>
    <div id="stepOutput" class="hidden">
      <div id="stepFlips"></div>
      <table>
        <thead><tr><th>Exact Value</th><th>Outputs</th><th>Selected Rules</th><th>Flip</th></tr></thead>
        <tbody id="stepBody"></tbody>
      </table>
    </div>
  </div>

  <div id="overlapsCard" class="card hidden">
    <h3>Hit-Policy Overlap Explainer</h3>
    <ul id="overlapsList"></ul>
  </div>

  <div class="card">
    <h3>Why Not...? (Bounded Counterfactual Search)</h3>
    <div class="row">
      <input id="cfTarget" type="text" placeholder='Desired JSON output (e.g. "AUTO_APPROVE")' style="min-width:220px;" />
      <input id="cfImmutable" type="text" placeholder="Immutable fields (comma-separated)" />
      <button id="btnCounterfactual" class="secondary">Find Counterfactual</button>
      <button id="btnTraceReplay" class="secondary">Record Trace Replay</button>
    </div>
    <div id="cfOutput" class="hidden"></div>
    <div id="replayBox" class="hidden" style="margin-top:8px;">
      <div class="row">
        <strong>Recorded Trace Replay (not live stepping):</strong>
        <button id="btnReplayPrev" class="secondary">◀ Prev</button>
        <span id="replayStepLabel">0 / 0</span>
        <button id="btnReplayNext" class="secondary">Next ▶</button>
      </div>
      <pre id="replayFramePre"></pre>
    </div>
  </div>

<script nonce="${nonce}">
  const vscode = acquireVsCodeApi();
  let requiredInputs = [];
  let currentSchema = null;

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
    if (currentSchema && currentSchema.exampleInputs) {
      return JSON.stringify(currentSchema.exampleInputs, null, 2);
    }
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
  el('btnCloseCompare').addEventListener('click', () => {
    el('compareBox').classList.add('hidden');
    el('deltaCard').classList.add('hidden');
  });
  el('btnCloseDelta').addEventListener('click', () => {
    el('deltaCard').classList.add('hidden');
  });
  el('btnThresholdDiff').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'compare', mode: 'threshold_diff', baselineJson: el('inputsArea').value });
  });
  el('btnSaveCase').addEventListener('click', () => {
    vscode.postMessage({ type: 'saveReviewedCase', caseName: el('caseNameInput').value });
  });
  el('btnSanitize').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'sanitizePayload', decision: el('decisionSelect').value, inputsJson: el('inputsArea').value });
  });
  el('btnExportRedacted').addEventListener('click', () => {
    vscode.postMessage({ type: 'exportRedacted', inputsJson: el('inputsArea').value });
  });
  el('btnOverlaps').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'explainOverlaps' });
  });
  let replayFrames = [];
  let replayIdx = 0;
  function renderReplayFrame() {
    if (!replayFrames.length) return;
    el('replayStepLabel').textContent = (replayIdx + 1) + ' / ' + replayFrames.length;
    el('replayFramePre').textContent = JSON.stringify(replayFrames[replayIdx], null, 2);
  }
  el('btnCounterfactual').addEventListener('click', () => {
    clearError();
    vscode.postMessage({
      type: 'counterfactual',
      decision: el('decisionSelect').value,
      inputsJson: el('inputsArea').value,
      targetOutputJson: el('cfTarget').value,
      immutableFields: el('cfImmutable').value
    });
  });
  el('btnTraceReplay').addEventListener('click', () => {
    clearError();
    vscode.postMessage({ type: 'traceReplay', inputsJson: el('inputsArea').value });
  });
  el('btnReplayPrev').addEventListener('click', () => {
    if (replayIdx > 0) { replayIdx--; renderReplayFrame(); }
  });
  el('btnReplayNext').addEventListener('click', () => {
    if (replayIdx + 1 < replayFrames.length) { replayIdx++; renderReplayFrame(); }
  });
  el('btnStep').addEventListener('click', () => {
    clearError();
    vscode.postMessage({
      type: 'stepBoundary',
      decision: el('decisionSelect').value,
      inputsJson: el('inputsArea').value,
      fieldPath: el('stepField').value,
      start: el('stepStart').value,
      end: el('stepEnd').value,
      step: el('stepInc').value
    });
  });

  window.addEventListener('message', (event) => {
    const msg = event.data;
    if (msg.type === 'init') {
      el('title').textContent = 'Try This Decision — ' + (msg.modelName || msg.fileName);
      const sel = el('decisionSelect');
      sel.innerHTML = '<option value="">All decisions</option>' + (msg.decisions || []).map(d => '<option value="' + d + '">' + d + '</option>').join('');
      if (msg.selectedDecision) sel.value = msg.selectedDecision;
      if (msg.restoredInputs) el('inputsArea').value = msg.restoredInputs;
      currentSchema = msg.schema || null;
      renderRequiredInputs(msg.requiredInputs);
      if (msg.hasPinnedBaseline) el('btnThresholdDiff').classList.remove('hidden');
    } else if (msg.type === 'decisionMeta') {
      currentSchema = msg.schema || null;
      renderRequiredInputs(msg.requiredInputs);
    } else if (msg.type === 'sanitized') {
      el('inputsArea').value = msg.inputsJson;
      if (msg.floatWarnings && msg.floatWarnings.length) {
        showError('Sanitized (PII redacted: ' + (msg.redactedPaths || []).length + '). Float precision warnings: ' + msg.floatWarnings.join('; '));
      }
    } else if (msg.type === 'stepResult') {
      const r = msg.result;
      if (!r || !r.ok) {
        showError('Boundary stepper error: ' + (r?.error || 'Unknown error'));
        return;
      }
      el('stepOutput').classList.remove('hidden');
      el('stepFlips').innerHTML = '<strong>Flip points:</strong> ' + ((r.flipValues && r.flipValues.length) ? r.flipValues.join(', ') : 'None in range');
      el('stepBody').innerHTML = (r.points || []).map(p =>
        '<tr><td>' + p.value + '</td><td>' + JSON.stringify(p.outputs) + '</td><td>' + JSON.stringify(p.selectedRules) + '</td><td>' + (p.outputFlipped ? '<span class="delta-changed">FLIP</span>' : '') + '</td></tr>'
      ).join('');
    } else if (msg.type === 'overlapsResult') {
      const r = msg.result;
      if (!r || !r.ok) {
        showError('Explain overlaps error: ' + (r?.error || 'Unknown error'));
        return;
      }
      el('overlapsCard').classList.remove('hidden');
      const list = r.overlaps || [];
      el('overlapsList').innerHTML = list.length
        ? list.map(o => '<li><b>' + o.decision + ' (' + o.hitPolicy + ')</b>: ' + o.explanation + ' — witness: <code>' + JSON.stringify(o.witnessInputs) + '</code></li>').join('')
        : '<li>No overlapping rule witnesses detected.</li>';
    } else if (msg.type === 'counterfactualResult') {
      const r = msg.result;
      el('cfOutput').classList.remove('hidden');
      el('cfOutput').innerHTML = '<strong>[' + (r?.status || 'ERROR') + ']</strong> ' + (r?.explanation || r?.error || '') +
        (r?.changedFields?.length ? ' <code>' + JSON.stringify(r.changedFields) + '</code>' : '');
    } else if (msg.type === 'traceReplayResult') {
      const r = msg.result;
      if (!r || !r.ok) {
        showError('Trace replay error: ' + (r?.error || 'Unknown error'));
        return;
      }
      replayFrames = r.frames || [];
      replayIdx = 0;
      el('replayBox').classList.remove('hidden');
      renderReplayFrame();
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
