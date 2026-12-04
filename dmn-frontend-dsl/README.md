# `dmn-frontend-dsl`

ANTLR4-backed textual authoring DSL (`.decision`) frontend that parses, formats, and lowers Git-friendly decision models into the canonical DMN 1.6 `Definitions` protobuf model (`dmn-protobuf`).

## Key Components

| Component | Responsibility |
| --- | --- |
| `DecisionDsl.g4` | ANTLR4 grammar for models, imports, types, inputs, BKMs, expressions, decision tables, inline `test` blocks, and hidden-channel `//` / `/* */` comments |
| `DmnDslReader` | Parses `.decision` text into `DslModel` or lowers directly to DMN 1.6 `Definitions` (with optional `FeelSourceMap`) |
| `SourceSpan` / `SourceLineIndex` / `FeelSourceMap` | Immutable start/end spans, ANTLR4 code-point ↔ UTF-16 offset conversion (including non-BMP surrogate pairs), and 0-based LSP 3.17 ranges across embedded FEEL and imports |
| `DmnDslFormatter` | Comment-preserving canonical formatter guaranteeing zero comment loss and strict `format(format(x)) == format(x)` idempotence |
| `DmnDslLowerer` | Lowers `DslModel` to DMN 1.6 protobuf (`read` remains formatting-invariant; `readWithSourceMap` populates `Node.source_location`) |

## Build & Test

```bash
mvn -pl dmn-frontend-dsl -am test
```

See the [Authoring DSL Guide](../docs/dsl.md) and [User Manual](../docs/guides/user-manual.md) for syntax, examples, and CLI usage.
