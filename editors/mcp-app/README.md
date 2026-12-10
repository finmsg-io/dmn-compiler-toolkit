# DMN Workbench MCP App

Single-file interactive MCP App (`ui://dmn/workbench.html`, MIME `text/html;profile=mcp-app`) built with `@modelcontextprotocol/ext-apps` and served directly by `dmn-lsp --mcp`.

## Capabilities

- **Interactive DRG Graph:** Layered SVG view of Inputs -> BKMs -> Decisions with click-to-inspect dependencies and Mermaid export. Works on both `.decision` DSL and `.dmn` XML models.
- **Live DMN Evaluator:** Calls `dmn_evaluate` via `app.callServerTool()` and displays decision outputs.
- **Diagnostics & Inline Tests:** Runs `dmn_check` and `dmn_test` directly from the workbench.
- **DMN XML / DMNIR -> `.decision` Converter:** Calls `dmn_convert_to_decision` to emit canonical `.decision` DSL.
- **Theme & Host Context:** Uses `applyDocumentTheme` + `applyHostStyleVariables` and optionally attaches summaries via `app.updateModelContext()`.

## Build the Embedded HTML Bundle

```bash
cd editors/mcp-app
npm install
npm run build
```

This bundles `src/app.js` + `src/index.html` into:
- `editors/mcp-app/dist/workbench.html`
- `dmn-lsp/src/main/resources/io/finmsg/dmn/lsp/workbench.html` (packaged inside `dmn-lsp-*-server.jar`)

For rapid UI iteration without rebuilding the JAR, set `DMN_MCP_APP_HTML` to `editors/mcp-app/dist/workbench.html`.

## Installing as a Local Antigravity Plugin (Optional)

Copy `plugin-template/` to `~/.gemini/config/plugins/dmn-workbench/` and update the paths in `mcp_config.json` to your local `dmn-lsp-*-server.jar` and workspace directory.
