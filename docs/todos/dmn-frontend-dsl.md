# `dmn-frontend-dsl` TODO

Last reviewed: 2026-12-08

`dmn-frontend-dsl` owns the ANTLR4-backed `.decision` authoring DSL parser (`DecisionDsl.g4`), immutable UTF-16 `SourceSpan` / `SourceLineIndex` / `FeelSourceMap`, comment-preserving canonical formatter (`DmnDslFormatter`), and DMN 1.6 protobuf lowerer (`DmnDslLowerer`).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| `.decision` grammar & DMN 1.6 lowering | `done` | `DecisionDsl.g4`, `DmnDslReader`, `DmnDslLowerer` |
| Full `SourceSpan` + UTF-16 LSP range mapping & `FeelSourceMap` | `done` | `SourceSpan`, `SourceLineIndex`, `FeelSourceMap` (multiline + non-BMP Unicode tests) |
| Comment-preserving idempotent formatter | `done` | `DmnDslFormatter` + `DmnDslCommentFormatterTest` (`format(format(x)) == format(x)`) |

## Next planned work (`v1.5.0`)

- **`R15-09` (Grammar, formatter & DMN 1.5/1.6 ergonomics):**
  - Add `QUESTION : '?'` lexer token for FEEL unary tests; track brace/paren nesting in `feelBody` for multiline FEEL contexts; strip UTF-8 BOM; support Unicode FEEL identifiers, hyphenated `#explicit-id` refs, quoted `typeRef`, inline `list<T>`, built-in `range`, and explicit diagnostics for unknown import aliases / duplicate names.
  - Preserve multiline FEEL in `DmnDslFormatter`, apply `formatName()` on quoted table output column names, align decision table `|`/`=>` columns, and canonicalize hit-policy casing.
  - Add `output_values` (for `priority`/`output order` tables) and rule annotations; resolve imported `requires`/`uses` by name instead of `input_`/`bkm_` ID prefixes; add partial AST error recovery; add DMN XML → `.decision` decompiler (`DmnDslDecompiler`).
- Keep DSL syntax version independent from DMN XML and DMNIR wire versions; expand pattern examples as new adoption cases emerge.
