# LSP (`dmn-lsp`) & VS Code Extension Guide

This guide covers both **users** authoring `.decision` models in VS Code and **developers** maintaining or extending the `dmn-lsp` JVM language server and `editors/vscode` client.

---

## 1. Architecture Principle: Single Authoritative Compiler

The VS Code extension (`editors/vscode`) is intentionally a thin client. It **never** duplicates FEEL parsing, DSL parsing, type checking, formatting, or test execution in TypeScript. Every language feature is served over stdio JSON-RPC 2.0 (LSP 3.17) by the pure-Java `dmn-lsp` server backed directly by `dmn-compiler`, `dmn-frontend-dsl`, `DmnDslFormatter`, and `DmnDslTestRunner`.

```mermaid
flowchart LR
    VSCode["VS Code Extension<br/>(editors/vscode)<br/>TextMate + Thin LSP Client + TestController"]
    LSP["dmn-lsp Server<br/>(dmn-lsp-*-server.jar)<br/>LSP 3.17 stdio JSON-RPC 2.0"]
    Compiler["dmn-compiler + dmn-frontend-dsl<br/>OverlayDmnModelResolver<br/>DmnDslFormatter + DmnDslTestRunner"]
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
mvn -pl dmn-lsp -am package -DskipTests

# 2. Build the VS Code extension
cd editors/vscode
npm install
npm run compile
```

Open `editors/vscode` in VS Code and press **F5** (Extension Development Host), or package a `.vsix` with `npx vsce package` and install it via `code --install-extension *.vsix`.

### Configuration Settings

| Setting | Default | Description |
| --- | --- | --- |
| `dmn.javaPath` | `"java"` | Path to the JDK 25+ `java` executable |
| `dmn.serverJar` | `""` (auto-discovered) | Explicit path to `dmn-lsp-*-server.jar`; if blank, checks bundled JAR and workspace `dmn-lsp/target/` |
| `dmn.jvmArgs` | `["-Xmx256m"]` | Bounded JVM arguments passed when launching `dmn-lsp` |

### Supported Editor Features

1. **Syntax Highlighting:** TextMate grammar (`editors/vscode/syntaxes/decision.tmLanguage.json`) for `.decision` keywords, types, hit policies, decision tables, comments (`//` and `/* */`), and embedded FEEL.
2. **Live Diagnostics (Unsaved Buffers & Cross-File Imports):**
   - Edits in unsaved editor tabs are resolved in memory via `OverlayDmnModelResolver` before falling back to disk, so editing an imported BKM library immediately updates downstream diagnostics without saving.
   - All diagnostic ranges use 0-based **UTF-16 LSP coordinates** (`SourceLineIndex`), accurately highlighting multiline FEEL expressions, decision table cells, and non-BMP Unicode identifiers.
   - Versioned stale-result discard and `$/cancelRequest` ensure slower older revisions never overwrite newer edits.
3. **Comment-Preserving Formatting (`Format Document` / Format-on-Save):**
   - Delegates to `DmnDslFormatter`, preserving all `//` and `/* */` comments with strict `format(format(x)) == format(x)` idempotence.
4. **Bounded Deterministic Completions:**
   - Record fields after `.` (e.g., `Applicant.` → `Age`, `Score`).
   - Declared inputs, decisions, BKMs, types, hit policies (`UNIQUE`, `FIRST`, `PRIORITY`, `ANY`, `COLLECT`, `RULE ORDER`, `OUTPUT ORDER`), and core FEEL built-ins.
5. **Inline Test Execution (VS Code Test Explorer):**
   - Discovers `test "..."` blocks and executes them via `workspace/executeCommand` (`dmn.runTests`), displaying pass/fail icons and expected-vs-actual diffs directly in Test Explorer.

---

## 3. Developer Guide: `dmn-lsp` Internals

### Module Layout (`dmn-lsp`)

| Class | Responsibility |
| --- | --- |
| `DmnLspServerMain` | CLI entrypoint wiring `System.in`/`System.out` (redirecting logs to `System.err` so stdout remains pure JSON-RPC) |
| `DmnLspServer` | Zero-dependency LSP 3.17 JSON-RPC 2.0 `Content-Length` message loop (`initialize`, `shutdown`, `exit`, `$/cancelRequest`, `didOpen`/`didChange`/`didClose`, `publishDiagnostics`, `formatting`, `completion`, `workspace/executeCommand`) |
| `DmnLspWorkspace` | Versioned document store, stale-version guard, compiler diagnostic projection, formatter bridge, completion provider, and `dmn.runTests` runner |
| `OverlayDmnModelResolver` | `DmnModelResolver` checking unsaved in-memory editor overlays before falling back to `FilesystemDmnModelResolver` |
| `JsonCodec` | Minimal deterministic JSON parser and serializer (zero external dependencies) |

### Running `dmn-lsp` Tests

```bash
mvn -pl dmn-lsp -am -Dtest=DmnLspServerTest -DfailIfNoTests=false test
```

`DmnLspServerTest` runs an end-to-end framed JSON-RPC session verifying cross-file unsaved overlays, live embedded FEEL diagnostics, comment-preserving formatting, `.` field completions, `dmn.runTests`, `$/cancelRequest`, and stale-version discard.

### Explicitly Deferred Scope

Graphical DMN editing, interactive DRG layout, step debugging, and automated rule-overlap proofs are intentionally out of scope for the bounded 1.3.0 MVP.
