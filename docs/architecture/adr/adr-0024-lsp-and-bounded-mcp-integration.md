# ADR-0024 — Pure-Java LSP 3.17 Server, VS Code Extension & Bounded MCP Integration

| Field | Value |
| --- | --- |
| Status | Accepted |
| Decision | ADR-0024 |
| Date | 2026-12-06 |
| Modules | `dmn-lsp`, `editors/vscode`, `dmn-compiler` |

## Context

Authors writing `.decision` DSL models and AI coding agents assisting with DMN development need authoritative compiler diagnostics, comment-preserving formatting, cross-file navigation, DRG visualization, inline test execution, and scenario synthesis without duplicating parser or semantic rules in TypeScript or exposing unrestricted filesystem/shell access.

## Decision

1. **Zero-dependency Pure-Java LSP 3.17 server (`dmn-lsp`):** Implement `DmnLspServer` directly over stdio JSON-RPC 2.0 (`Content-Length` framing) with zero external LSP framework dependencies (no LSP4J). Reuse `DmnCompiler`, `DmnDslFormatter`, `DmnDslTestRunner`, and `OverlayDmnModelResolver` directly so editor diagnostics and unsaved multi-file overlays match the compiler bit-for-bit.
2. **Self-contained VS Code extension (`editors/vscode`):** Bundle `dmn-lsp-*-server.jar` inside the `.vsix` package for zero-setup installation, supporting live diagnostics, formatting, `.` field completions, hover, cross-file go-to-definition, offline read-only DRG preview (`dmn/drgGraph`), and `dmn.runTests` / `dmn.compileDmnIr` / `dmn.exportDmnXml` commands.
3. **Bounded, workspace-sandboxed MCP stdio server (`--mcp`):** Host `DmnMcpServer` inside the same `dmn-lsp-*-server.jar` (`--mcp --workspace <dir> [--allow-write]`), exposing 7 structured tools (`dmn_check`, `dmn_format`, `dmn_test`, `dmn_drg_graph`, `dmn_synthesize_scenarios`, `dmn_compile_dmnir`, `dmn_export_dmn_xml`) with strict canonical-path workspace containment (`SANDBOX_VIOLATION`), zero shell execution, and read-only default behavior.

## Alternatives Considered

- **TypeScript-only parser/validator in VS Code:** Would diverge from `dmn-feel-parser` and `dmn-semantic-analysis` and could not execute inline `test` blocks or synthesize witnesses.
- **LSP4J / external MCP SDK dependencies:** Adds transitive dependency weight and reflection surface to the standalone server fat JAR; the bounded protocol subset requires only a few hundred lines of deterministic pure Java.

## Consequences

- **Positive:** Single authoritative compiler engine powers CLI, VS Code, and AI coding agents; strict workspace sandboxing and read-only defaults prevent unintended filesystem writes.
- **Negative / Trade-offs:** Graphical two-way DMN editing, persisted diagram layout, and step debugging remain intentionally out of scope.

## References

- [ADR-0012 — Diagnostics as first-class objects](adr-0012-diagnostics-as-first-class-objects.md)
- [ADR-0028 — Release `1.5.0` capability selection](adr-0028-release-1-5-capability-and-topology-decision.md)
- [LSP, VS Code Extension & MCP Server Guide](../../guides/lsp-and-vscode-guide.md)
- [Authoring DSL (`.decision`) Guide](../../dsl.md)
