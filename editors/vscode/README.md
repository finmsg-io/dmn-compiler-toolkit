# DMN Decision DSL — VS Code Extension (`editors/vscode`)

Thin, zero-duplication VS Code extension for authoring FinMsg `.decision` DMN models.

## Architecture

- **One authoritative compiler:** All diagnostics (DSL, embedded FEEL, semantic, cross-file imports), comment-preserving formatting, symbol/record-field completions, and inline `test "..."` execution delegate 100% over LSP 3.17 stdio JSON-RPC to the JVM `dmn-lsp` server.
- **Bounded memory & startup:** `dmn-lsp` launches with `-Xmx256m` and zero third-party JSON-RPC/LSP runtime dependencies.

## Prerequisites & JDK Discovery

- **Java 25+** (discovered in order: `dmn.javaPath` setting → `$JAVA_HOME/bin/java` → `java` on `PATH`).
- Build the standalone `dmn-lsp` server JAR from the repository root:

```bash
mvn -pl dmn-lsp -am package -DskipTests
```

This produces `dmn-lsp/target/dmn-lsp-1.2.0-server.jar`, which the extension discovers automatically in the workspace (or configure `dmn.serverJar`).

## Building the Extension

```bash
cd editors/vscode
npm install
npm run compile
```
