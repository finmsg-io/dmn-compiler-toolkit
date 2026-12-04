# `dmn-lsp`

Pure-Java Language Server Protocol (**LSP 3.17**) server for the `.decision` authoring DSL, powering the bounded VS Code extension in [`editors/vscode`](../editors/vscode/README.md).

## Design Principles

- **Single authoritative compiler:** Delegates 100% of parsing, import resolution, semantic analysis, formatting, and inline test execution to `dmn-compiler`, `dmn-frontend-dsl`, `DmnDslFormatter`, and `DmnDslTestRunner` (no duplicated TypeScript/JavaScript FEEL parser).
- **Zero extra runtime dependencies:** Implements JSON-RPC 2.0 `Content-Length` stdio framing directly in pure Java (`JsonCodec`, `DmnLspServer`) with bounded memory (`-Xmx256m`).
- **Clean module boundary:** Depends only on `dmn-compiler` (and `junit-jupiter` in test scope).

## Supported LSP 3.17 Capabilities

| Capability / Method | Behavior |
| --- | --- |
| `initialize` / `initialized` / `shutdown` / `exit` | Full lifecycle handshake and clean exit code (`0` after `shutdown`, `1` otherwise) |
| `textDocument/didOpen`, `didChange`, `didClose` | In-memory unsaved document overlays (`OverlayDmnModelResolver` resolves unsaved tabs before disk) |
| `textDocument/publishDiagnostics` | Live compiler & DSL diagnostics with 0-based UTF-16 `SourceSpan` ranges; stale-version discard |
| `$/cancelRequest` | Cancels in-flight requests (`-32800 Request cancelled`) |
| `textDocument/formatting` | Comment-preserving canonical formatting (`format(format(x)) == format(x)`) |
| `textDocument/completion` | Deterministic completions: record fields after `.`, symbols in scope, types, hit policies, core FEEL built-ins |
| `workspace/executeCommand` (`dmn.runTests`) | Runs inline `test "..."` blocks against unsaved overlays and returns structured pass/fail diffs |

## Build, Run & Test

```bash
# Run end-to-end framed JSON-RPC integration tests
mvn -pl dmn-lsp -am -Dtest=DmnLspServerTest -DfailIfNoTests=false test

# Build standalone shaded LSP server JAR (target/dmn-lsp-<version>-server.jar)
mvn -pl dmn-lsp -am package -DskipTests

# Launch over stdio (used by editors/vscode)
java -Xmx256m -jar dmn-lsp/target/dmn-lsp-1.2.0-server.jar
```

For full VS Code setup, configuration settings, and developer architecture, see the [LSP & VS Code Extension Guide](../docs/guides/lsp-and-vscode-guide.md).
