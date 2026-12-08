# `dmn-lsp` TODO

Last reviewed: 2026-12-08

`dmn-lsp` provides the pure-Java LSP 3.17 language server (`dmn-lsp-*-server.jar`) backing the bounded VS Code extension in `editors/vscode`. See the [LSP & VS Code Extension Guide](../guides/lsp-and-vscode-guide.md).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| Stdio JSON-RPC 2.0 LSP 3.17 server (`DmnLspServer`) | `done` | `DmnLspServerTest` |
| Unsaved cross-file overlays (`OverlayDmnModelResolver`) & stale-version discard | `done` | `DmnLspWorkspace`, `DmnLspServerTest` |
| Live diagnostics, comment-safe formatting, bounded completions, `dmn.runTests` | `done` | `DmnLspServerTest`, `editors/vscode/src/extension.ts` |
| Phase 2 (`R14-05`): `textDocument/hover`, cross-file `textDocument/definition`, one-way read-only DRG preview (`dmn/drgGraph` + SVG/Mermaid Webview with last-good cache), `dmn.compileDmnIr`, `dmn.exportDmnXml` | `done` | `DmnLspSymbolIndex`, `DmnLspServerTest` (4/4 tests incl. `examples/data-quality-adoption/`), `editors/vscode/src/drgPreview.ts` |
| Bounded sandboxed MCP server (`R15-01`, `R15-02`): `--mcp --workspace <dir> [--allow-write]` with 7 tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_drg_graph`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`, `dmn_synthesize_scenarios`) | `done` | `DmnMcpServer`, `DmnMcpServerTest` |

## Next planned work (`v1.5.0`)

- **`R15-08` (MCP server hardening & upgrades):** `toRealPath()` symlink-escape fix and export target containment check; resolve imports against `workspaceRoot`; structured parse diagnostics in `dmn_check`; redirect `System.out` → `System.err` in `DmnLspServerMain`; negotiate `protocolVersion`, add tool `annotations` (`readOnlyHint`, etc.) and `structuredContent`; add `dmn_evaluate`, MCP resources (`dmn://workspace/...` + `examples/pattern-catalog/`), MCP prompts, and expanded `DmnMcpServerTest`.
- **`R15-10` (LSP & VS Code fixes & capabilities):** Fix 1-based → 0-based `CompletionItemKind` icon mapping in `editors/vscode/src/extension.ts`; decouple reader thread + debounced worker for real `$/cancelRequest`; honor `rootUri`/`workspaceFolders` and recompute diagnostics for open dependents on imported file edits; retain last-good `DslModel` AST for mid-file completions; add `documentSymbol`, `references`/`rename`, `codeLens`, `signatureHelp`, and `codeAction`; wire `dmn.jvmArgs`, server restart/crash recovery, Test Explorer discovery + `request.include`, incremental `postMessage` DRG Preview with dark theme & pan/zoom, TextMate `collect sum` fix, and CI build for `editors/vscode`.
- **`R15-11` (Native `dmn-lsp` binary):** GraalVM Native Image `dmn-lsp` executable (LSP + MCP) for zero-JDK VS Code extension and ~20 ms MCP cold start.
- Automated VSIX packaging & VS Code Marketplace publication (release attachment in `R15-07`; Marketplace publishing deferred until release authorization).
- Graphical two-way DMN editing and step debugging remain intentionally out of scope.
