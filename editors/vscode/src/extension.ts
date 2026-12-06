import * as cp from "child_process";
import * as fs from "fs";
import * as path from "path";
import * as vscode from "vscode";
import { DrgGraph, DrgPreviewController } from "./drgPreview";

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
    const javaExe = resolveJavaExecutable();
    const jarPath = resolveServerJar(this.extensionPath);
    if (!jarPath) {
      throw new Error(
        "dmn-lsp server JAR not found. Build it with `mvn -pl dmn-lsp -am package -DskipTests` or configure `dmn.serverJar`."
      );
    }
    this.output.appendLine(`Starting dmn-lsp: ${javaExe} -jar ${jarPath}`);
    this.proc = cp.spawn(javaExe, ["-Xmx256m", "-jar", jarPath], { stdio: ["pipe", "pipe", "pipe"] });
    this.proc.stdout.on("data", (chunk: Buffer) => this.onData(chunk));
    this.proc.stderr.on("data", (chunk: Buffer) => this.output.append(chunk.toString("utf8")));
    this.proc.on("exit", (code) => this.output.appendLine(`dmn-lsp exited with code ${code}`));
    await this.request("initialize", { processId: process.pid, rootUri: null, capabilities: {} });
    this.notify("initialized", {});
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
      this.handleMessage(JSON.parse(bodyText));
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
  context.subscriptions.push(drgPreview);

  context.subscriptions.push(
    vscode.workspace.onDidOpenTextDocument(syncOpen),
    vscode.workspace.onDidChangeTextDocument((e) => {
      if (e.document.languageId === "decision") {
        client?.notify("textDocument/didChange", {
          textDocument: { uri: e.document.uri.toString(), version: e.document.version },
          contentChanges: [{ text: e.document.getText() }]
        });
        drgPreview.scheduleRefresh(e.document.uri.toString());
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
            const ci = new vscode.CompletionItem(i.label, i.kind);
            ci.detail = i.detail;
            return ci;
          });
        }
      },
      "."
    )
  );

  // VS Code Test Explorer integration delegating to `dmn.runTests`
  const testController = vscode.tests.createTestController("dmnDecisionTests", "DMN Decision Tests");
  context.subscriptions.push(testController);

  const runHandler = async (request: vscode.TestRunRequest) => {
    const run = testController.createTestRun(request);
    const activeDoc = vscode.window.activeTextEditor?.document;
    const targets = activeDoc && activeDoc.languageId === "decision" ? [activeDoc] : [];
    for (const doc of targets) {
      try {
        const res = await client?.request("workspace/executeCommand", {
          command: "dmn.runTests",
          arguments: [doc.uri.toString()]
        });
        for (const r of res?.results || []) {
          const id = `${doc.uri.toString()}::${r.testName}`;
          let item = testController.items.get(id);
          if (!item) {
            item = testController.createTestItem(id, r.testName, doc.uri);
            item.range = new vscode.Range(r.line || 0, 0, r.line || 0, 1);
            testController.items.add(item);
          }
          if (r.passed) {
            run.passed(item);
          } else {
            run.failed(item, new vscode.TestMessage((r.failures || []).join("\n")));
          }
        }
      } catch (err: any) {
        output.appendLine(`dmn.runTests error: ${err?.message ?? err}`);
      }
    }
    run.end();
  };

  testController.createRunProfile("Run DMN Tests", vscode.TestRunProfileKind.Run, runHandler, true);
  context.subscriptions.push(
    vscode.commands.registerCommand("dmn.runTests", () => runHandler(new vscode.TestRunRequest())),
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
    })
  );
}

export async function deactivate(): Promise<void> {
  await client?.stop();
}
