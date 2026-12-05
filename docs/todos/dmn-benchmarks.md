# `dmn-benchmarks` TODO

<!-- generated-toc:start -->
## Table of contents

- [Current status](#contents-section-1)
- [Next planned work](#contents-section-2)
- [Why `dmn-compiler-toolkit` is faster than third-party DMN engines (`R14-02` analysis)](#contents-section-3)
<!-- generated-toc:end -->

Last reviewed: 2026-12-05

The `dmn-benchmarks` module owns JMH microbenchmarks, reference DMN model provider registries (`ReferenceModelRegistry`), realistic data-driven payload generators (`BenchmarkDataGenerator` via `net.datafaker`), and multi-threaded scalability evidence capture.

<a id="contents-section-1"></a>
## Current status

| Priority | Work item | Status | Evidence |
| --- | --- | --- | --- |
| P7.1 | Baseline scalar arithmetic JMH benchmark | `done` | `ScalarArithmeticBenchmark` |
| P7.1 | Decision-table matching JMH benchmark | `done` | `TrafficViolationBenchmark` |
| P7.1 | Financial risk DRG evaluation JMH benchmark | `done` | `CreditApprovalBenchmark` |
| P7.1 | Synthetic payload generator (`net.datafaker`) | `done` | `BenchmarkDataGenerator` |
| P7.1 | Benchmark integrity and Data Quality corpus tests | `done` | `BenchmarkIntegrityTest`, `DataQualityCorpusTest` |
| P7.2 | Complex model JMH benchmarks (`originations`, `ranked-loan-products`) | `done` | `OriginationsBenchmark`, `RankedLoanProductsBenchmark` |
| P7.3 | Phase-isolated compiler benchmarks | `done` | `CompilerPhaseBenchmark` (XML, FEEL, Semantic, Lowering, Optimization) |
| BENCH-002 | Multi-threaded scalability suite (1/2/4/8 threads) & GC profiling | `done` | `dmn-benchmarks/scripts/run-scalability.ps1` (`jmh-*.json`) |
| BENCH-002 | Automated scalability summarizer & Markdown/CSV generation | `done` | `tools/summarize_scalability_benchmarks.py` (`scalability-summary.md`) |

<a id="contents-section-2"></a>
## Next planned work

| Priority | Work item | Status | Target / Evidence |
| --- | --- | --- | --- |
| BENCH-003 | Continuous regression monitoring in CI | `planned` | Existing suite/summarizer delivered; scheduled CI threshold enforcement and baseline acceptance remain unverified |

<a id="contents-section-3"></a>
## Why `dmn-compiler-toolkit` is faster than third-party DMN engines (`R14-02` analysis)

In the `R14-02` parity-gated cross-provider benchmark (`benchmarks/cross-provider/README.md`, 2026-12-05, OpenJDK `25.0.2+10-LTS`), `toolkit-generated-java` outperforms Apache KIE `10.2.0` by **53.9×** on Small (`Traffic Violation`), **89.7×** on Medium (Apache KIE's own 21-decision `abigone.dmn`), and **8.2×** on Big (OMG Chapter 11 Loan Origination), and outperforms Goldman Sachs jDMN `10.2.0` AOT-compiled Java by **4.4×–7.9×**.

### Architectural reasons for the speedup

1. **Ahead-of-time compilation to flat `int`-indexed slot arrays (`ADR-0001`, `ADR-0009`):**
   - Interpreted engines (Apache KIE `10.2.0`, jDMN interpreter, FINOS Fluxnova `3.1.1`) allocate dynamic `DMNContext` / `Map` frames, resolve variable names by `String`, walk FEEL/decision-table ASTs, and dispatch event listeners on every evaluation.
   - `dmn-compiler-toolkit` resolves all names, types, hit policies, and topological evaluation order once at compile time (`dmn-semantic-analysis` + `dmn-optimizer`) and lowers the DRG into direct `int`-indexed `Object[]` slot reads/writes and straight-line Java bytecode.
2. **Reflection-free, minimal-dependency generated code (`ADR-0013`, `ADR-0017`):**
   - Generated classes contain zero reflection, zero XML/DMN model traversal, and minimal object allocation. HotSpot C2 aggressively inlines decision methods, applies escape analysis / scalar replacement, and allocates short-lived values via TLAB bump pointers.
   - Even compared against **jDMN AOT** (`goldmansachs-jdmn-aot-10.2.0`), which also generates Java classes, jDMN's generated code still carries per-call `ExecutionContext` / `AnnotationSet` / `EventListener` scaffolding and boxed `FEELLib` wrapper calls, whereas `dmn-generator-java` compiles straight to compact slot operations (`546k` vs. `125k` ops/s on Small; `276k` vs. `35k` ops/s on Medium).
3. **Zero-JVM native execution option (`dmn-generator-rust`):**
   - Via portable DMNIR `v1.0`, `dmn-generator-rust` emits zero-dependency native Rust binaries (`509k` ops/s Small, `78.2k` ops/s Medium, `11.3k` ops/s Big — **2.2×–4.1× faster than jDMN AOT** and **6.9×–50.2× faster than Apache KIE**) with sub-millisecond cold start and minimal RSS.

### Why the speedup ratio vs. Apache KIE varies across Small (`54×`), Medium (`90×`), and Big (`8.2×`)

- **Not PHREAK:** Apache KIE DMN (`kie-dmn-core`) does **not** use Drools' Rete/PHREAK rule engine for DMN evaluation; `DMNRuntimeImpl` evaluates DMN DRGs directly via topological node evaluation (`DTInvokerFunction` + `FEELImpl`).
- **Amdahl's Law on `DECIMAL128` financial math:** On `small-traffic-violation` and `medium-abigone`, workloads are pure scalar comparisons and boolean decision tables where framework/dispatch overhead dominates (`98 µs` and `324 µs` in KIE vs. `1.8 µs` and `3.6 µs` in Toolkit). On `big-ch11-loan-origination`, the `Installment calculation` BKM performs heavy 34-digit `BigDecimal` (`DECIMAL128`) compound-interest exponentiation and division plus 10 BKM calls and nested record allocations. Because that irreducible `BigDecimal` math becomes a large share of total latency in *both* engines, Amdahl's Law compresses the relative speedup to **8.2×**.
- **Per-decision overhead vs. arithmetic density:** `medium-abigone` has **21 lightweight boolean decisions**, so KIE pays its per-decision framework overhead 21 times (`89.7×` gap), whereas Ch. 11 has 11 heavier decisions where KIE's per-decision overhead is amortized over real arithmetic.
- **Partial vs. full DRG evaluation:** KIE's `evaluateByName(model, ctx, "Routing")` evaluates only `Routing` and its transitive dependencies, whereas `toolkit-generated-java`'s `evaluateDirect(slots)` currently evaluates all 11 decisions in the DRG on every call (tracked for optimization under [`JAVA-OPT-01`](dmn-generator-java.md#contents-section-3)).

### Related tuning roadmaps
- Java codegen tuning: [`JAVA-OPT-01`](dmn-generator-java.md#contents-section-3)
- Standalone Rust runtime & codegen tuning: [`RUST-OPT-01`](dmn-generator-rust.md#runtime-performance-tuning-and-optimization-opportunities-rust-opt-01)
