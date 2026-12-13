# End-to-End Adoption Walkthrough (`R16-10`)

This walkthrough demonstrates the complete day-to-day DMN adoption lifecycle on the canonical **Payment Release Policy** (`payment-release-v1.decision` → `payment-release-v2.decision`, [acceptance-spec.md](acceptance-spec.md)):

**`import / check` → `edit & test` → `synthesize` → `explain (--trace)` → `replay diff` → `package (DMNIR v1.0 + Generated Java)`**

## 1. Check & Run Inline Tests

```bash
CLI="dmn-compiler/target/dmn-compiler-1.5.1-cli.jar"

java -jar "$CLI" check examples/adoption-walkthrough/payment-release-v1.decision
java -jar "$CLI" test  examples/adoption-walkthrough/payment-release-v1.decision
```

## 2. Synthesize Boundary Test Scenarios

```bash
java -jar "$CLI" synthesize examples/adoption-walkthrough/payment-release-v1.decision
```

## 3. Explain a Decision with Interpreter Tracing (`R16-07`)

Evaluate a high-risk payment where multiple `FIRST` rules match (`matchedRuleIds = [0, 1, 2, 3]`) and rule `0` wins (`selectedRuleIds = [0]`):

```bash
java -jar "$CLI" eval examples/adoption-walkthrough/payment-release-v1.decision \
  --input '{"Payment":{"Amount":150000,"Currency":"USD","Channel":"INSTANT","CountryRisk":"HIGH","Sanctioned":false}}' \
  --trace --format json
```

## 4. Replay Policy Changes Against a Bounded Dataset (`R16-08`)

Compare `v1` against `v2` over `dataset.json` using FEEL-aware equality:

```bash
java -jar "$CLI" diff \
  examples/adoption-walkthrough/payment-release-v1.decision \
  examples/adoption-walkthrough/payment-release-v2.decision \
  --dataset examples/adoption-walkthrough/dataset.json \
  --format json
```

Expected summary on the 6-case dataset: `outputChangedCases = 2`, `traceChangedOnlyCases = 1`, `unchangedCases = 3`, `errorCases = 0`. Unchanged results establish equivalence **only** for the supplied dataset.

## 5. Package for the Default Target (`DMNIR v1.0` + Generated Java)

```bash
java -jar "$CLI" compile examples/adoption-walkthrough/payment-release-v2.decision \
  --out target/payment-release-v2.dmnir
```

Then embed the compiled model via `DmnJavaGenerator` (verified in `AdoptionWalkthroughEndToEndTest`).

## Optional Secondary Deployment Targets

From the exact same `payment-release-v2.dmnir` or Runtime IR artifact, you can optionally target:
- **Standalone Rust / Arrow FFI / WebAssembly (`--target wasm`)** via `dmn-generator-rust`
- **Apache Spark SQL** via `dmn-generator-sparksql`
- **Apache Flink SQL** via `dmn-generator-flinksql` (see `examples/flink-streaming-enrichment/`)
- **Generic or Typed gRPC** via `dmn-grpc`

## CI Verification

```bash
mvn -pl dmn-generator-java -am -Dtest=AdoptionWalkthroughEndToEndTest test
```
