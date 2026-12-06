# Library Usage Examples (`R15-05`)

Runnable, copy-pasteable examples showing how to embed **DMN Compiler Toolkit** as a library across **Java**, **Standalone Rust**, and **WebAssembly (`wasm32`)** using the composable models in [`examples/pattern-catalog/`](../pattern-catalog/README.md).

---

## 1. Java Library Embedding (`dmn-compiler` + `dmn-runtime`)

### Maven Dependencies

```xml
<dependency>
    <groupId>io.finmsg.dmn</groupId>
    <artifactId>dmn-compiler</artifactId>
    <version>1.4.0</version>
</dependency>
```

### Complete Walkthrough

See [`JavaLibraryExample.java`](JavaLibraryExample.java) for a self-contained Java reference showing all four core library workflows:

1. **Compile & Evaluate a Multi-File `.decision` Model (`DmnCompiler` + `DmnCompiledModel`):**
   Loads `payment-routing-and-fees.decision` (which imports `common-thresholds.decision` and `iso-validation-lib.decision`) via `FilesystemDmnModelResolver`, compiles once with `DmnCompilerOptions.optimized()`, and evaluates structured record inputs (`Map.of("Order", Map.of(...))`) safely and deterministically.
2. **Run Inline `.decision` Tests Programmatically (`DmnDslTestRunner`):**
   Executes all embedded `test "..."` blocks in CI or build plugins and inspects `TestReport.allPassed()`.
3. **Synthesize Boundary Witnesses (`DmnScenarioSynthesizer`):**
   Analyzes decision tables (`tiered-fee-schedule.decision`, `sla-escalation-matrix.decision`, `credit-risk-scoring.decision`) to derive minimal concrete input witnesses and emit runnable `.decision` `test "..."` blocks.
4. **Produce Portable `DMNIR v1.0` & Export Conforming DMN 1.6 XML (`DmnIrScalarProducer`, `DmnIrCanonicalizer`, `DmnIrScalarDmnExporter`):**
   Produces canonical-wire `.dmnir` bytes, computes the deterministic SHA-256 digest (`sha256:...`), and exports standard DMN `1.6` XML from the `.dmnir` artifact alone.

### Automated Verification

Every workflow in [`JavaLibraryExample.java`](JavaLibraryExample.java) and every model in [`examples/pattern-catalog/`](../pattern-catalog/) is verified end-to-end by `PatternCatalogAndLibraryExamplesTest`:

```bash
mvn -o -pl dmn-compiler -Dtest=PatternCatalogAndLibraryExamplesTest test
```

---

## 2. Standalone Rust Library Embedding (`dmn-generator-rust`)

Compile `payment-routing-and-fees.decision` to `.dmnir`, then emit a zero-dependency Rust crate (`[dependencies]` stays empty):

```bash
# 1. Compile multi-file .decision model to portable DMNIR v1.0
java -jar dmn-compiler/target/dmn-compiler-1.4.0-cli.jar compile \
  examples/pattern-catalog/payment-routing-and-fees.decision \
  --out build/payment-routing.dmnir

# 2. Generate standalone Rust crate
cd dmn-generator-rust
cargo run --release --offline -- \
  --input ../build/payment-routing.dmnir \
  --out ../build/payment-routing-rs \
  --crate-name payment_routing_dmn
```

Then embed the generated crate in any Rust service via either the dynamic API or the zero-allocation `pub mod typed` API:

```rust
use std::collections::BTreeMap;
use payment_routing_dmn::{evaluate, Value};

let mut order = BTreeMap::new();
order.insert("Amount".into(), Value::Number("200000".into()));
order.insert("Currency".into(), Value::Text("USD".into()));
order.insert("Country".into(), Value::Text("US".into()));
order.insert("Segment".into(), Value::Text("CORPORATE".into()));

let mut inputs = BTreeMap::new();
inputs.insert("Order".into(), Value::Context(order));

let outputs = evaluate(&inputs).expect("DMN evaluation succeeded");
println!("RoutingChannel = {:?}, SettlementFee = {:?}",
    outputs.get("RoutingChannel"),
    outputs.get("SettlementFee"));
```

---

## 3. WebAssembly Library Embedding (`--target wasm` + Node.js / Browser)

Emit a standalone `wasm32-unknown-unknown` crate + zero-dependency ES module wrapper (`dmn_wasm_host.mjs`):

```bash
# 1. Generate WebAssembly crate from DMNIR v1.0
cd dmn-generator-rust
cargo run --release --offline -- \
  --input ../build/payment-routing.dmnir \
  --out ../build/payment-routing-wasm \
  --crate-name payment_routing_wasm \
  --target wasm

# 2. Build the size-optimized release .wasm binary
cd ../build/payment-routing-wasm
rustup target add wasm32-unknown-unknown
cargo build --release --target wasm32-unknown-unknown

# 3. Execute in Node.js using the provided example script
node ../../examples/library-usage/wasm-node-example.mjs \
  ./dmn_wasm_host.mjs \
  ./target/wasm32-unknown-unknown/release/payment_routing_wasm.wasm
```

See [`wasm-node-example.mjs`](wasm-node-example.mjs) and the full [WebAssembly Usage Guide](../../docs/guides/webassembly-guide.md) for browser, Cloudflare Workers, and raw polyglot C-ABI (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`) integration.
