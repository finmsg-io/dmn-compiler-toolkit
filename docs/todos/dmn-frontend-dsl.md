# `dmn-frontend-dsl` TODO

Last reviewed: 2026-12-04

`dmn-frontend-dsl` owns the ANTLR4-backed `.decision` authoring DSL parser (`DecisionDsl.g4`), immutable UTF-16 `SourceSpan` / `SourceLineIndex` / `FeelSourceMap`, comment-preserving canonical formatter (`DmnDslFormatter`), and DMN 1.6 protobuf lowerer (`DmnDslLowerer`).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| `.decision` grammar & DMN 1.6 lowering | `done` | `DecisionDsl.g4`, `DmnDslReader`, `DmnDslLowerer` |
| Full `SourceSpan` + UTF-16 LSP range mapping & `FeelSourceMap` | `done` | `SourceSpan`, `SourceLineIndex`, `FeelSourceMap` (multiline + non-BMP Unicode tests) |
| Comment-preserving idempotent formatter | `done` | `DmnDslFormatter` + `DmnDslCommentFormatterTest` (`format(format(x)) == format(x)`) |

## Next planned work

- Keep DSL syntax version independent from DMN XML and DMNIR wire versions; expand pattern examples as new adoption cases emerge.
