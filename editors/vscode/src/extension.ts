import * as cp from "child_process";
import * as fs from "fs";
import * as path from "path";
import * as vscode from "vscode";
import { DrgGraph, DrgPreviewController } from "./drgPreview";
import { TryDecisionController } from "./tryDecisionPanel";

interface JsonRpcMessage {
  jsonrpc: "2.0";
  id?: number;
  method?: string;
  params?: any;
  result?: any;
  error?: { code: number; message: string };
}

/**
 * Thin zero-duplication LSP 3.17 stdio client + Test Explorer controller for
 * `.decision` models. All parsing, diagnostics, formatting, completion, and
 * inline test execution delegate 100% to the authoritative JVM `dmn-lsp` server.
 */
class DmnLspClient {
  private proc: cp.ChildProcessWithoutNullStreams | undefined;
  private nextId = 1;
  private pending = new Map<number, { resolve: (v: any) => void; reject: (e: any) => void }>();
  private buffer = Buffer.alloc(0);

  constructor(
    private readonly extensionPath: string,
    private readonly diagnostics: vscode.DiagnosticCollection,
    private readonly output: vscode.OutputChannel
  ) {}

  async start(): Promise<void> {
    const cfg = vscode.workspace.getConfiguration("dmn");
    const nativeBinary = (cfg.get<string>("serverBinary") || "").trim();
    const rootUri = vscode.workspace.workspaceFolders?.[0]?.uri.toString() ?? null;
    if (nativeBinary && fs.existsSync(nativeBinary)) {
      this.output.appendLine(`Starting native dmn-lsp: ${nativeBinary}`);
      this.proc = cp.spawn(nativeBinary, [], { stdio: ["pipe", "pipe", "pipe"] });
    } else {
      const javaExe = resolveJavaExecutable();
      const jarPath = resolveServerJar(this.extensionPath);
      if (!jarPath) {
        throw new Error(
          "dmn-lsp server JAR not found. Build it with `mvn -pl dmn-lsp -am package -DskipTests` or configure `dmn.serverJar` / `dmn.serverBinary`."
        );
      }
      const jvmArgs = cfg.get<string[]>("jvmArgs") || ["-Xmx256m"];
      this.output.appendLine(`Starting dmn-lsp: ${javaExe} ${jvmArgs.join(" ")} -jar ${jarPath}`);
      this.proc = cp.spawn(javaExe, [...jvmArgs, "-jar", jarPath], { stdio: ["pipe", "pipe", "pipe"] });
    }
    this.proc.stdout.on("data", (chunk: Buffer) => this.onData(chunk));
    this.proc.stderr.on("data", (chunk: Buffer) => this.output.append(chunk.toString("utf8")));
    this.proc.on("exit", (code) => {
      this.output.appendLine(`dmn-lsp exited with code ${code}`);
      this.rejectAllPending(new Error(`dmn-lsp exited unexpectedly with code ${code}`));
      this.proc = undefined;
    });
    await this.request("initialize", { processId: process.pid, rootUri, capabilities: {} });
    this.notify("initialized", {});
  }

  private rejectAllPending(err: Error): void {
    for (const { reject } of this.pending.values()) {
      reject(err);
    }
    this.pending.clear();
  }

  async stop(): Promise<void> {
    if (!this.proc) {
      return;
    }
    try {
      await this.request("shutdown", null);
      this.notify("exit", null);
    } catch {
      this.proc.kill();
    }
    this.proc = undefined;
  }

  request(method: string, params: any, token?: vscode.CancellationToken): Promise<any> {
    if (!this.proc || !this.proc.stdin.writable) {
      return Promise.reject(new Error("dmn-lsp server is not running"));
    }
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      if (token) {
        token.onCancellationRequested(() => {
          this.notify("$/cancelRequest", { id });
        });
      }
      this.send({ jsonrpc: "2.0", id, method, params });
    });
  }

  notify(method: string, params: any): void {
    this.send({ jsonrpc: "2.0", method, params });
  }

  private send(msg: JsonRpcMessage): void {
    if (!this.proc || !this.proc.stdin.writable) {
      return;
    }
    const body = Buffer.from(JSON.stringify(msg), "utf8");
    const header = Buffer.from(`Content-Length: ${body.length}\r\n\r\n`, "ascii");
    this.proc.stdin.write(Buffer.concat([header, body]));
  }

  private onData(chunk: Buffer): void {
    this.buffer = Buffer.concat([this.buffer, chunk]);
    while (true) {
      const headerEnd = this.buffer.indexOf("\r\n\r\n");
      if (headerEnd < 0) {
        return;
      }
      const headerText = this.buffer.slice(0, headerEnd).toString("ascii");
      const match = /Content-Length:\s*(\d+)/i.exec(headerText);
      if (!match) {
        this.buffer = this.buffer.slice(headerEnd + 4);
        continue;
      }
      const length = parseInt(match[1], 10);
      const total = headerEnd + 4 + length;
      if (this.buffer.length < total) {
        return;
      }
      const bodyText = this.buffer.slice(headerEnd + 4, total).toString("utf8");
      this.buffer = this.buffer.slice(total);
      try {
        this.handleMessage(JSON.parse(bodyText));
      } catch (err: any) {
        this.output.appendLine(`Failed to parse LSP message: ${err?.message ?? err}`);
      }
    }
  }

  private handleMessage(msg: JsonRpcMessage): void {
    if (msg.id !== undefined && this.pending.has(msg.id)) {
      const { resolve, reject } = this.pending.get(msg.id)!;
      this.pending.delete(msg.id);
      if (msg.error) {
        reject(new Error(msg.error.message));
      } else {
        resolve(msg.result);
      }
      return;
    }
    if (msg.method === "textDocument/publishDiagnostics" && msg.params) {
      const uri = vscode.Uri.parse(msg.params.uri);
      const diags: vscode.Diagnostic[] = (msg.params.diagnostics || []).map((d: any) => {
        const range = new vscode.Range(
          d.range.start.line,
          d.range.start.character,
          d.range.end.line,
          d.range.end.character
        );
        const severity =
          d.severity === 2
            ? vscode.DiagnosticSeverity.Warning
            : d.severity === 3
            ? vscode.DiagnosticSeverity.Information
            : vscode.DiagnosticSeverity.Error;
        const diag = new vscode.Diagnostic(range, d.message, severity);
        diag.code = d.code;
        diag.source = d.source || "dmn-lsp";
        return diag;
      });
      this.diagnostics.set(uri, diags);
    }
  }
}

function resolveJavaExecutable(): string {
  const configured = vscode.workspace.getConfiguration("dmn").get<string>("javaPath")?.trim();
  if (configured) {
    if (process.platform === "win32" && !configured.toLowerCase().endsWith(".exe") && fs.existsSync(`${configured}.exe`)) {
      return `${configured}.exe`;
    }
    return configured;
  }
  const javaHome = process.env.JAVA_HOME;
  if (javaHome) {
    const exe = path.join(javaHome, "bin", process.platform === "win32" ? "java.exe" : "java");
    if (fs.existsSync(exe)) {
      return exe;
    }
  }
  return "java";
}

function resolveServerJar(extensionPath: string): string | undefined {
  const configured = vscode.workspace.getConfiguration("dmn").get<string>("serverJar")?.trim();
  if (configured && fs.existsSync(configured)) {
    return configured;
  }
  const bundledDir = path.join(extensionPath, "server");
  if (fs.existsSync(bundledDir)) {
    const bundled = fs.readdirSync(bundledDir).find((f) => f.startsWith("dmn-lsp-") && f.endsWith("-server.jar"));
    if (bundled) {
      return path.join(bundledDir, bundled);
    }
  }
  for (const folder of vscode.workspace.workspaceFolders || []) {
    const targetDir = path.join(folder.uri.fsPath, "dmn-lsp", "target");
    if (fs.existsSync(targetDir)) {
      const match = fs.readdirSync(targetDir).find((f) => f.startsWith("dmn-lsp-") && f.endsWith("-server.jar"));
      if (match) {
        return path.join(targetDir, match);
      }
    }
  }
  return undefined;
}

let client: DmnLspClient | undefined;

export async function activate(context: vscode.ExtensionContext): Promise<void> {
  const diagnostics = vscode.languages.createDiagnosticCollection("dmn-decision");
  const output = vscode.window.createOutputChannel("DMN Language Server");
  context.subscriptions.push(diagnostics, output);

  client = new DmnLspClient(context.extensionPath, diagnostics, output);
  try {
    await client.start();
  } catch (e: any) {
    vscode.window.showWarningMessage(`DMN Language Server unavailable: ${e?.message ?? e}`);
    return;
  }

  const syncOpen = (doc: vscode.TextDocument) => {
    if (doc.languageId === "decision") {
      client?.notify("textDocument/didOpen", {
        textDocument: { uri: doc.uri.toString(), languageId: "decision", version: doc.version, text: doc.getText() }
      });
    }
  };
  vscode.workspace.textDocuments.forEach(syncOpen);

  const drgPreview = new DrgPreviewController(
    async (uri: string): Promise<DrgGraph | null> => {
      return (await client?.request("dmn/drgGraph", { textDocument: { uri } })) ?? null;
    },
    output
  );
  const winningGutter = vscode.window.createTextEditorDecorationType({
    after: { contentText: " ✓", color: new vscode.ThemeColor("charts.green"), fontWeight: "600" }
  });
  const shadowedGutter = vscode.window.createTextEditorDecorationType({
    after: { contentText: " ⊘ shadowed", color: new vscode.ThemeColor("charts.orange") }
  });
  const preflightDiags = vscode.languages.createDiagnosticCollection("dmn-preflight");
  context.subscriptions.push(winningGutter, shadowedGutter, preflightDiags);

  const runPreflightForDoc = async (doc: vscode.TextDocument) => {
    if (doc.languageId !== "decision") {
      return;
    }
    const target = (vscode.workspace.getConfiguration("dmn").get<string>("targetProfile") || "").trim();
    if (!target) {
      preflightDiags.delete(doc.uri);
      return;
    }
    try {
      const res = await client?.request("dmn/targetPreflight", {
        textDocument: { uri: doc.uri.toString() },
        target
      });
      const warns: vscode.Diagnostic[] = (res?.warnings || []).map((w: any) => {
        const d = new vscode.Diagnostic(
          new vscode.Range(0, 0, 0, 1),
          `[${w.target}] ${w.message}`,
          vscode.DiagnosticSeverity.Warning
        );
        d.code = w.code;
        d.source = "dmn-preflight";
        return d;
      });
      preflightDiags.set(doc.uri, warns);
    } catch (err: any) {
      output.appendLine(`Preflight error: ${err?.message ?? err}`);
    }
  };

  const applyRuleGutters = async (uriStr: string, inputs: Record<string, any>) => {
    const editor = vscode.window.visibleTextEditors.find((e) => e.document.uri.toString() === uriStr);
    if (!editor) {
      return;
    }
    try {
      const cov = await client?.request("dmn/ruleCoverage", {
        textDocument: { uri: uriStr },
        cases: [inputs]
      });
      const winOpts: vscode.DecorationOptions[] = [];
      const shadOpts: vscode.DecorationOptions[] = [];
      for (const m of cov?.markers || []) {
        const line = editor.document.lineAt(Math.min(m.line, editor.document.lineCount - 1));
        const range = new vscode.Range(line.range.end, line.range.end);
        if (m.status === "WINNING") {
          winOpts.push({ range, hoverMessage: `Decision ${m.decision} rule #${m.ruleIndex} selected (${m.selectedCount}×)` });
        } else if (m.status === "SHADOWED") {
          shadOpts.push({ range, hoverMessage: `Decision ${m.decision} rule #${m.ruleIndex} matched but shadowed` });
        }
      }
      editor.setDecorations(winningGutter, winOpts);
      editor.setDecorations(shadowedGutter, shadOpts);
    } catch (err: any) {
      output.appendLine(`Gutter update error: ${err?.message ?? err}`);
    }
  };

  const tryDecision = new TryDecisionController(
    {
      evalDecision: async (uri, decision, inputs) =>
        (await client?.request("dmn/evaluateDecision", { textDocument: { uri }, decision, inputs })) ?? {
          ok: false,
          error: "dmn-lsp not connected"
        },
      compareScenario: async (uri, baselineInputs, candidateInputs, baselineSource) =>
        (await client?.request("dmn/compareScenario", {
          textDocument: { uri },
          baselineInputs,
          candidateInputs,
          baselineSource
        })) ?? { ok: false, error: "dmn-lsp not connected" },
      inputSchema: async (uri, decision) =>
        (await client?.request("dmn/inputSchema", { textDocument: { uri }, decision })) ?? { ok: false },
      stepBoundary: async (uri, baseInputs, fieldPath, start, end, step, decision) =>
        (await client?.request("dmn/stepBoundary", {
          textDocument: { uri },
          baseInputs,
          fieldPath,
          start,
          end,
          step,
          decision
        })) ?? { ok: false, error: "dmn-lsp not connected" },
      sanitizePayload: async (uri, payloadJson, caseId) =>
        (await client?.request("dmn/sanitizePayload", { textDocument: { uri }, payloadJson, caseId })) ?? {
          ok: false,
          error: "dmn-lsp not connected"
        },
      explainOverlaps: async (uri) =>
        (await client?.request("dmn/explainOverlaps", { textDocument: { uri } })) ?? { ok: false, overlaps: [] },
      counterfactual: async (uri, inputs, decision, targetOutput, immutableFields) =>
        (await client?.request("dmn/counterfactual", {
          textDocument: { uri },
          inputs,
          decision,
          targetOutput,
          immutableFields
        })) ?? { ok: false, error: "dmn-lsp not connected" },
      traceReplay: async (uri, inputs) =>
        (await client?.request("dmn/traceReplay", { textDocument: { uri }, inputs })) ?? {
          ok: false,
          error: "dmn-lsp not connected"
        },
      updateRuleGutters: applyRuleGutters
    },
    context.workspaceState,
    output
  );
  context.subscriptions.push(drgPreview, tryDecision);
  vscode.workspace.textDocuments.forEach((d) => void runPreflightForDoc(d));

  context.subscriptions.push(
    vscode.workspace.onDidOpenTextDocument(syncOpen),
    vscode.workspace.onDidChangeTextDocument((e) => {
      if (e.document.languageId === "decision") {
        client?.notify("textDocument/didChange", {
          textDocument: { uri: e.document.uri.toString(), version: e.document.version },
          contentChanges: [{ text: e.document.getText() }]
        });
        drgPreview.scheduleRefresh(e.document.uri.toString());
        void runPreflightForDoc(e.document);
      }
    }),
    vscode.window.onDidChangeActiveTextEditor((editor) => {
      if (editor?.document.languageId === "decision") {
        drgPreview.scheduleRefresh(editor.document.uri.toString());
      }
    }),
    vscode.workspace.onDidCloseTextDocument((doc) => {
      if (doc.languageId === "decision") {
        client?.notify("textDocument/didClose", { textDocument: { uri: doc.uri.toString() } });
      }
    }),
    vscode.languages.registerHoverProvider("decision", {
      async provideHover(doc, pos, token) {
        const res = await client?.request(
          "textDocument/hover",
          {
            textDocument: { uri: doc.uri.toString() },
            position: { line: pos.line, character: pos.character }
          },
          token
        );
        if (!res?.contents?.value) {
          return undefined;
        }
        const md = new vscode.MarkdownString(res.contents.value);
        const range = res.range
          ? new vscode.Range(res.range.start.line, res.range.start.character, res.range.end.line, res.range.end.character)
          : undefined;
        return new vscode.Hover(md, range);
      }
    }),
    vscode.languages.registerDefinitionProvider("decision", {
      async provideDefinition(doc, pos, token) {
        const res = await client?.request(
          "textDocument/definition",
          {
            textDocument: { uri: doc.uri.toString() },
            position: { line: pos.line, character: pos.character }
          },
          token
        );
        if (!res?.uri || !res?.range) {
          return undefined;
        }
        return new vscode.Location(
          vscode.Uri.parse(res.uri),
          new vscode.Range(res.range.start.line, res.range.start.character, res.range.end.line, res.range.end.character)
        );
      }
    }),
    vscode.languages.registerSignatureHelpProvider(
      "decision",
      {
        async provideSignatureHelp(doc, pos, token) {
          const res = await client?.request(
            "textDocument/signatureHelp",
            { textDocument: { uri: doc.uri.toString() }, position: { line: pos.line, character: pos.character } },
            token
          );
          if (!res || !Array.isArray(res.signatures) || res.signatures.length === 0) {
            return undefined;
          }
          const help = new vscode.SignatureHelp();
          help.activeSignature = Number(res.activeSignature || 0);
          help.activeParameter = Number(res.activeParameter || 0);
          help.signatures = res.signatures.map((s: any) => {
            const info = new vscode.SignatureInformation(String(s.label || ""));
            info.parameters = (s.parameters || []).map((p: any) => new vscode.ParameterInformation(String(p.label || "")));
            return info;
          });
          return help;
        }
      },
      "(",
      ","
    ),
    vscode.languages.registerReferenceProvider("decision", {
      async provideReferences(doc, pos, _ctx, token) {
        const res = await client?.request(
          "textDocument/references",
          { textDocument: { uri: doc.uri.toString() }, position: { line: pos.line, character: pos.character } },
          token
        );
        return (res || []).map(
          (loc: any) =>
            new vscode.Location(
              vscode.Uri.parse(loc.uri),
              new vscode.Range(loc.range.start.line, loc.range.start.character, loc.range.end.line, loc.range.end.character)
            )
        );
      }
    }),
    vscode.languages.registerRenameProvider("decision", {
      async provideRenameEdits(doc, pos, newName, token) {
        const res = await client?.request(
          "textDocument/rename",
          {
            textDocument: { uri: doc.uri.toString() },
            position: { line: pos.line, character: pos.character },
            newName
          },
          token
        );
        if (!res?.changes) {
          return undefined;
        }
        const edit = new vscode.WorkspaceEdit();
        for (const [uriStr, textEdits] of Object.entries<any[]>(res.changes)) {
          const uri = vscode.Uri.parse(uriStr);
          for (const te of textEdits || []) {
            edit.replace(
              uri,
              new vscode.Range(te.range.start.line, te.range.start.character, te.range.end.line, te.range.end.character),
              String(te.newText ?? "")
            );
          }
        }
        return edit;
      }
    }),
    vscode.languages.registerCodeActionsProvider("decision", {
      async provideCodeActions(doc, _range, ctx, token) {
        const diags = ctx.diagnostics.map((d) => ({
          code: typeof d.code === "object" ? String(d.code.value) : String(d.code ?? ""),
          message: d.message
        }));
        const res = await client?.request(
          "textDocument/codeAction",
          { textDocument: { uri: doc.uri.toString() }, context: { diagnostics: diags } },
          token
        );
        return (res || []).map((a: any) => {
          const act = new vscode.CodeAction(String(a.title || "Quick Fix"), vscode.CodeActionKind.QuickFix);
          if (a.edit?.changes) {
            const wsEdit = new vscode.WorkspaceEdit();
            for (const [uriStr, textEdits] of Object.entries<any[]>(a.edit.changes)) {
              const uri = vscode.Uri.parse(uriStr);
              for (const te of textEdits || []) {
                wsEdit.replace(
                  uri,
                  new vscode.Range(
                    te.range.start.line,
                    te.range.start.character,
                    te.range.end.line,
                    te.range.end.character
                  ),
                  String(te.newText ?? "")
                );
              }
            }
            act.edit = wsEdit;
          }
          return act;
        });
      }
    }),
    vscode.languages.registerDocumentFormattingEditProvider("decision", {
      async provideDocumentFormattingEdits(doc, _opts, token) {
        const edits = await client?.request(
          "textDocument/formatting",
          { textDocument: { uri: doc.uri.toString() } },
          token
        );
        return (edits || []).map(
          (e: any) =>
            new vscode.TextEdit(
              new vscode.Range(e.range.start.line, e.range.start.character, e.range.end.line, e.range.end.character),
              e.newText
            )
        );
      }
    }),
    vscode.languages.registerCompletionItemProvider(
      "decision",
      {
        async provideCompletionItems(doc, pos, token) {
          const items = await client?.request(
            "textDocument/completion",
            {
              textDocument: { uri: doc.uri.toString() },
              position: { line: pos.line, character: pos.character }
            },
            token
          );
          return (items || []).map((i: any) => {
            // LSP CompletionItemKind is 1-based; vscode.CompletionItemKind is 0-based.
            const kind = typeof i.kind === "number" ? Math.max(0, i.kind - 1) : undefined;
            const ci = new vscode.CompletionItem(i.label, kind);
            ci.detail = i.detail;
            return ci;
          });
        }
      },
      "."
    ),
    vscode.languages.registerDocumentSymbolProvider("decision", {
      async provideDocumentSymbols(doc, token) {
        const raw = await client?.request(
          "textDocument/documentSymbol",
          { textDocument: { uri: doc.uri.toString() } },
          token
        );
        const toSymbol = (s: any): vscode.DocumentSymbol => {
          const r = new vscode.Range(
            s.range.start.line,
            s.range.start.character,
            s.range.end.line,
            s.range.end.character
          );
          const sym = new vscode.DocumentSymbol(
            s.name,
            s.detail || "",
            Math.max(0, (s.kind ?? 13) - 1),
            r,
            r
          );
          if (Array.isArray(s.children)) {
            sym.children = s.children.map(toSymbol);
          }
          return sym;
        };
        return (raw || []).map(toSymbol);
      }
    }),
    vscode.languages.registerCodeLensProvider("decision", {
      async provideCodeLenses(doc, token) {
        const raw = await client?.request(
          "textDocument/codeLens",
          { textDocument: { uri: doc.uri.toString() } },
          token
        );
        return (raw || []).map((l: any) => {
          const r = new vscode.Range(
            l.range.start.line,
            l.range.start.character,
            l.range.end.line,
            l.range.end.character
          );
          return new vscode.CodeLens(r, l.command);
        });
      }
    })
  );

  // VS Code Test Explorer integration delegating to `dmn.runTests`
  const testController = vscode.tests.createTestController("dmnDecisionTests", "DMN Decision Tests");
  context.subscriptions.push(testController);

  const runHandler = async (request: vscode.TestRunRequest, explicitUriStr?: string) => {
    const run = testController.createTestRun(request);
    const includedNames = new Set<string>();
    const targetUris = new Map<string, vscode.Uri>();
    if (explicitUriStr) {
      const parsed = vscode.Uri.parse(explicitUriStr);
      targetUris.set(explicitUriStr, parsed);
    } else if (request.include && request.include.length > 0) {
      for (const item of request.include) {
        if (item.uri) {
          targetUris.set(item.uri.toString(), item.uri);
        }
        includedNames.add(item.id);
      }
    } else {
      const activeDoc = vscode.window.activeTextEditor?.document;
      if (activeDoc && activeDoc.languageId === "decision") {
        targetUris.set(activeDoc.uri.toString(), activeDoc.uri);
      }
    }
    if (targetUris.size === 0) {
      run.end();
      vscode.window.showWarningMessage("Open a .decision file to run inline tests.");
      return;
    }
    let totalPassed = 0;
    let totalFailed = 0;
    let hadError = false;
    for (const [uriStr, uri] of targetUris.entries()) {
      try {
        const res = await client?.request("workspace/executeCommand", {
          command: "dmn.runTests",
          arguments: [uriStr]
        });
        const seenIds = new Set<string>();
        for (const r of res?.results || []) {
          const id = `${uriStr}::${r.testName}`;
          seenIds.add(id);
          let item = testController.items.get(id);
          if (!item) {
            item = testController.createTestItem(id, r.testName, uri);
            item.range = new vscode.Range(r.line || 0, 0, r.line || 0, 1);
            testController.items.add(item);
          }
          if (includedNames.size > 0 && !includedNames.has(id)) {
            continue;
          }
          if (r.passed) {
            totalPassed++;
            run.passed(item);
          } else {
            totalFailed++;
            run.failed(item, new vscode.TestMessage((r.failures || []).join("\n")));
          }
        }
        // Prune stale test items for this document
        if (includedNames.size === 0) {
          const toDelete: string[] = [];
          testController.items.forEach((existing) => {
            if (existing.id.startsWith(`${uriStr}::`) && !seenIds.has(existing.id)) {
              toDelete.push(existing.id);
            }
          });
          for (const id of toDelete) {
            testController.items.delete(id);
          }
        }
      } catch (err: any) {
        hadError = true;
        const msg = err?.message ?? String(err);
        output.appendLine(`dmn.runTests error: ${msg}`);
        output.show(true);
        vscode.window.showErrorMessage(`DMN Run Tests failed: ${msg}`);
      }
    }
    run.end();
    if (!hadError) {
      const total = totalPassed + totalFailed;
      if (total === 0) {
        vscode.window.showInformationMessage("DMN Tests: No inline test blocks found in this .decision file.");
      } else if (totalFailed === 0) {
        vscode.window.showInformationMessage(`DMN Tests: ${totalPassed}/${total} passed.`);
      } else {
        vscode.window.showErrorMessage(`DMN Tests: ${totalPassed}/${total} passed, ${totalFailed} failed — see Test Explorer.`);
      }
    }
  };

  testController.createRunProfile("Run DMN Tests", vscode.TestRunProfileKind.Run, (req) => runHandler(req), true);
  context.subscriptions.push(
    vscode.commands.registerCommand("dmn.restartServer", async () => {
      await client?.stop();
      await client?.start();
      for (const doc of vscode.workspace.textDocuments) {
        if (doc.languageId === "decision") {
          client?.notify("textDocument/didOpen", {
            textDocument: { uri: doc.uri.toString(), languageId: "decision", version: doc.version, text: doc.getText() }
          });
        }
      }
      vscode.window.showInformationMessage("DMN language server restarted.");
    }),
    vscode.commands.registerCommand("dmn.tryDecision", async () => {
      const doc = vscode.window.activeTextEditor?.document;
      if (!doc || doc.languageId !== "decision") {
        vscode.window.showWarningMessage("Open a .decision file to try a decision.");
        return;
      }
      await tryDecision.show(doc);
    }),
    vscode.commands.registerCommand("dmn.proveTableHealth", async (argUri?: string, decisionName?: string) => {
      const editor = vscode.window.activeTextEditor;
      const doc = editor?.document;
      const uri = typeof argUri === "string" && argUri.length > 0 ? argUri : doc?.uri.toString();
      if (!uri) {
        vscode.window.showWarningMessage("Open a .decision file to prove decision-table health.");
        return;
      }
      const params: Record<string, unknown> = { textDocument: { uri } };
      if (typeof decisionName === "string" && decisionName.length > 0) {
        params.decision = decisionName;
      }
      const res = await client?.request("dmn/proveTableHealth", params);
      if (!res?.ok) {
        vscode.window.showWarningMessage(String(res?.error || "Table health proof unavailable."));
        return;
      }
      const tables: any[] = res.tables || [];
      const summaryLines = tables.map((t) => {
        const gaps = (t.gapWitnesses || []).length;
        const overlaps = (t.overlapWitnesses || []).length;
        const dead = (t.deadRules || []).length;
        const badge = t.healthy ? "HEALTHY" : "ISSUES FOUND";
        return `${t.decision} (${t.hitPolicy}): ${badge} — complete=${t.completenessStatus}, gaps=${gaps}, overlaps=${overlaps}, deadRules=${dead} (${t.solveTimeMs}ms)`;
      });
      const summary = summaryLines.join(" | ") || "No decision tables found.";
      const rendered: string = typeof res.renderedWitnessTests === "string" ? res.renderedWitnessTests : "";
      if (rendered.length > 0 && editor && doc && doc.uri.toString() === uri) {
        const choice = await vscode.window.showInformationMessage(summary, "Insert Witness Tests");
        if (choice === "Insert Witness Tests") {
          const endPos = doc.lineAt(doc.lineCount - 1).range.end;
          await editor.edit((eb) => eb.insert(endPos, "\n" + rendered + "\n"));
        }
      } else {
        vscode.window.showInformationMessage(summary);
      }
    }),
    vscode.commands.registerCommand("dmn.explainOverlaps", async () => {
      const doc = vscode.window.activeTextEditor?.document;
      if (!doc || doc.languageId !== "decision") {
        vscode.window.showWarningMessage("Open a .decision file to explain hit-policy overlaps.");
        return;
      }
      const res = await client?.request("dmn/explainOverlaps", { textDocument: { uri: doc.uri.toString() } });
      const overlaps: any[] = res?.overlaps || [];
      if (overlaps.length === 0) {
        vscode.window.showInformationMessage("No overlapping rule witnesses detected in synthesized scenarios.");
      } else {
        const picked = await vscode.window.showQuickPick(
          overlaps.map((o) => ({
            label: `${o.decision} (${o.hitPolicy}): rules ${JSON.stringify(o.matchedRuleIds)}`,
            detail: o.explanation
          })),
          { placeHolder: "Detected hit-policy overlaps (FIRST vs. UNIQUE)" }
        );
        if (picked) {
          vscode.window.showInformationMessage(picked.detail || picked.label);
        }
      }
    }),
    vscode.commands.registerCommand("dmn.searchDecisionSymbols", async () => {
      const doc = vscode.window.activeTextEditor?.document;
      if (!doc || doc.languageId !== "decision") {
        vscode.window.showWarningMessage("Open a .decision file to search its decisions, inputs, and tests.");
        return;
      }
      const symbols: any[] =
        (await client?.request("textDocument/documentSymbol", { textDocument: { uri: doc.uri.toString() } })) || [];
      const picked = await vscode.window.showQuickPick(
        symbols.map((s) => ({
          label: String(s.name || ""),
          description: String(s.detail || ""),
          range: s.selectionRange || s.range
        })),
        { placeHolder: "Jump to decision, input, BKM, type, or test..." }
      );
      if (picked?.range && vscode.window.activeTextEditor) {
        const pos = new vscode.Position(picked.range.start.line, picked.range.start.character);
        vscode.window.activeTextEditor.selection = new vscode.Selection(pos, pos);
        vscode.window.activeTextEditor.revealRange(new vscode.Range(pos, pos), vscode.TextEditorRevealType.InCenter);
      }
    }),
    vscode.commands.registerCommand("dmn.runTests", (uriStr?: string) =>
      runHandler(new vscode.TestRunRequest(), typeof uriStr === "string" ? uriStr : undefined)
    ),
    vscode.commands.registerCommand("dmn.showDrgPreview", async () => {
      const doc = vscode.window.activeTextEditor?.document;
      if (!doc || doc.languageId !== "decision") {
        vscode.window.showWarningMessage("Open a .decision file to view its Decision Graph (DRG).");
        return;
      }
      await drgPreview.show(doc);
    }),
    vscode.commands.registerCommand("dmn.compileDmnIr", async () => {
      const doc = vscode.window.activeTextEditor?.document;
      if (!doc || doc.languageId !== "decision") {
        vscode.window.showWarningMessage("Open a .decision file to compile to DMNIR v1.");
        return;
      }
      try {
        const res = await client?.request("workspace/executeCommand", {
          command: "dmn.compileDmnIr",
          arguments: [doc.uri.toString()]
        });
        vscode.window.showInformationMessage(
          `Compiled DMNIR v1: ${path.basename(res.outputPath)} (${res.bytes} bytes, sha256=${String(res.sha256).slice(0, 12)}…)`
        );
      } catch (err: any) {
        vscode.window.showErrorMessage(`DMNIR compile failed: ${err?.message ?? err}`);
      }
    }),
    vscode.commands.registerCommand("dmn.exportDmnXml", async () => {
      const doc = vscode.window.activeTextEditor?.document;
      if (!doc || doc.languageId !== "decision") {
        vscode.window.showWarningMessage("Open a .decision file to export to DMN XML.");
        return;
      }
      const picked = await vscode.window.showQuickPick(
        [
          { label: "1.6", description: "DMN 1.6 (Default)" },
          { label: "1.5", description: "DMN 1.5" },
          { label: "1.3", description: "DMN 1.3" }
        ],
        { placeHolder: "Select target DMN XML specification version" }
      );
      if (!picked) {
        return;
      }
      try {
        const res = await client?.request("workspace/executeCommand", {
          command: "dmn.exportDmnXml",
          arguments: [doc.uri.toString(), null, picked.label]
        });
        const count = Array.isArray(res.files) ? res.files.length : 0;
        vscode.window.showInformationMessage(
          `Exported ${count} DMN ${picked.label} XML file(s) to ${res.outDir} (root: ${res.rootDocument})`
        );
      } catch (err: any) {
        vscode.window.showErrorMessage(`DMN XML export failed: ${err?.message ?? err}`);
      }
    }),
    vscode.commands.registerCommand("dmn.convertToDecision", async (resourceUri?: vscode.Uri) => {
      let targetUri: vscode.Uri | undefined = resourceUri;
      if (!targetUri) {
        const activeUri = vscode.window.activeTextEditor?.document.uri;
        const activeLower = activeUri?.fsPath.toLowerCase() ?? "";
        if (activeUri && (activeLower.endsWith(".dmn") || activeLower.endsWith(".xml") || activeLower.endsWith(".dmnir"))) {
          targetUri = activeUri;
        }
      }
      if (!targetUri) {
        const picked = await vscode.window.showOpenDialog({
          canSelectMany: false,
          openLabel: "Convert to .decision",
          filters: { "DMN / DMNIR Models": ["dmn", "dmnir", "xml"] }
        });
        targetUri = picked?.[0];
      }
      if (!targetUri) {
        return;
      }
      try {
        const res = await client?.request("workspace/executeCommand", {
          command: "dmn.convertToDecision",
          arguments: [targetUri.toString()]
        });
        const outputPath = String(res?.outputPath || "");
        const count = Array.isArray(res?.files) ? res.files.length : 1;
        if (outputPath && fs.existsSync(outputPath)) {
          const opened = await vscode.workspace.openTextDocument(vscode.Uri.file(outputPath));
          await vscode.window.showTextDocument(opened);
        }
        vscode.window.showInformationMessage(
          `Converted ${res?.sourceKind || "model"} to ${count} .decision file(s): ${path.basename(outputPath)}`
        );
      } catch (err: any) {
        vscode.window.showErrorMessage(`Convert to .decision failed: ${err?.message ?? err}`);
      }
    }),
    vscode.commands.registerCommand("dmn.previewTargetCode", async () => {
      const doc = vscode.window.activeTextEditor?.document;
      if (!doc || doc.languageId !== "decision") {
        vscode.window.showWarningMessage("Open a .decision file to preview generated KQL / Spark SQL / Flink SQL.");
        return;
      }
      const panel = vscode.window.createWebviewPanel(
        "dmnTargetPreview",
        `DMN Preview: ${path.basename(doc.fileName)}`,
        vscode.ViewColumn.Beside,
        { enableScripts: true }
      );
      let activeTarget = "kql";
      let activeMode = "tabular";

      const renderPreview = async () => {
        try {
          const res = await client?.request("dmn/previewTarget", {
            textDocument: { uri: doc.uri.toString() },
            target: activeTarget,
            mode: activeMode
          });
          const preflight = res?.preflight;
          const badge = preflight
            ? preflight.compatible
              ? `<span style="color:#22c55e;">Preflight OK</span>`
              : `<span style="color:#f59e0b;">Preflight: ${preflight.warningCount ?? 0} warning(s)</span>`
            : "";
          const codeText = String(res?.ok && res?.code ? res.code : res?.error || "No preview available.");
          const escaped = codeText
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;");
          panel.webview.html = `<!doctype html>
<html><head><meta charset="utf-8"><style>
body { font-family: var(--vscode-font-family); color: var(--vscode-foreground); background: var(--vscode-editor-background); padding: 12px; margin: 0; }
.bar { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; justify-content: space-between; margin-bottom: 10px; }
button { padding: 4px 10px; border-radius: 4px; border: 1px solid var(--vscode-panel-border); background: var(--vscode-button-secondaryBackground); color: var(--vscode-button-secondaryForeground); cursor: pointer; }
button.active { background: var(--vscode-button-background); color: var(--vscode-button-foreground); }
pre { padding: 10px; border-radius: 6px; border: 1px solid var(--vscode-panel-border); background: var(--vscode-textCodeBlock-background); overflow: auto; font-family: var(--vscode-editor-font-family); font-size: 12px; white-space: pre; }
</style></head><body>
<div class="bar">
  <div>
    <button class="${activeTarget === "kql" ? "active" : ""}" onclick="pick('kql')">Microsoft KQL</button>
    <button class="${activeTarget === "sparksql" ? "active" : ""}" onclick="pick('sparksql')">Spark SQL</button>
    <button class="${activeTarget === "flinksql" ? "active" : ""}" onclick="pick('flinksql')">Flink SQL</button>
  </div>
  <div>${badge} <button onclick="copyCode()">Copy</button></div>
</div>
<pre id="code">${escaped}</pre>
<script>
const vscode = acquireVsCodeApi();
function pick(target) { vscode.postMessage({ type: 'target', target }); }
function copyCode() { navigator.clipboard.writeText(document.getElementById('code').textContent || ''); }
</script></body></html>`;
        } catch (err: any) {
          panel.webview.html = `<pre>Preview failed: ${String(err?.message ?? err)}</pre>`;
        }
      };

      panel.webview.onDidReceiveMessage(async (msg) => {
        if (msg?.type === "target" && typeof msg.target === "string") {
          activeTarget = msg.target;
          await renderPreview();
        }
      });

      const saveSub = vscode.workspace.onDidSaveTextDocument(async (saved) => {
        if (saved.uri.toString() === doc.uri.toString()) {
          await renderPreview();
        }
      });
      panel.onDidDispose(() => saveSub.dispose());

      await renderPreview();
    })
  );
}

export async function deactivate(): Promise<void> {
  await client?.stop();
}
