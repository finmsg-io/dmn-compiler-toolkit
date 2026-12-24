# VS Code Plugin Tutorial: Install & Try Out `.decision` Authoring (`v1.7.0`)

Last reviewed: 2026-12-21 (`v1.7.0`)

This hands-on tutorial walks you through building, installing, configuring, and using the **`DMN Decision DSL (.decision)`** VS Code extension (`editors/vscode`), backed by the pure-Java `dmn-lsp` (`1.7.0`) language server.

For architecture internals and MCP server setup, see the [LSP (`dmn-lsp`) & VS Code Extension Guide](lsp-and-vscode-guide.md).

---

## 1. Prerequisites

- **VS Code** `1.90.0` or newer
- **JDK 25+** (`java` on `PATH`, `JAVA_HOME` set, or configured via `dmn.javaPath`) — *not required if you use a GraalVM native `dmn-lsp` binary via `dmn.serverBinary`*
- **Maven 3.9+** and **Node.js 20+ / npm** (only needed when building from source)

---

## 2. Quick Install (One-Command Scripts)

Ready-to-use scripts in `scripts/` clean stale JARs, build `dmn-lsp`, bundle the server JAR, compile TypeScript, package `.vsix`, and install into VS Code (or a compatible fork such as `cursor` / `codium`):

### Windows (PowerShell)

```powershell
.\scripts\install-vscode-plugin.ps1
# Optional flags: -Offline, -SkipInstall, -SkipMavenBuild, -CodeCmd cursor
```

### Linux / macOS (bash / zsh)

```bash
chmod +x scripts/install-vscode-plugin.sh
./scripts/install-vscode-plugin.sh
# Optional flags: --offline, --skip-install, --skip-maven-build, --code-cmd cursor
```

Then reload VS Code (`Ctrl+Shift+P` / `Cmd+Shift+P` → **Developer: Reload Window**).

---

## 3. Manual Build & Install Steps

Run from the repository root (`dmn-compiler-toolkit/`):

### Linux / macOS (bash / zsh)

```bash
# 1. Remove any stale bundled server JARs
rm -f editors/vscode/server/dmn-lsp-*.jar

# 2. Build the shaded dmn-lsp server JAR
mvn -pl dmn-lsp -am -DskipTests package

# 3. Copy the fresh server JAR into the extension's server folder
mkdir -p editors/vscode/server
cp dmn-lsp/target/dmn-lsp-*-server.jar editors/vscode/server/

# 4. Install extension devDependencies and compile TypeScript
cd editors/vscode
npm install
npm run compile
```

### Windows (PowerShell)

```powershell
# 1. Remove any stale bundled server JARs
Remove-Item editors\vscode\server\dmn-lsp-*.jar -ErrorAction SilentlyContinue

# 2. Build the shaded dmn-lsp server JAR
mvn -pl dmn-lsp -am -DskipTests package

# 3. Copy the fresh server JAR into the extension's server folder
New-Item -ItemType Directory -Force editors\vscode\server | Out-Null
Copy-Item dmn-lsp\target\dmn-lsp-*-server.jar editors\vscode\server\

# 4. Install extension devDependencies and compile TypeScript
Push-Location editors\vscode
npm install
npm run compile
Pop-Location
```

---

## 4. Install the Extension in VS Code

Choose either **Option A** (install a packaged `.vsix` into your regular VS Code) or **Option B** (fast `F5` Extension Development Host for iterating on the plugin).

### Option A — Package and Install `.vsix` (Recommended)

```bash
cd editors/vscode
npx @vscode/vsce package
code --install-extension dmn-decision-dsl-*.vsix --force
```

Then reload VS Code (`Ctrl+Shift+P` / `Cmd+Shift+P` → **Developer: Reload Window**).

### Option B — Run in Extension Development Host (`F5`)

1. Open `editors/vscode` in VS Code.
2. Press **`F5`** to launch a new **Extension Development Host** window.
3. In the new window, open the repository root folder (`dmn-compiler-toolkit`).

---

## 5. Configure Settings (Optional)

Open **Settings** (`Ctrl+,` / `Cmd+,`) and search for **`dmn`**:

| Setting | Default | When to set it |
| --- | --- | --- |
| `dmn.javaPath` | `""` (auto-detects `JAVA_HOME` / `PATH`) | Set to your JDK 25+ `java` / `java.exe` if multiple JDKs are installed |
| `dmn.jvmArgs` | `["-Xmx256m"]` | Adjust JVM heap or flags for `dmn-lsp-*-server.jar` |
| `dmn.serverJar` | `""` (auto-discovers bundled or `dmn-lsp/target/`) | Point to a specific `dmn-lsp-*-server.jar` |
| `dmn.serverBinary` | `""` | Point to a GraalVM native `dmn-lsp` executable (takes precedence over JAR, zero JDK required) |
| `dmn.targetProfile` | `""` | Pin a target (`java`, `rust`, `wasm`, `sparksql`, `flinksql`, `kql`, `dmnir`) for non-blocking editor preflight warnings |

---

## 6. Step-by-Step Feature Walkthrough

Open **`examples/data-quality-adoption/payment-quality-check.decision`** (or **`examples/pattern-catalog/payment-routing-and-fees.decision`**) in VS Code and try each feature below.

### Step 1 — Confirm the Language Server Started

1. Open the **Output** panel (`Ctrl+Shift+U` / `Cmd+Shift+U`).
2. Select **`DMN Decision DSL`** from the channel dropdown.
3. Verify you see `Starting dmn-lsp: ...` with no errors.

### Step 2 — Explore Syntax Highlighting & Document Outline

- Notice syntax highlighting for keywords (`model`, `namespace`, `import`, `type`, `input`, `bkm`, `decision`, `table`, `when`, `test`, `given`, `expect`), hit policies (`unique`, `first`, `collect sum`, etc.), FEEL types (`date and time`, `range`, `number`, `string`), and comments.
- Open the **Outline** view in the Explorer sidebar (or press **`Ctrl+Shift+O`** / **`Cmd+Shift+O`**) to jump across all `type`s (with nested record fields), `input`s, `bkm`s, `decision`s, and `test` blocks.

### Step 3 — Test Live Diagnostics & Unsaved Cross-File Overlays

1. Introduce a typo in a FEEL expression (for example, misspell an input name) — a red diagnostic squiggle appears immediately on the exact span.
2. Open the imported library (`dq-library.decision` or `iso-validation-lib.decision`) in a second editor tab.
3. Temporarily rename a BKM **without saving** — downstream diagnostics in the main `.decision` file update live from the in-memory overlay.
4. Undo (`Ctrl+Z` / `Cmd+Z`) to restore clean state.

### Step 4 — Hover & Cross-File Go-to-Definition

- **Hover** over a `type`, record field (`Payment.Amount`), `input`, `decision`, or imported BKM (`DQ.IsNonEmpty`) to view Markdown type and signature info.
- **Go-to-Definition (`Ctrl+Click` / `Cmd+Click` or `F12`)** on `DQ.IsNonEmpty` to jump straight into the imported `.decision` file at the BKM declaration.

### Step 5 — Dot-Completion

- Inside a decision expression, type a record input followed by `.` (e.g., `Payment.`) to see its record fields with Field icons.
- Type an import alias followed by `.` (e.g., `DQ.`) to see exported BKMs and types from the imported library.

### Step 6 — Comment-Preserving Canonical Formatting

- Deliberately misalign indentation or spacing in the `.decision` file.
- Run **Format Document** (**`Shift+Alt+F`** on Windows/Linux, **`Shift+Option+F`** on macOS).
- Confirm that formatting snaps to canonical layout while preserving all `//` and `/* */` comments.

### Step 7 — Run Inline Tests via CodeLens & Test Explorer

- Click the **`▶ Run Test`** CodeLens directly above any `test "..." { ... }` block.
- Open the **Testing** (beaker) panel in the VS Code Activity Bar (or run **`DMN: Run Inline Tests`** from the Command Palette) to view pass/fail status, inspect failure details, or run individual test items.

### Step 8 — Open the Live Read-Only DRG Preview

1. Click the **Decision Graph** icon in the editor title bar (or run **`DMN: Show Decision Graph (DRG) Preview`** from the Command Palette).
2. Inspect inputs, decisions, BKMs, and imported requirements rendered as an offline interactive SVG graph.
3. Click any node in the graph to navigate directly to its declaration in `.decision` source, or click **Copy Mermaid** to paste the DRG into documentation.

### Step 9 — Compile DMNIR, Export DMN XML, Convert to `.decision` & Restart Server

Open the Command Palette (**`Ctrl+Shift+P`** / **`Cmd+Shift+P`**) and try:

- **`DMN: Compile DMNIR v1`** — compiles the active model (including unsaved edits) to portable `.dmnir` v1.0 and displays byte size and canonical `sha256` digest.
- **`DMN: Export DMN 1.6 XML`** — exports standards-conforming DMN `1.6` / `1.5` / `1.3` XML files.
- **`DMN: Convert DMN / DMNIR to .decision`** — converts an existing `.dmn` XML file or `.dmnir` v1.0 artifact into canonical `.decision` DSL source and opens it in the editor. You can also right-click any `.dmn` or `.dmnir` file in the VS Code Explorer and select **`DMN: Convert DMN / DMNIR to .decision`**.
- **`DMN: Restart Language Server`** — restarts `dmn-lsp` cleanly without reloading the VS Code window.

### Step 10 — Try This Decision, Inspect Trace/Null Origin, Save Reviewed Case & Threshold Diff

1. Click the **`▶` (Try This Decision)** icon in the editor title bar (or run **`DMN: Try This Decision`** from the Command Palette).
2. Select a decision from the dropdown to view its **DRG-derived required inputs**, then click **Load Example** or **Open Fixture...** (supports `fixture/v1` and legacy JSON datasets).
3. Click **Evaluate + Trace** to inspect outputs, matched vs. selected rules, dynamically evaluated dependencies, and **"Why is this `null`?"** null-origin summaries (`NO_MATCH_WITHOUT_DEFAULT`, `MISSING_INPUT`, `EXPLICIT_NULL_INPUT`, `PROPAGATED_NULL`). Any JSON or evaluation error displays an actionable message without clearing your entered inputs.
4. Click **Save Reviewed Case (WorkspaceEdit)** to append a reviewed inline `test "..." { given ... expect ... }` block via native VS Code `WorkspaceEdit` (fully undoable with `Ctrl+Z` / `Cmd+Z`).
5. Click **Duplicate & Compare** to compare two input variants side by side, or click **Pin Baseline (Threshold Diff)**, edit a rule threshold in the `.decision` editor, and click **Compare vs. Pinned Baseline** to highlight exact output and rule-selection deltas.

### Step 11 — Live Side-by-Side KQL / Spark SQL / Flink SQL Preview

1. Click the **`<>` (DMN: Preview KQL / Spark SQL / Flink SQL)** icon in the editor title bar (or run **`DMN: Preview KQL / Spark SQL / Flink SQL`** from the Command Palette).
2. A side-by-side preview pane opens beside your `.decision` file with **Microsoft KQL**, **Spark SQL**, and **Flink SQL** target tabs and a live `DmnTargetPreflight` compatibility badge.
3. Edit and save your `.decision` file (`Ctrl+S` / `Cmd+S`) — the preview pane automatically refreshes with the latest compiled SQL/KQL, ready to copy. *(Attach the corresponding `dmn-generator-kql`, `dmn-generator-sparksql`, or `dmn-generator-flinksql` JAR on the `dmn-lsp` classpath to render full code; without it, the pane displays the preflight status and exact `dmnc compile` command.)*

### Step 12 — Formal Table Health Proof (OR-Tools CP-SAT CodeLens)

1. When optional `dmn-verifier-ortools` is on the `dmn-lsp` classpath, click the **`✓ Prove Table Health`** CodeLens directly above any `decision ... table { ... }` block (or run **`DMN: Prove Table Health (CP-SAT)`**).
2. Inspect the exact CP-SAT completeness, overlap-freedom, and dead/shadowed-rule proof summary.
3. If gaps or overlaps exist, click **"Insert Witness Tests"** to append executable `test "..."` blocks straight into your `.decision` file, then click **`▶ Run Test`** to confirm your fix.

---

## 7. Troubleshooting

| Symptom | Fix |
| --- | --- |
| `dmn-lsp server JAR not found` | Run `mvn -pl dmn-lsp -am -DskipTests package`, copy `dmn-lsp/target/dmn-lsp-*-server.jar` into `editors/vscode/server/`, or set `dmn.serverJar` in Settings. |
| `UnsupportedClassVersionError` | Ensure `dmn.javaPath` (or `JAVA_HOME` / `PATH`) points to **JDK 25+**, or switch to a GraalVM native `dmn-lsp` binary via `dmn.serverBinary`. |
| Stale behavior after rebuilding `dmn-lsp` | Remove older `dmn-lsp-1.2.0-server.jar` / `1.3.0` JARs from `dmn-lsp/target/` and `editors/vscode/server/`, then run **`DMN: Restart Language Server`**. |
| Extension not activating on `.decision` files | Check the bottom-right status bar shows language mode **`DMN Decision DSL`** and inspect **Output → DMN Decision DSL**. |
