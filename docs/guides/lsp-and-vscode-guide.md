# LSP (`dmn-lsp`) & VS Code Extension Guide

This guide covers both **users** authoring `.decision` models in VS Code and **developers** maintaining or extending the `dmn-lsp` JVM language server and `editors/vscode` client. For a step-by-step hands-on installation and feature walkthrough, see the [VS Code Plugin Tutorial](vscode-plugin-tutorial.md).

---

## 1. Architecture Principle: Single Authoritative Compiler

The VS Code extension (`editors/vscode`) is intentionally a thin client. It **never** duplicates FEEL parsing, DSL parsing, type checking, formatting, or test execution in TypeScript. Every language feature is served over stdio JSON-RPC 2.0 (LSP 3.17) by the pure-Java `dmn-lsp` server backed directly by `dmn-compiler`, `dmn-frontend-dsl`, `DmnDslFormatter`, and `DmnDslTestRunner`.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    VSCode["VS Code Extension (editors/vscode) — TextMate + Thin LSP Client + TestController"]
    LSP["dmn-lsp Server (dmn-lsp-1.7.0-server.jar) — LSP 3.17 stdio JSON-RPC 2.0"]
    Compiler["dmn-compiler + dmn-frontend-dsl — OverlayDmnModelResolver + DmnDslFormatter + DmnDslTestRunner"]
    VSCode <-->|Content-Length JSON-RPC| LSP
    LSP --> Compiler
```

---

## 2. User Guide: Installing and Using the VS Code Extension

### Prerequisites

- **JDK 25+** installed (`java` on `PATH`, `JAVA_HOME` set, or configured via `dmn.javaPath`).
- **Built LSP server JAR**: `dmn-lsp/target/dmn-lsp-<version>-server.jar` (built via `mvn -pl dmn-lsp -am package -DskipTests`, or downloaded from GitHub Releases).

### Building & Launching the Extension Locally

```bash
# 1. Build the shaded dmn-lsp server JAR
mvn -pl dmn-lsp -am -DskipTests package

# 2. Bundle the shaded server JAR into the extension
mkdir -p editors/vscode/server
rm -f editors/vscode/server/dmn-lsp-*.jar
cp dmn-lsp/target/dmn-lsp-*-server.jar editors/vscode/server/

# 3. Build the VS Code extension
cd editors/vscode
npm ci
npm run compile

# 4. (Optional) Package and install as a .vsix
npx --yes @vscode/vsce package
code --install-extension dmn-decision-dsl-*.vsix --force
```

Alternatively, run the one-command installer script (`./scripts/install-vscode-plugin.sh` on Linux/macOS or `.\scripts\install-vscode-plugin.ps1` on Windows), or open `editors/vscode` in VS Code and press **F5** (Extension Development Host).

### Configuration Settings

| Setting | Default | Description |
| --- | --- | --- |
| `dmn.javaPath` | `"java"` | Path to the JDK 25+ `java` executable |
| `dmn.serverJar` | `""` (auto-discovered) | Explicit path to `dmn-lsp-*-server.jar`; if blank, checks bundled JAR and workspace `dmn-lsp/target/` |
| `dmn.serverBinary` | `""` | Optional path to a GraalVM native `dmn-lsp` executable (takes precedence over `dmn.serverJar`, no JDK required) |
| `dmn.jvmArgs` | `["-Xmx256m"]` | Bounded JVM arguments passed when launching `dmn-lsp` |
| `dmn.targetProfile` | `""` | Optional target profile (`java`, `rust`, `wasm`, `sparksql`, `flinksql`, `kql`, `dmnir`) for non-blocking editor preflight diagnostics |

### Supported Editor Features

1. **Syntax Highlighting:** TextMate grammar (`editors/vscode/syntaxes/decision.tmLanguage.json`) for `.decision` keywords, types, hit policies, decision tables, comments (`//` and `/* */`), and embedded FEEL.
2. **Live Diagnostics (Unsaved Buffers & Cross-File Imports):**
   - Edits in unsaved editor tabs are resolved in memory via `OverlayDmnModelResolver` before falling back to disk, so editing an imported BKM library immediately updates downstream diagnostics without saving.
   - All diagnostic ranges use 0-based **UTF-16 LSP coordinates** (`SourceLineIndex`), accurately highlighting multiline FEEL expressions, decision table cells, and non-BMP Unicode identifiers.
   - Versioned stale-result discard and `$/cancelRequest` ensure slower older revisions never overwrite newer edits.
3. **Comment-Preserving Formatting (`Format Document` / Format-on-Save):**
   - Delegates to `DmnDslFormatter`, preserving all `//` and `/* */` comments with strict `format(format(x)) == format(x)` idempotence.
4. **Hover Information (`textDocument/hover`):**
   - Resolves declared/inferred FEEL and record types (with field summaries), local and cross-file imported BKM signatures, record field accesses (`Payment.Amount`), import aliases, and `constraint` summaries.
5. **Cross-File Go-to-Definition (`textDocument/definition`):**
   - Jumps to local inputs, decisions, BKMs, types, record fields (`Payment.Amount` → `Amount` inside `type tPayment`), BKM parameters, and across imported `.decision` files (`DQ.IsNonEmpty` → `bkm IsNonEmpty` in `dq-library.decision`, or clicking `"dq-library.decision"` / `DQ`).
6. **Read-Only One-Way DRG Preview (`DMN: Show Decision Graph (DRG) Preview` / `dmn/drgGraph`):**
   - Renders inputs, decisions, BKMs, and imported requirements from the compiled semantic graph as an offline interactive SVG + copyable Mermaid diagram.
   - Clicking any node (including imported nodes) jumps directly to its declaration in `.decision` source; retains the last-good graph with a stale banner during transient syntax errors.
   - Strictly one-way read-only: `.decision` remains the sole editable source with no graphical XML editing or layout persistence.
7. **Bounded Deterministic Completions:**
   - Record fields after `.` (e.g., `Applicant.` → `Age`, `Score`) and imported-alias members after `.` (e.g., `DQ.` → `IsNonEmpty`, `IsPositiveAmount`, …).
   - Declared inputs, decisions, BKMs, types, hit policies (`UNIQUE`, `FIRST`, `PRIORITY`, `ANY`, `COLLECT`, `RULE ORDER`, `OUTPUT ORDER`), and core FEEL built-ins.
8. **Command Palette Compile, Export & Test Explorer Actions:**
   - **Inline Test Execution (`DMN: Run Inline Tests` / `dmn.runTests`):** Discovers `test "..."` blocks and executes them directly in VS Code Test Explorer.
   - **Compile DMNIR v1 (`DMN: Compile DMNIR v1` / `dmn.compileDmnIr`):** Compiles the active `.decision` model (including unsaved overlays) to a canonical `.dmnir` v1.0 artifact and reports byte size and SHA-256 digest.
   - **Export DMN XML (`DMN: Export DMN 1.6 XML` / `dmn.exportDmnXml`):** Exports standards-conforming DMN 1.6 / 1.5 / 1.3 XML via `DmnIrScalarDmnExporter`.
   - **Convert DMN / DMNIR to `.decision` (`DMN: Convert DMN / DMNIR to .decision` / `dmn.convertToDecision`):** Converts `.dmn` XML or portable `.dmnir` v1.0 artifacts (single-file or multi-model bundles) into canonical `.decision` DSL file(s) via `DmnDslEmitter` and opens the resulting `.decision` file. Available via the Command Palette and the Explorer right-click menu on `.dmn` and `.dmnir` files.
   - **Live KQL / Spark SQL / Flink SQL Preview (`DMN: Preview KQL / Spark SQL / Flink SQL` / `dmn.previewTargetCode`):** Opens a side-by-side live preview pane backed by `dmn/previewTarget` that switches between Microsoft KQL, Apache Spark SQL, and Apache Flink SQL with target preflight status and auto-refreshes on save.
   - **Formal Table Health Proof (`✓ Prove Table Health` CodeLens / `dmn.proveTableHealth`):** When optional `dmn-verifier-ortools` is on the classpath, runs exact Google OR-Tools CP-SAT completeness, overlap, and dead-rule proofs with 1-click **"Insert Witness Tests"**.

---

## 3. Developer Guide: `dmn-lsp` Internals

### Module Layout (`dmn-lsp`)

| Class | Responsibility |
| --- | --- |
| `DmnLspServerMain` | CLI entrypoint wiring `System.in`/`System.out` (redirecting logs to `System.err` so stdout remains pure JSON-RPC) |
| `DmnLspServer` | Zero-dependency LSP 3.17 JSON-RPC 2.0 `Content-Length` message loop (`initialize`, `shutdown`, `exit`, `$/cancelRequest`, `didOpen`/`didChange`/`didClose`, `publishDiagnostics`, `formatting`, `completion`, `hover`, `definition`, `dmn/drgGraph`, `workspace/executeCommand`) |
| `DmnLspWorkspace` | Versioned document store, stale-version guard, last-good DRG cache, compiler diagnostic projection, formatter bridge, completion/hover/definition/DRG provider, and `dmn.runTests` / `dmn.compileDmnIr` / `dmn.exportDmnXml` / `dmn.convertToDecision` commands |
| `DmnLspSymbolIndex` | Cross-file symbol resolution, Markdown hover formatting, go-to-definition location resolution, and read-only DRG JSON + Mermaid graph builder |
| `OverlayDmnModelResolver` | `DmnModelResolver` checking unsaved in-memory editor overlays before falling back to `FilesystemDmnModelResolver` |
| `JsonCodec` | Minimal deterministic JSON parser and serializer (zero external dependencies) |

### Running `dmn-lsp` Tests

```bash
mvn -pl dmn-lsp -am -Dtest=DmnLspServerTest -DfailIfNoTests=false test
```

`DmnLspServerTest` runs an end-to-end framed JSON-RPC session verifying cross-file unsaved overlays, live embedded FEEL diagnostics, comment-preserving formatting, `.` field completions, `dmn.runTests`, `$/cancelRequest`, and stale-version discard.

### Explicitly Deferred Scope

Graphical two-way DMN editing and persisted diagram layout remain intentionally out of scope so `.decision` text stays the clean, diffable single source of truth. Formal completeness/overlap/dead-rule proofs are now provided via the optional `dmn-verifier-ortools` module (see [Formal Verification & Counterfactual Solving Guide](ortools-formal-verification-guide.md)).

---

## 4. Bounded Sandboxed MCP Server (`--mcp`, `R15-01`)

The exact same `dmn-lsp-*-server.jar` also runs as a zero-dependency **Model Context Protocol (MCP)** stdio server (`DmnMcpServer`) for AI coding agents (Antigravity, Claude Desktop, Cursor, Windsurf):

```json
{
  "mcpServers": {
    "dmn-compiler-toolkit": {
      "command": "java",
      "args": [
        "-Xmx256m",
        "-jar",
        "/path/to/dmn-lsp-1.7.0-server.jar",
        "--mcp",
        "--workspace",
        "/path/to/your/decision-repo"
      ]
    }
  }
}
```

### Exposed MCP Tools & Security Guardrails

| Tool | Mode | Purpose |
| --- | --- | --- |
| `dmn_check` | Read-only | Parse, resolve imports, and return compiler/FEEL diagnostics with line/column spans |
| `dmn_format` | Read-only | Return canonically formatted `.decision` source |
| `dmn_test` | Read-only | Execute inline `test "..."` blocks via `DmnDslTestRunner` |
| `dmn_drg_graph` | Read-only | Return structured DRG nodes/edges and Mermaid diagram |
| `dmn_synthesize_scenarios` | Read-only | Derive minimal concrete input witnesses for decision-table rules and emit runnable `.decision` `test "..."` blocks (`DmnScenarioSynthesizer`) |
| `dmn_compile_dmnir` | Read-only / `--allow-write` | Compile `.decision` or `.dmn` into `DMNIR v1.0` (returns SHA-256 digest & byte size; writes `.dmnir` only when `--allow-write` is set) |
| `dmn_export_dmn_xml` | Read-only / `--allow-write` | Export DMN `1.3` / `1.5` / `1.6` XML (writes files inside `--workspace` only when `--allow-write` is set) |

- **Workspace-root sandbox:** All file paths are resolved and verified against `--workspace`; `..` traversal or out-of-workspace absolute paths are rejected (`SANDBOX_VIOLATION`).
- **Read-only by default:** File-writing options on `dmn_compile_dmnir` and `dmn_export_dmn_xml` require the explicit `--allow-write` flag and still enforce workspace-root containment.
- **Composable Pattern Catalog Seed:** Reusable `.decision` patterns and inline tests live under `examples/pattern-catalog/` (`common-thresholds.decision`, `tiered-fee-schedule.decision`, `date-window-eligibility.decision`).
