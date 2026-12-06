# Composable DMN Pattern Catalog (`IDEA-014` / `R15-05`)

Reusable, self-tested `.decision` building blocks designed for both human authors (Java/Rust/WebAssembly library consumers) and AI coding agents using the bounded MCP server (`java -jar dmn-lsp-*-server.jar --mcp --workspace .`).

## Pattern Dependency Graph

```mermaid
flowchart LR
    CT["common-thresholds.decision\n(BKM Library)"] --> TFS["tiered-fee-schedule.decision"]
    CT --> PRF["payment-routing-and-fees.decision"]
    ISO["iso-validation-lib.decision\n(BKM Library)"] --> PRF
    DWE["date-window-eligibility.decision"]
    CRS["credit-risk-scoring.decision"]
    SLA["sla-escalation-matrix.decision"]
```

## Patterns Included

| Pattern | File | DMN Features Demonstrated |
| --- | --- | --- |
| **Common Thresholds BKM Library** | [common-thresholds.decision](common-thresholds.decision) | Reusable `ApplyBpsFee` and `ClampAmount` BKMs |
| **ISO Validation BKM Library** | [iso-validation-lib.decision](iso-validation-lib.decision) | Reusable `IsSupportedCurrency`, `IsSepaCountry`, `IsEnhancedReviewCountry`, and `IsPositiveAmount` BKMs |
| **Tiered Fee Schedule** | [tiered-fee-schedule.decision](tiered-fee-schedule.decision) | Single-file import (`common-thresholds.decision`) + `FIRST` decision table + inline tests |
| **Date-Window Eligibility** | [date-window-eligibility.decision](date-window-eligibility.decision) | Temporal `date` range eligibility window + inline tests |
| **Payment Routing & Fees** | [payment-routing-and-fees.decision](payment-routing-and-fees.decision) | **Multi-file diamond import** (`common-thresholds` + `iso-validation-lib`), constrained record `type tPaymentOrder`, `FIRST` table, conditional routing, 5 inline tests |
| **Credit Risk Scoring** | [credit-risk-scoring.decision](credit-risk-scoring.decision) | Constrained record `type tBorrower`, additive **`COLLECT SUM`** scorecard, `FIRST` risk grade table, 4 inline tests |
| **SLA Escalation Matrix** | [sla-escalation-matrix.decision](sla-escalation-matrix.decision) | **`UNIQUE`** 3-input decision table + derived boolean escalation decision, 3 inline tests |

## Verifying with CLI, JUnit, or MCP

```bash
CLI="dmn-compiler/target/dmn-compiler-1.4.0-cli.jar"

# 1. Execute inline tests across all patterns
java -jar "$CLI" test examples/pattern-catalog/tiered-fee-schedule.decision --format json
java -jar "$CLI" test examples/pattern-catalog/date-window-eligibility.decision --format json
java -jar "$CLI" test examples/pattern-catalog/payment-routing-and-fees.decision --format json
java -jar "$CLI" test examples/pattern-catalog/credit-risk-scoring.decision --format json
java -jar "$CLI" test examples/pattern-catalog/sla-escalation-matrix.decision --format json

# 2. Synthesize additional concrete boundary test blocks
java -jar "$CLI" synthesize examples/pattern-catalog/sla-escalation-matrix.decision

# 3. Compile multi-file model to portable DMNIR v1.0
java -jar "$CLI" compile examples/pattern-catalog/payment-routing-and-fees.decision --out build/payment-routing.dmnir

# 4. Run the automated Java library & round-trip test suite
mvn -o -pl dmn-compiler -Dtest=PatternCatalogAndLibraryExamplesTest test
```

See [examples/library-usage/README.md](../library-usage/README.md) for complete Java, Rust, and WebAssembly library consumption examples using these models.
