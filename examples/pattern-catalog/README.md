# Composable DMN Pattern Catalog Seed (`IDEA-014` / `R15-01`)

Reusable, self-tested `.decision` building blocks designed for both human authors and AI agents using the `dmn-mcp` server (`java -jar dmn-lsp-*-server.jar --mcp --workspace .`).

## Patterns Included

| Pattern | File | Purpose |
| --- | --- | --- |
| **Common Thresholds BKM Library** | [common-thresholds.decision](common-thresholds.decision) | Reusable `ApplyBpsFee` and `ClampAmount` BKMs |
| **Tiered Fee Schedule** | [tiered-fee-schedule.decision](tiered-fee-schedule.decision) | Cross-file import of `common-thresholds.decision` + `FIRST` decision table + inline tests |
| **Date-Window Eligibility** | [date-window-eligibility.decision](date-window-eligibility.decision) | Temporal `date` range eligibility window + inline tests |

## Verifying with CLI or MCP

```bash
# CLI
java -jar dmn-compiler/target/dmn-compiler-*-cli.jar test examples/pattern-catalog/tiered-fee-schedule.decision --format json
java -jar dmn-compiler/target/dmn-compiler-*-cli.jar test examples/pattern-catalog/date-window-eligibility.decision --format json
```
