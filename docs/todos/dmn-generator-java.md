# `dmn-generator-java` TODO

<!-- generated-toc:start -->
## Table of contents

- [Current status](#contents-section-1)
- [Next planned work](#contents-section-2)
- [Runtime performance tuning and optimization opportunities (`JAVA-OPT-01`)](#contents-section-3)
<!-- generated-toc:end -->

Last reviewed: 2026-12-06

The `dmn-generator-java` module compiles Runtime IR directly into standalone, high-performance Java source code classes implementing the `GeneratedDecisionEngine` interface. Comparator dispatch now uses typed callables and propagates failures (HARD-03 validated; see the [hardening evidence](../dev/slices/security-correctness-hardening-task-2026-10-24.md#3-generated-comparator-reflection-and-failure-propagation)); it also provides pre-allocated slot evaluations, direct primitive operations, unboxed control flow, and deterministic hit policy evaluation.

<a id="contents-section-1"></a>
## Current status

| Priority | Work item | Status | Evidence |
| --- | --- | --- | --- |
| P5.1 | AOT Java source code generator | `done` | `DmnJavaGenerator`, `JavaCodeBuilder` |
| P5.2 | Strongly-typed `GeneratedDecisionEngine` interface | `done` | `GeneratedDecisionEngine` contract |
| P5.3 | Unboxed arithmetic & direct slot lowering | `done` | Compiles FEEL arithmetic and logic into native Java expressions |
| P5.4 | Decision table bytecode emission | `done` | Generates direct Java control flow for `UNIQUE`, `FIRST`, `COLLECT`, `RULE ORDER` tables |
| P6.1 | Full OMG DMN 1.5/1.6 TCK conformance | `done` | 100.00% strict self-verified conformance (**3,437 / 3,437** test cases, **6,874 / 6,874** Java backend outcomes across `optimized-generated-java` and `optimized-interpreter`) |
| P6.2 | Dual-engine value parity with `DmnRuntime` | `done` | Identical evaluation results verified across all official TCK fixtures |
| P14.3 | Package and class naming policy | `done` | Follows ADR-0016 naming specifications (`io.finmsg.dmn.gen`) |
| JAVA-OPT-01 | Generated Java & `DmnRuntime` Phase 1 tuning (hoisted `static final RuntimeType` constants, demand-driven `evaluateDecision` sub-DAG entrypoints, inline scalar `coerce`/`equal`, zero-alloc `checkFieldConstraints` & single-lookup `coerce`) | `done` | Forked JMH `1.37`: Small **5.36M ops/s**, Medium **2.30M ops/s**, Big OMG Ch. 11 **160.3k ops/s**; **3,437 / 3,437 (100.00%)** OMG DMN TCK PASS |
| JAVA-OPT-02 | Generated Java & `DmnRuntime` Phase 2 tuning (hoisted `static final BigDecimal` constant pool, zero-allocation `COLLECT SUM/COUNT/MIN/MAX` decision tables, constraint-free `bind` elision, unboxed `BigDecimal`/`String` arithmetic & comparisons, pre-sized `createContext`) | `done` | Forked JMH `1.37`: Small **13.70M ops/s** (`73 ns`, `4.48×` vs baseline, `261×` vs KIE), Medium **3.44M ops/s** (`291 ns`, `5.24×` vs baseline, `552×` vs KIE), Big OMG Ch. 11 **209.5k ops/s** (`4.77 µs`, `3.40×` vs baseline, `185×` vs KIE); **3,437 / 3,437 (100.00%)** OMG DMN TCK PASS on both Java engines |

<a id="contents-section-2"></a>
## Next planned work

| Priority | Work item | Status | Target / Evidence |
| --- | --- | --- | --- |
| P20 | Java-generator dependency of cross-language generation | `proposed` | Single proposal owner: [compiler P20](dmn-compiler.md) |
| JAVA-OPT-03 | Optional future headroom: generated Java `record` projections for `ItemDefinition` structs & BKM static inlining | `proposed` | Further headroom beyond `209.5k ops/s` on Big OMG Ch. 11 |

<a id="contents-section-3"></a>
## Runtime performance tuning and optimization opportunities (`JAVA-OPT-01`)

### Observed `1.3.0` benchmark baseline (`R14-02`, 2026-12-05)

On Windows x86_64 (OpenJDK `25.0.2+10-LTS`, `2,000` warmup + `10,000` measured single-threaded evaluations):

| Tier | `toolkit-generated-java` (`1.3.0`) | `toolkit-interpreter` (`1.3.0`) | Compiler vs. Interpreter |
| --- | ---: | ---: | ---: |
| `small-traffic-violation` | 546,126 ops/s (1.83 µs) | 53,431 ops/s (18.72 µs) | **10.2×** |
| `medium-abigone` (21 boolean decisions) | 276,643 ops/s (3.61 µs) | 45,182 ops/s (22.13 µs) | **6.1×** |
| `big-ch11-loan-origination` (11 decisions, 10 BKMs) | 13,430 ops/s (74.46 µs) | 11,677 ops/s (85.64 µs) | **1.15×** |

While `toolkit-generated-java` leads every engine across all 3 tiers (including **8.2×–89.7×** over Apache KIE `10.2.0` and **4.4×–7.9×** over jDMN AOT `10.2.0`), its speedup over our own interpreter compresses from **10.2×** on Small down to **1.15×** on `big-ch11-loan-origination` because:

1. **Full-DRG evaluation vs. demand-driven target evaluation:** `evaluate(Object[] slots)` computes all 11 decisions in the model on every invocation even when the caller only requests a single target decision (e.g. `Routing`), whereas partial DRG evaluation can skip independent branches (`Strategy`, `Adjudication`, etc.).
2. **Shared `DmnRuntime` helper dominance on heavy `DECIMAL128` math:** `Installment calculation` evaluates `(Amount * Rate / 12) / (1 - (1 + Rate / 12) ** -Term)` using 34-digit `BigDecimal` (`MathContext.DECIMAL128`) power and division helpers shared by both generated Java and the interpreter.
3. **BKM call & `Map`-backed record overhead:** Nested DMN contexts and BKM invocations still allocate intermediate `LinkedHashMap`s and perform string-keyed map lookups inside the generated code.

### Tuning and optimization opportunities

1. **Demand-driven per-decision entrypoints (`evaluate<Decision>(Object[] slots)`):** Emit targeted evaluation methods (or a bitmask/plan per root decision) that execute only the transitive closure of dependencies required by the requested decision, eliminating wasted computation on unrelated DRG branches.
2. **BKM inlining & direct static-method lowering:** Inline small/non-recursive BKMs (or emit direct typed static Java methods with primitive/specialized parameters) instead of boxing arguments into generic `Object[]` arrays and context maps.
3. **Typed record projections & field access:** For statically known DMN `ItemDefinition` record types, lower field accesses to generated Java `record` classes (or fixed-slot arrays) rather than `LinkedHashMap<String, Object>` lookups.
4. **Specialized `DECIMAL128` integer-exponent power fast path:** Optimize negative/positive integer exponents (`x ** -n`) in `DmnRuntime` using binary exponentiation in `BigDecimal` (`MathContext.DECIMAL128`) without intermediate logarithmic/general-power overhead, benefiting both `dmn-generator-java` and `DmnRuntime`.
5. **Pre-sized / pooled input slot templates:** Provide a zero-map typed adapter (`evaluateTyped(...)`) so callers do not rebuild `Object[]` from `Map<String, Object>` on every invocation.
