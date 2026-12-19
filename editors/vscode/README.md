# DMN Decision DSL — VS Code Extension (`editors/vscode`)

Thin, zero-duplication VS Code extension for authoring FinMsg `.decision` DMN models, backed by the authoritative JVM `dmn-lsp` (LSP 3.17) server.

## Features

- **Syntax Highlighting:** TextMate grammar for `.decision` models, record/list/alias types, constraints, hit policies, decision tables, comments (`//`, `/* */`), and embedded FEEL.
- **Live Diagnostics (Unsaved Cross-File Overlays):** Compiles unsaved buffers and imported `.decision` files in memory (`OverlayDmnModelResolver`) with UTF-16 LSP ranges, versioned stale-result discard, and `$/cancelRequest`.
- **Hover Information:** Shows declared/inferred FEEL and record types (with field lists), local & imported BKM signatures, record field types (`Payment.Amount`), import aliases, and `constraint` summaries.
- **Cross-File Go-to-Definition (`F12` / `Ctrl+Click`):** Navigates to local inputs, decisions, BKMs, types, record fields, BKM parameters, and across imported `.decision` files (`DQ.IsNonEmpty` → `dq-library.decision`).
- **Bounded Completions (`Ctrl+Space` / `.`):** Completes record fields (`Payment.`), imported-alias members (`DQ.`), local declarations, hit policies, and core FEEL built-ins.
- **Comment-Preserving Formatting (`Shift+Alt+F`):** Delegates to `DmnDslFormatter` with strict idempotence and zero comment loss.
- **Read-Only One-Way DRG Preview (`DMN: Show Decision Graph (DRG) Preview`):** Side-by-side offline interactive SVG + copyable Mermaid diagram. Click any node (including imported BKMs) to jump to its `.decision` declaration; retains the last-good graph while editing through syntax errors.
- **Command Palette & Test Explorer Actions:**
  - `DMN: Run Inline Tests` (`dmn.runTests`) — runs `test "..."` blocks directly in VS Code Test Explorer.
  - `DMN: Compile DMNIR v1` (`dmn.compileDmnIr`) — writes a canonical `.dmnir` v1.0 artifact and reports size + SHA-256 digest.
  - `DMN: Export DMN 1.6 XML` (`dmn.exportDmnXml`) — exports standards-conforming DMN `1.6`, `1.5`, or `1.3` XML.
  - `DMN: Convert DMN / DMNIR to .decision` (`dmn.convertToDecision`) — converts `.dmn` XML or `.dmnir` binary artifacts into canonical `.decision` DSL file(s) (available from the Command Palette and the Explorer right-click menu on `.dmn` / `.dmnir` files) and opens the generated `.decision` file.

## Prerequisites & Server Discovery

- **Java 25+** (discovered in order: `dmn.javaPath` setting → `$JAVA_HOME/bin/java` → `java` on `PATH`).
- **`dmn-lsp` Server** (discovered in order):
  1. `dmn.serverBinary` VS Code setting (GraalVM native executable — no JDK required),
  2. `dmn.serverJar` VS Code setting,
  3. Bundled `server/dmn-lsp-*-server.jar` inside the installed `.vsix`,
  4. `<workspace>/dmn-lsp/target/dmn-lsp-*-server.jar` in the current workspace.

## Building & Installing Locally (`.vsix`)

```bash
# 1. Build the shaded dmn-lsp server JAR from the repository root
mvn -pl dmn-lsp -am -DskipTests package

# 2. Bundle the JAR (makes the .vsix self-contained outside this repo)
mkdir -p editors/vscode/server
rm -f editors/vscode/server/dmn-lsp-*.jar
cp dmn-lsp/target/dmn-lsp-*-server.jar editors/vscode/server/

# 3. Compile and package the .vsix
cd editors/vscode
npm ci
npm run compile
npx --yes @vscode/vsce package

# 4. Install in VS Code
code --install-extension dmn-decision-dsl-*.vsix --force
```

For interactive extension debugging, open `editors/vscode` in VS Code and press **F5** (Extension Development Host).

## Publishing

- **GitHub Releases:** Attach the packaged `dmn-decision-dsl-<version>.vsix` (and standalone `dmn-lsp-<version>-server.jar`) to the release tag.
- **VS Code Marketplace:**
  ```bash
  cd editors/vscode
  npx @vscode/vsce login finmsg-io
  npx @vscode/vsce publish
  ```
- **Open VSX Registry (VSCodium / Cursor / Windsurf):**
  ```bash
  npx ovsx publish dmn-decision-dsl-*.vsix -p "$OPEN_VSX_TOKEN"
  ```

See the full [LSP & VS Code Extension Guide](../../docs/guides/lsp-and-vscode-guide.md) and [User Manual](../../docs/guides/user-manual.md) for architecture details and troubleshooting.
