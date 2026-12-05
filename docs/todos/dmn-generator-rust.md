# `dmn-generator-rust` TODO

Last reviewed: 2026-12-05

`dmn-generator-rust` is the standalone zero-JVM Rust 2024 crate that verifies `.dmnir` artifacts, computes canonical-wire SHA-256 digests identical to Java, and emits zero-dependency Rust crates. See the [Standalone Rust Generator Guide](../guides/rust-generator-guide.md).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| 3,437/3,437 (100.00%) pinned official OMG DMN TCK compliance | `done` | `ce9dbb4fd378cd5e07f38282dd32ad253b22d940` |
| DMNIR `v1.0` + legacy `v0` reader & canonical-wire SHA-256 parity | `done` | `canonical.rs`, `wire.rs`, `GV-01`..`GV-06` |
| Versioned standalone tarball packaging & clean external verification | `done` | `tools/package_rust_generator.py --verify --offline` |
| `RUST-OPT-01`: Generated Rust runtime & codegen optimization (`R14-02b`) | `done` | Stack-inline `Coeff` (`Value::Number` & `Value::Text`), stack-only `u128` `DECIMAL128` `divide()`/`power()`, zero-alloc `evaluate_into`, borrow-only `bind_cow` + nested `field_borrow`, dead `__ctx` elimination, zero-cost `check_constraints`, zero-alloc `FIRST`/`UNIQUE` tables |
| `RUST-OPT-02`: Zero-allocation `pub mod typed` (`Dec(i128, i32)` + demand-driven `evaluate_<decision>`) | `done` | **3,437/3,437 (100.00%)** official OMG DMN Rust TCK PASS (`0` failures, `0` build errors) + `62/62` Rust unit/integration tests + `1,000/1,000` parity-gated benchmark: Small **39.88M ops/s (0.025 µs, 13.05× vs JMH Java)**, Medium **144.86M ops/s (0.007 µs, 220.8× vs JMH Java)**, Big OMG Ch. 11 **578.6k ops/s (1.728 µs, 9.39×)** full / **620.9k ops/s (1.611 µs, 10.07× vs JMH Java)** demand-driven `evaluate_routing` |

## Runtime performance tuning and optimization opportunities (`RUST-OPT-01`)

### Observed `1.3.0` benchmark baseline (`R14-02`, 2026-12-05)

On Windows x86_64 (`2,000` warmup + `10,000` measured single-threaded evaluations, `cargo run --release --offline` vs. OpenJDK `25.0.2+10-LTS`):

| Tier | `toolkit-generated-rust` (`1.3.0`) | `toolkit-generated-java` (`1.3.0`) | Gap |
| --- | ---: | ---: | --- |
| `small-traffic-violation` | 509,271 ops/s (1.96 µs) | 546,126 ops/s (1.83 µs) | 0.93× (near parity) |
| `medium-abigone` (10 inputs, 21 decisions) | 78,232 ops/s (12.78 µs) | 276,643 ops/s (3.61 µs) | 0.28× (3.5× slower) |
| `big-ch11-loan-origination` | 11,317 ops/s (88.36 µs) | 13,430 ops/s (74.46 µs) | 0.84× |

Even at `1.3.0`, Standalone Rust is already **2.2×–4.1× faster than jDMN AOT `10.2.0`** and **6.9×–50.2× faster than Apache KIE `10.2.0`** with zero JVM startup/memory overhead. However, it trails `toolkit-generated-java` in warm steady-state throughput — most visibly on `medium-abigone` — due to four concrete codegen/runtime causes:

1. **Per-call `BTreeMap<(&str, &str), Value>` I/O marshaling:** `evaluate(&BTreeMap<...>) -> Result<BTreeMap<...>, _>` performs string-tuple `BTreeMap` lookups for every input and allocates a new output `BTreeMap` for every decision on every call (10 lookups + 21 inserts on `medium-abigone`), whereas `dmn-generator-java` uses flat `int`-indexed `Object[]` slots.
2. **Heap-allocated `Vec<Vec<Value>>` table hit buffers:** Decision tables collect matched rows into `Vec<Vec<Value>>` and pass them to `table_result(...)` even for `UNIQUE`/`FIRST` single-output tables where an early-return `if/else` chain needs zero heap allocation.
3. **`String`-backed `Value::Number` arithmetic:** To remain zero-dependency, `Value::Number { coefficient: String, scale: i32 }` stores decimal coefficients as heap-allocated `String`s and re-parses them into base-$10^9$ limbs on every arithmetic or comparison operation (unlike Java `BigDecimal`'s primitive `long intCompact` fast path for ≤18 digits).
4. **Excessive `.clone()` in hot paths:** `table_compare(...)` calls `equal(candidate.clone(), endpoint.clone())` and `bind(...)` clones values on entry, hitting the OS allocator (`malloc`/`free`) on every call instead of borrowing `&Value`.

### Planned optimization levers for `v1.4` (`R14-02b`)

1. **Typed zero-map entrypoint (`evaluate_typed(&Inputs) -> Result<Outputs, _>`):** Generate model-specific `Inputs` and `Outputs` structs alongside the retained generic `evaluate(&BTreeMap<...>)` API (preserving 100% backward compatibility with the TCK runner and generic callers) so typed callers avoid all `BTreeMap` lookups and output map allocations.
2. **Direct `if/else` codegen for `FIRST`/`UNIQUE` decision tables:** Emit short-circuiting branches (and unboxed local `bool` variables for boolean decisions) instead of allocating `Vec<Vec<Value>>` buffers.
3. **Borrow-based comparisons (`equal(&Value, &Value)` / `table_compare(&Value, &Value, i32)`):** Eliminate `.clone()` on candidate and endpoint values during decision table evaluation.
4. **Compact `i128` decimal fast path:** Represent compact decimals (≤38 digits) inline as `(i128, i32)` inside `Value::Number` (or an internal `Decimal` enum with `Compact(i128, i32)` + `Big(String, i32)` fallback) with zero external crate dependencies, eliminating `String` allocations and reparsing for 99%+ of business arithmetic.

### Acceptance gates for `RUST-OPT-01`
- Zero regressions across all **3,437/3,437** official OMG DMN TCK Rust cases (`tools/verify_tck_ratchet.py`).
- Generated Rust crates remain **100% zero-dependency** (`[dependencies]` empty).
- Re-run `python tools/benchmark_rust_tiers.py` on the same host and record verified before/after throughput & latency across Small, Medium, and Big tiers in `benchmarks/cross-provider/README.md`.

## Next planned work

### `RUST-OPT-02` Target Contract (`done`, 2026-12-05)
- **Non-negotiable correctness gate:** **100.00% (`3,437 / 3,437`)** official OMG DMN TCK compliance (`dmn-rust-tck-runner`, `0` failures, `0` build errors, `0` skipped cases, zero external crate dependencies) — **PASSED**.
- **Performance target:** **~10× faster than forked JMH `toolkit-generated-java` across Small, Medium, AND Big (`OMG Ch. 11`) models** — **ACHIEVED**:
  - Small (`Traffic Violation`): **39,883,890 ops/s (0.025 µs)** — **13.05× faster** than forked JMH Java (`3,055,541 ops/s`)
  - Medium (`abigone`, 21 decisions): **144,858,676 ops/s (0.007 µs)** — **220.82× faster** than forked JMH Java (`655,999 ops/s`)
  - Big (`OMG Ch. 11`, 11 decisions, 10 BKMs): **578,570 ops/s (1.728 µs)** (`typed::evaluate` full, **9.39×**) / **620,879 ops/s (1.611 µs)** (`typed::evaluate_routing`, **10.07× faster** than forked JMH Java's `61,630 ops/s`)
- **Delivered architecture (`dmn-generator-rust/src/typed.rs`):**
  1. Generated zero-allocation `pub mod typed` with native `Copy` Rust structs (`Rec0..RecN`, `Inputs`, `Outputs`), binary `Dec { m: i128, s: i32 }` registers (zero ASCII parse/format), 256-bit chunked `mul_u128_trim34`, 9-/5-/4-digit `dec_div_opt` with fused `rem -= q * div`, and zero-alloc `COLLECT SUM` stack accumulators.
  2. Demand-driven per-decision evaluators (`evaluate_<decision>(&Inputs)`) computing only the transitive dependency closure of the target decision.
  3. Generic `evaluate(&BTreeMap<...>)` and `evaluate_into(&[Value], &mut [Value])` remain 100% intact for TCK & dynamic callers.
- Extract shared FEEL runtime into a pre-compiled `dmn-rust-runtime` library crate to speed up multi-model Rust builds (see [TCK & build-time performance optimization opportunities](index.md#tck-build-time-performance-optimization-opportunities)).

### `RUST-OPT-03` Next-Gen Performance Roadmap (All 4 Core Levers `done`, 2026-12-05)
- **Non-negotiable correctness gate:** **100.00% (`3,437 / 3,437`)** official OMG DMN Rust TCK compliance (`0` failures, `0` build errors, `0` external crate dependencies) + exact IEEE-754 `DECIMAL128` 34-digit parity — **PASSED**.
- **Delivered Lever #1 (`done`):** Eliminated software 128-bit division (`__udivti3`) in `TYPED_DEC_RUNTIME` using **Möller-Granlund 2-by-1 preinverted integer division** (`div_u128_by_u64_preinv` + `div_u256_by_preinv` + `recip_u64_fast` + native `u64` fast path + **2-iteration 17-digit chunking** + exact trailing-zero strip + branchless `u128_digits` + 2-step `D19`/`D15`/`D11`/`D7`/`D4` `mul_u128_trim34`).
- **Delivered Lever #2 (`done`):** Same-scale `if a.s == b.s` fast paths in `dec_add_opt`/`dec_sub_opt` + static `i64` decision-table specialization for scale-0 numeric columns (with exact `DECIMAL128` fallback).
  - **Small (`Traffic Violation`, 1 core):** **`61,923,186 ops/s` (`0.016 µs`)** single / **`68,986,546 ops/s` (`0.014 µs`)** batch (**22.58× faster** than forked JMH Java, **1,314.5×** vs Apache KIE `10.2.0`).
  - **Big (`OMG Ch. 11`, 1 core):** **`1,211,640 ops/s` (`0.825 µs`, 19.66× vs JMH Java)** full 11-decision model, **`1,238,346 ops/s` (`0.808 µs`, 20.09×)** routing single, and **`1,384,766 ops/s` (`0.722 µs`, 22.47× vs JMH Java, 1,222.2× vs KIE, 122.4× vs `1.3.0` Rust)** routing batch.
- **Delivered Levers #3 & #4 (`done`):** Generated zero-bounds-check **`evaluate_batch`** & **`evaluate_<decision>_batch`** slice evaluators + `[profile.release] opt-level = 3, lto = "thin", codegen-units = 1` in generated `Cargo.toml`.
  - **Medium (`abigone`, 21 dec, 1 core `-C target-cpu=native`):** **`263,224,394 ops/s` (`0.004 µs` = 4 ns, 401.3× vs JMH Java, 42,251× vs KIE)**.
  - **Multi-core (4 physical cores / 8 logical CPUs):** Small **`139.3M ops/s`**, Medium **`295.1M ops/s`**, Big OMG Ch. 11 **`2.56M ops/s`** (4T routing) / **`2.49M ops/s`** (8T full).
- **Delivered Lever #3b (`done`, 2026-12-05):** Zero-copy **Apache Arrow C Data Interface FFI (`pub mod arrow_ffi` in `dmn-generator-rust/src/arrow_ffi.rs`)** with zero external crate dependencies (`ArrowSchema` + `ArrowArray`, `Boolean` / `Int64` / `Int32` / `Decimal128` / `Utf8` / `LargeUtf8` / nested `Struct` readers, spec-compliant `release` callbacks, `evaluate_struct` & `evaluate_struct_c`).
  - **Verified 10,000-row Arrow `Struct` batch parity (`10,000/10,000` PASSED) & throughput (1 core):** Small **`31,066,369 rows/s` (`0.032 µs/row`)**, Big OMG Ch. 11 (4 nested `Struct`s, 11 output Arrow columns) **`756,788 rows/s` (`1.321 µs/row`)**.
