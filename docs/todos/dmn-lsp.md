# `dmn-lsp` TODO

Last reviewed: 2026-12-10

`dmn-lsp` provides the pure-Java LSP 3.17 language server and bounded MCP stdio server (`dmn-lsp-*-server.jar`) backing the VS Code extension in `editors/vscode` and the interactive DMN Workbench MCP App in `editors/mcp-app`. See the [LSP & VS Code Extension Guide](../guides/lsp-and-vscode-guide.md) and [MCP Server & Workbench Tutorial](../guides/mcp-server-tutorial.md).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| Stdio JSON-RPC 2.0 LSP 3.17 server (`DmnLspServer`) | `done` | `DmnLspServerTest` |
| Unsaved cross-file overlays (`OverlayDmnModelResolver`) & stale-version discard | `done` | `DmnLspWorkspace`, `DmnLspServerTest` |
| Live diagnostics, comment-safe formatting, bounded completions, `dmn.runTests` | `done` | `DmnLspServerTest`, `editors/vscode/src/extension.ts` |
| Phase 2 (`R14-05`) & `R15-10`: `textDocument/hover`, cross-file `textDocument/definition`, `documentSymbol`, `codeLens`, `dmn/drgGraph` SVG/Mermaid Webview, `dmn.compileDmnIr`, `dmn.exportDmnXml`, `dmn.convertToDecision`, Test Explorer | `done` | `DmnLspSymbolIndex`, `DmnLspServerTest`, `editors/vscode/` |
| Bounded sandboxed MCP server (`R15-01`, `R15-02`, `R15-08`, `v1.5.0`): `--mcp --workspace <dir> [--allow-write]` with **11 tools** (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_evaluate`, `dmn_drg_graph` for `.decision` & `.dmn`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`, `dmn_synthesize_scenarios` for `.decision` & `.dmn`, `dmn_convert_to_decision`, `dmn_list_models`, `dmn_workbench`), pruned `resources/list`, prompts, and `ui://dmn/workbench.html` MCP App | `done` | `DmnMcpServer`, `DmnMcpServerTest`, `tools/test_mcp_stdio.mjs`, `editors/mcp-app/` |
| GraalVM Native Image `dmn-lsp` executable (`R15-11`) & GitHub Release `.vsix` attachment | `done` | `dmn-lsp/pom.xml` (`-Pnative-lsp`), `.github/workflows/native-cli.yml`, `.github/workflows/publish-release.yml` |

## Next planned work (`v1.6.0+`)

- **LSP editing & refactoring enhancements:** `references` / `rename` (`prepareRename`), `signatureHelp`, `codeAction` quick-fixes, and incremental `postMessage` pan/zoom updates in the VS Code DRG Preview.
- **MCP Workbench UI enhancements:** Auto-generated typed input forms in the Evaluate tab and click-to-inspect decision table rules.
- **VS Code Marketplace publication:** Publish `dmn-decision-dsl` to the Visual Studio Marketplace once publisher credentials are authorized (GitHub Release `.vsix` attachment is already automated).
- Graphical two-way DMN editing and step debugging remain intentionally out of scope.
