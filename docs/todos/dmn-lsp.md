# `dmn-lsp` TODO

Last reviewed: 2026-12-04

`dmn-lsp` provides the pure-Java LSP 3.17 language server (`dmn-lsp-*-server.jar`) backing the bounded VS Code extension in `editors/vscode`. See the [LSP & VS Code Extension Guide](../guides/lsp-and-vscode-guide.md).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| Stdio JSON-RPC 2.0 LSP 3.17 server (`DmnLspServer`) | `done` | `DmnLspServerTest` |
| Unsaved cross-file overlays (`OverlayDmnModelResolver`) & stale-version discard | `done` | `DmnLspWorkspace`, `DmnLspServerTest` |
| Live diagnostics, comment-safe formatting, bounded completions, `dmn.runTests` | `done` | `DmnLspServerTest`, `editors/vscode/src/extension.ts` |

## Next planned work

- Automated VSIX packaging & VS Code Marketplace publication (deferred until release authorization).
- Read-only DRG preview (deferred post-1.3.0; graphical DMN editing and step debugging remain out of scope).
