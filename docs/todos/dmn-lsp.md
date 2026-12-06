# `dmn-lsp` TODO

Last reviewed: 2026-12-06

`dmn-lsp` provides the pure-Java LSP 3.17 language server (`dmn-lsp-*-server.jar`) backing the bounded VS Code extension in `editors/vscode`. See the [LSP & VS Code Extension Guide](../guides/lsp-and-vscode-guide.md).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| Stdio JSON-RPC 2.0 LSP 3.17 server (`DmnLspServer`) | `done` | `DmnLspServerTest` |
| Unsaved cross-file overlays (`OverlayDmnModelResolver`) & stale-version discard | `done` | `DmnLspWorkspace`, `DmnLspServerTest` |
| Live diagnostics, comment-safe formatting, bounded completions, `dmn.runTests` | `done` | `DmnLspServerTest`, `editors/vscode/src/extension.ts` |
| Phase 2 (`R14-05`): `textDocument/hover`, cross-file `textDocument/definition`, one-way read-only DRG preview (`dmn/drgGraph` + SVG/Mermaid Webview with last-good cache), `dmn.compileDmnIr`, `dmn.exportDmnXml` | `done` | `DmnLspSymbolIndex`, `DmnLspServerTest` (4/4 tests incl. `examples/data-quality-adoption/`), `editors/vscode/src/drgPreview.ts` |

## Next planned work

- Automated VSIX packaging & VS Code Marketplace publication (deferred until release authorization).
- Graphical two-way DMN editing and step debugging remain intentionally out of scope.
