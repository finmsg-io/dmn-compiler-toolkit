# MCP Server & DMN Workbench App — Step-by-Step Tutorial

The **DMN Compiler Toolkit** ships a pure-Java, zero-dependency **Model Context Protocol (MCP)** stdio server inside `dmn-lsp-*-server.jar` (`--mcp`), complete with 15 compiler-backed tools, workspace resources, authoring prompts, and an interactive **DMN Workbench MCP App** (`ui://dmn/workbench.html`).

---

## Prerequisites

- **Java 25+**
- Built `dmn-lsp-*-server.jar` (or build it from source):

  ```bash
  mvn -pl dmn-lsp -am package -DskipTests
  ```

  The shaded server JAR is written to `dmn-lsp/target/dmn-lsp-1.7.0-server.jar`.

---

## Step 1: Understand the Security & Sandboxing Model

`DmnMcpServer` is designed to be safe by default when connected to AI agents:

- **Workspace containment:** Every file read and write is canonicalized and strictly confined to `--workspace <dir>`. Path traversal (`..`) or symlinks escaping the workspace are rejected with `SANDBOX_VIOLATION`.
- **Read-only by default:** Without `--allow-write`, tools like `dmn_compile_dmnir`, `dmn_export_dmn_xml`, and `dmn_convert_to_decision` run completely in-memory and refuse to write to disk.
- **Opt-in writes:** Pass `--allow-write` only when you want the agent to write compiled `.dmnir`, exported `.dmn` XML, or converted `.decision` files inside `--workspace`.

---

## Step 2: Connect the MCP Server to Your AI Client

### Option A: Antigravity (Plugin with Interactive DMN Workbench MCP App)

Antigravity automatically discovers plugins placed under `~/.gemini/config/plugins/<name>/` and renders the embedded `ui://dmn/workbench.html` MCP App inline in chat, in the side pane (`+` menu -> **DMN Workbench**), and full-page in the sidebar.

1. Copy the template directory `editors/mcp-app/plugin-template/` to `~/.gemini/config/plugins/dmn-workbench/`:

   ```powershell
   # Windows PowerShell
   Copy-Item -Recurse editors\mcp-app\plugin-template "$env:USERPROFILE\.gemini\config\plugins\dmn-workbench"
   ```

   ```bash
   # macOS / Linux
   cp -r editors/mcp-app/plugin-template ~/.gemini/config/plugins/dmn-workbench
   ```

2. Edit `~/.gemini/config/plugins/dmn-workbench/mcp_config.json` with your absolute paths:

   ```json
   {
     "mcpServers": {
       "dmn": {
         "command": "java",
         "args": [
           "-jar",
           "C:/00-finmsg.io/dmn-compiler-toolkit/dmn-lsp/target/dmn-lsp-1.7.0-server.jar",
           "--mcp",
           "--workspace",
           "C:/00-finmsg.io/dmn-compiler-toolkit"
         ]
       }
     }
   }
   ```

   *(Add `"--allow-write"` to `args` if you want tools to write output files into your workspace.)*
3. Ask Antigravity to **"Open the DMN Workbench"** (calls `dmn_workbench`), or open **DMN Workbench** directly from the side pane `+` menu!

### Option B: Claude Desktop / Cursor / VS Code MCP Settings

Add the same stdio command to your client's `mcpServers` JSON configuration:

```json
{
  "mcpServers": {
    "dmn-compiler-toolkit": {
      "command": "java",
      "args": [
        "-jar",
        "/ABSOLUTE/PATH/TO/dmn-lsp/target/dmn-lsp-1.7.0-server.jar",
        "--mcp",
        "--workspace",
        "/ABSOLUTE/PATH/TO/YOUR/DMN/WORKSPACE"
      ]
    }
  }
}
```

### Option C: Codex (Plain-MCP Setup)

For Codex stdio MCP configuration, `fixture/v1` policy-diff verification, and the model-patch vs. expectation-update review guardrail, see the [Codex Plain-MCP Setup & Smoke Workflow](codex-mcp-setup.md).

---

## Step 3: Explore All 15 MCP Tools

Once connected, your AI agent (and the DMN Workbench MCP App) has access to:

| Tool | Purpose | Works on |
| --- | --- | --- |
| `dmn_workbench` | Opens the interactive **DMN Workbench MCP App** (`ui://dmn/workbench.html`) with DRG viewer, evaluator, diff, converter, and live **KQL / SQL Preview** tab | `.decision`, `.dmn` |
| `dmn_list_models` | Lists workspace `.decision` and `.dmn` files (skipping `target/`, `node_modules/`, `site/`, `.git/`) | Workspace |
| `dmn_check` | Validates syntax, cross-file imports, types, and embedded FEEL | `.decision`, `.dmn` |
| `dmn_evaluate` | Evaluates a model against ad-hoc JSON inputs and returns decision outputs (pass `"trace": true` for matched/selected rules & dynamic dependencies) | `.decision`, `.dmn` |
| `dmn_diff_policy` | Compares two policy versions (`baselinePath` vs. `candidatePath`) over a bounded dataset using FEEL-aware equality, reporting output changes, errors, and trace-only deltas separately | `.decision`, `.dmn` |
| `dmn_drg_graph` | Returns the Decision Requirements Graph (JSON nodes/edges + Mermaid diagram) | `.decision`, `.dmn` |
| `dmn_format` | Formats a `.decision` file with the comment-preserving canonical formatter | `.decision` |
| `dmn_test` | Executes inline `test "..." { given ... expect ... }` blocks | `.decision` |
| `dmn_synthesize_scenarios` | Synthesizes concrete input witnesses for decision-table rules and emits runnable `test` blocks | `.decision`, `.dmn` |
| `dmn_convert_to_decision` | Converts `.dmn` XML or `.dmnir` into canonical `.decision` DSL | `.dmn`, `.xml`, `.dmnir` |
| `dmn_compile_dmnir` | Compiles a model to portable DMNIR `v1.0` and returns its canonical SHA-256 digest | `.decision`, `.dmn` |
| `dmn_export_dmn_xml` | Exports a model to standards-conforming DMN `1.6` / `1.5` / `1.3` XML | `.decision`, `.dmn` |
| `dmn_preview_target` | Compiles and previews live **Microsoft KQL**, **Apache Spark SQL**, or **Apache Flink SQL** output + target preflight compatibility via `ServiceLoader` SPI | `.decision`, `.dmn` |
| `dmn_prove_table_health` | Formally proves decision-table completeness, overlap freedom, and dead/shadowed rules via optional OR-Tools CP-SAT (`dmn-verifier-ortools`), returning witnesses & `.decision` tests | `.decision`, `.dmn` |
| `dmn_calibrate_thresholds` | Dynamically calibrates DMN fraud-detection thresholds via OR-Tools CP-SAT over labeled transactions to minimize false positives under a hard recall constraint | Labeled samples |

### Example Prompts to Try With Your AI Agent (Antigravity / Claude / Cursor / Codex)

- **Open the visual DMN Workbench:** *"List the DMN models in this workspace and open the DMN Workbench on `examples/benchmark-models/big-ch11-loan-origination.dmn`."* (`dmn_list_models` + `dmn_workbench`)
- **Evaluate with rule-hit trace:** *"Evaluate `examples/benchmark-models/small-traffic-violation.dmn` with `Speed = 85` and `SpeedLimit = 50` and show which rules fired."* (`dmn_evaluate` with `"trace": true`)
- **Convert & synthesize tests:** *"Convert `examples/benchmark-models/small-traffic-violation.dmn` into `.decision` DSL and synthesize boundary test scenarios."* (`dmn_convert_to_decision` + `dmn_synthesize_scenarios`)
- **Export DMN 1.6 XML:** *"Check `examples/pattern-catalog/tiered-fee-schedule.decision`, run its inline tests, and export DMN 1.6 XML."* (`dmn_check` + `dmn_test` + `dmn_export_dmn_xml`)
- **Live KQL / Spark SQL / Flink SQL preview:** *"Preview `examples/pattern-catalog/tiered-fee-schedule.decision` as Microsoft KQL (function mode) and check target preflight."* (`dmn_preview_target`)
- **Formal CP-SAT table proof & fraud calibration:** *"Prove table health on `model/policy-v1.decision`"* (`dmn_prove_table_health`) or *"Calibrate fraud thresholds over these labeled transactions with at most 0 missed frauds"* (`dmn_calibrate_thresholds`).

### Using the Interactive DMN Workbench Inside Antigravity

Once `dmn-workbench` is installed under `~/.gemini/config/plugins/dmn-workbench/`, you can open the **DMN Workbench** from chat (*"Open the DMN Workbench"*), the side pane **`+` menu → DMN Workbench**, or full-page from the sidebar:

1. **Top Bar & DRG Viewer:** Pick any `.decision` or `.dmn` model from the dropdown, zoom/fit the interactive SVG Decision Requirements Graph, click any node to inspect dependencies and highlight its `.decision` source, or toggle the copyable Mermaid diagram.
2. **Evaluate Tab:** Click **Load Example** to seed inputs from the schema, click **Evaluate + Trace** to view outputs alongside matched vs. selected rule IDs and hit policies.
3. **Diagnostics & Tests Tab:** Run `dmn_check`, execute inline `dmn_test` blocks, canonically format `.decision` files (`dmn_format`), or synthesize new boundary tests (`dmn_synthesize_scenarios`).
4. **Policy Diff Tab:** Pick a baseline (`v1`) and candidate (`v2`) model plus a `fixture/v1` path or inline cases array to inspect exact output and rule-selection deltas.
5. **Convert & Export Tab:** Convert `.dmn` / `.dmnir` → `.decision`, compile `DMNIR v1.0` (with canonical SHA-256), or export DMN `1.6` / `1.5` / `1.3` XML.
6. **KQL / SQL Preview Tab:** Switch between **Microsoft KQL**, **Apache Spark SQL**, and **Apache Flink SQL** (with mode selector and preflight badge) and copy the compiled output.
7. **Attach to Chat:** Click **Attach to chat** to push your current model, DRG summary, evaluation trace, or policy diff directly into the active Antigravity conversation context.

*(To enable live OR-Tools CP-SAT proofs/calibration or KQL/Spark/Flink code preview inside Antigravity, launch `io.finmsg.dmn.lsp.DmnLspServerMain` with `-cp` including `dmn-lsp-1.7.0-server.jar`, `dmn-verifier-ortools-1.7.0.jar`, `ortools-java-9.14.6206.jar`, and/or `dmn-generator-kql-1.7.0.jar`.)*

---

## Step 4: Verify the MCP Server Over Stdio (CLI Smoke Test)

You can test the exact JSON-RPC 2.0 stdio protocol directly from your terminal using the included Node.js smoke harness:

```bash
node tools/test_mcp_stdio.mjs
```

It starts `dmn-lsp-1.7.0-server.jar --mcp`, verifies `initialize`, `tools/list` (all **17** tools), `resources/list` (including `ui://dmn/workbench.html`), `resources/read`, `dmn_check`, `dmn_drg_graph` on `.dmn` XML, `dmn_evaluate`, `dmn_convert_to_decision`, and `dmn_workbench`.

---

## Step 5: Customizing the DMN Workbench MCP App UI

The interactive UI is built with `@modelcontextprotocol/ext-apps` and bundled into a single CSP-safe HTML file using `esbuild`:

```bash
cd editors/mcp-app
npm install
npm run build
```

This writes `editors/mcp-app/dist/workbench.html` and copies it into `dmn-lsp/src/main/resources/io/finmsg/dmn/lsp/workbench.html`.

**Fast iteration without rebuilding the JAR:** set the `DMN_MCP_APP_HTML` environment variable to `editors/mcp-app/dist/workbench.html` in your `mcp_config.json`; reopening the view immediately picks up your latest UI bundle.

---

## Related Documentation

- [LSP, VS Code Extension & MCP Server Guide](lsp-and-vscode-guide.md)
- [VS Code Plugin Tutorial](vscode-plugin-tutorial.md)
- [ADR-0024 — Pure-Java LSP, VS Code Extension & Bounded MCP](../architecture/adr/adr-0024-lsp-and-bounded-mcp-integration.md)
