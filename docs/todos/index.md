# Module TODOs and active backlog

Last reviewed: 2026-12-06

Module delivery status records the implemented foundation, not completion of all
security, correctness, operational or documentation work. Spark SQL and gRPC are
in the default reactor; that membership alone is not a production-readiness claim.
Historical checkpoints remain dated evidence and do not override the current backlog.

## Active work, in priority order

| ID | Priority | Work item | Status | Primary owner / acceptance |
| --- | --- | --- | --- | --- |
| HARD-02 | P1 | Reproduce and consolidate Spark SQL literal escaping | closed (`R14-06`) | [Hardening task, section 2](../dev/slices/security-correctness-hardening-task-2026-10-24.md); `SparkSqlLiterals.string` consolidated; `166/166` default & legacy generator tests + `3,437/3,437` native Spark 4.2.0 TCK pass; supported parser contract locked to default `spark.sql.parser.escapedStringLiterals=false` (deprecated legacy-parser full-TCK timeouts formally closed as unsupported legacy mode) |
| COVERAGE | P2 | Measured coverage baselines and enforcement | delivered (`R14-06`) | [Hardening task, section 4](../dev/slices/security-correctness-hardening-task-2026-10-24.md); `tools/verify_coverage_floors.py` + `docs/assets/coverage-floors-1.4.json` enforce calibrated per-module JaCoCo line floors in `.github/workflows/ci.yml` |
| P19.1 | P2 | Explicit TCK inventory/outcome regression ratchet | delivered (`R13-06`) | [Runner task](dmn-tck-runner.md); `tools/verify_tck_ratchet.py` + `docs/assets/tck-ratchet-baseline-3437.json` lock 3,437 cases across all 7 backends |
| TCK-COLD | P2 | Diagnose prior first-use timeout; evaluate warmup from measurements | planned | [Runner P19.2](dmn-tck-runner.md); later passing runs do not prove the cause or a fix |
| BENCH-003 | P2 | Continuous benchmark regression monitoring | baseline recorded (`R13-06`); scheduled CI unverified | [Benchmarks](dmn-benchmarks.md); reproducible baseline in `docs/assets/jmh-baseline-1.3.json` |
| RUST-OPT-01 | P2 | Generated Rust runtime & codegen optimization (stack-inline `Coeff`/`Text`, `u128` `DECIMAL128` `divide`/`power`, `evaluate_into`, `bind_cow`/`field_borrow`, dead `__ctx` elimination) | delivered (`R14-02b`) | [Rust Generator TODO](dmn-generator-rust.md#runtime-performance-tuning-and-optimization-opportunities-rust-opt-01); `66/66` tests + `3,437/3,437` Rust TCK; **#1 on ALL 3 tiers** (`3.52M–4.14M` Small, `884k–1.09M` Medium, `62.4k` Big [`5.51×` vs `1.3.0`]) |
| JAVA-OPT-01 | P2 | Generated Java tuning for complex BKM/record DRGs (demand-driven sub-DAG entrypoints, hoisted BigDecimal pool, zero-alloc COLLECT, scalar fast paths) | delivered (`R14-02b`) | [Java Generator TODO](dmn-generator-java.md#contents-section-3); `JAVA-OPT-01` & `JAVA-OPT-02` delivered (`13.7M` Small / `3.44M` Medium / `209k` Big) |
| FEEL-FUZZ-CI | P2 | Continuous randomized grammar fuzzing in CI | delivered (`R14-06`) | [Parser](dmn-feel-parser.md); `FeelContinuousFuzzTest` (deterministically seeded, prints exact repro command) + nightly/PR `.github/workflows/feel-fuzz.yml` |
| P17.4 | P2 | Smoke verification of published release packages | harness delivered (`R13-06`) | [Consumer smoke tests](dmn-smoke-test.md); `tools/verify_external_consumer.py` verified clean external Maven + CLI + Rust consumption |
| FOLLOW-UP | P2 | Concurrency guarantees and gRPC deployment boundaries | delivered (`R14-06`) | [Hardening task, section 6](../dev/slices/security-correctness-hardening-task-2026-10-24.md); `DmnRuntimeAndBackendConcurrencyTest` verifies 16-thread zero-leakage evaluation across Interpreter, Direct Java, Portable DMNIR Java, gRPC & distinct `ExternalJavaPolicy` instances; gRPC host boundary documented in [dmn-grpc TODO](dmn-grpc.md) |

The two cross-module task documents own implementation acceptance criteria; module
pages link to them. `planned` means delivery remains open; `proposed` means a future
initiative has not been accepted for implementation. `done` applies only to the
named deliverable with evidence. The former `ready` label is not proof of delivery.

## Completed milestones and continuing boundaries

- Release `1.2.0` delivered (2026-11-26): **3,407/3,407 (100.00%)** pinned official TCK parity
  (revision `5cd912f281831bc535e710aba435e16de198028a`) across all 7 execution backends
  (Portable DMNIR Java, Standalone Rust, Java Interpreter, Direct Generated Java, Native Spark SQL
  with 0 fallback, Generic gRPC, and Typed gRPC), portable structured DMNIR (`dmn-ir-protobuf`,
  `dmn-ir-codec`, schemas `0.0`–`0.11`), artifact-only DMN 1.3/1.5/1.6 XML regeneration
  (10,221/10,221 round-trip executions), and the `.decision` DSL + CLI (`dmn-frontend-dsl`,
  `dmn-compiler-1.2.0-cli.jar`). Stable DMNIR `v1` wire compatibility, canonical-wire hashing,
  DSL source spans/comment-preserving formatting, and VS Code/LSP support remain open for `1.3.0`.

Surefire shutdown cleanup is complete: full interpreter, Spark and typed gRPC TCK
runs each passed all 3,391 cases and exited cleanly under the final reporting
policy. [Lifecycle evidence](dmn-grpc.md#typed-service-execution-and-conformance-measurement)
records the cause, retained diagnostics and final typed rerun.

- Typed gRPC TCK conformance achieved (2026-10-29): **3,391/3,391 expected-result
  passes (100%)**, 3,494 completed typed RPCs, zero failed/error/unsupported/blocked
  cases. The directly replaced typed contract requires regenerated clients and
  servers. The old 55.53% baseline is retained separately; see the
  [passing typed record](../tck-conformance.md#typed-grpc-checkpoint-2026-10-29).

- Generic gRPC Evaluate TCK goal achieved locally (2026-10-27): **3,391/3,391**
  expected-result passes, 3,391 RPC attempts and completed responses through
  generated Java handlers over HTTP/2/protobuf. Zero failures/errors/blocks;
  typed services remain separate. See the [conformance record](../tck-conformance.md#generic-grpc-checkpoint-2026-10-27).

- DOC-01 documentation drift remediation completed locally (2026-10-26): public
  claims/evidence refreshed; current links and publication/orphan roles enforced;
  historical journals archived; strict MkDocs severities reviewed. All 49 tooling
  tests passed and all 166 Markdown pages classified, zero unclassified. See
  [completion evidence](../dev/slices/documentation-drift-remediation-task-2026-10-24.md#completion-evidence-2026-10-26).
  Policy/guide changes were committed and pushed in 256715d.

- All-case native Spark TCK goal achieved (2026-10-26): **3,391/3,391**
  official cases executed natively and matched expected results; **100% native,
  zero fallback**, zero failures, errors, compilation blocks or unknown routes.
  No static rejection counted as a pass. Pinned revision:
  `20274cd2ba9cad805db6114f331c743f4b2603a1`. The final invoke_007 binding fix
  changed exactly one route from fallback to native; other outcomes were identical.
  Maven exit 0, no shutdown warning. See
  [section 5 evidence](../dev/slices/security-correctness-hardening-task-2026-10-24.md#5-audit-expected-tck-rejections).
  The implementation, handover and retained accounting are published together in this checkpoint. Broader native FEEL and deferred
  legacy-parser timeouts remain outside this completed milestone.

- HARD-03 typed comparator dispatch and failure propagation are implemented and
  validated (2026-10-25): eight module tests and 25 focused official Java TCK
  cases passed. See [section 3 evidence](../dev/slices/security-correctness-hardening-task-2026-10-24.md#3-generated-comparator-reflection-and-failure-propagation).
  This is focused Java evidence; HARD-02's Spark timeouts remain deferred.

- HARD-01 external Java policy is implemented and validated (2026-10-25): default
  denial before class resolution, explicit exact-target permission, and host-owned
  policy across runtime, generated Java, Spark and gRPC. See the
  [implementation and checkpoint](../dev/slices/security-correctness-hardening-task-2026-10-24.md).
  The full Spark TCK retained 3,391 passing outcomes and identical routes; this run
  emitted a Surefire fork-shutdown warning, retained with its evidence.

- Earlier native milestones excluded compiler-rejected cases from execution.
  Those historical results did not satisfy the current all-3,391 requirement;
  the strict run above supersedes them. Static rejection cannot pass in the
  current runner, and every requested output must be present and match.
- Broader native FEEL support remains a separate extension. Bounded proofs
  can still route models outside this pinned TCK inventory to fallback.
- Spark SQL and gRPC default-reactor membership is implemented. Broader maturity,
  streaming, performance and contract-completion goals remain separately scoped.

## Default reactor modules

| Module | Delivered foundation | Open work / details |
| --- | --- | --- |
| `dmn-protobuf` | Semantic model and bindings | [Module scope](dmn-protobuf.md) |
| `dmn-ir-protobuf` | Portable structured DMNIR schema (`v1.0` + legacy `v0` `0.0`–`0.11`) | [Module scope](dmn-ir-protobuf.md); `R13-02` & `R13-06` delivered |
| `dmn-ir-codec` | Bounded wire decoding, canonical-wire SHA-256, and semantic verification | [Module scope](dmn-ir-codec.md); `R13-02` golden vectors `GV-01`..`GV-06` |
| `dmn-frontend-xml` | Supported-subset reader/writer | [Deferred model scope](dmn-frontend-xml.md) |
| `dmn-frontend-dsl` | ANTLR4 `.decision` DSL parser, UTF-16 `SourceSpan` / `FeelSourceMap`, comment-preserving formatter, and lowerer | [Module scope](dmn-frontend-dsl.md); `R13-03`, `R13-04`, `R13-07` delivered |
| `dmn-feel-parser` | FEEL parsing and bounded hostile-input tests | [Continuous fuzzing](dmn-feel-parser.md) |
| `dmn-semantic-analysis` | Semantic validation | [Module scope](dmn-semantic-analysis.md); rejection audit above |
| `dmn-runtime-ir` | Runtime IR contracts and lowering | [Future P20 dependency](dmn-runtime-ir.md) |
| `dmn-runtime` | Process-local interpreter | [Module scope](dmn-runtime.md); HARD-01 and concurrency follow-up above |
| `dmn-optimizer` | Optimization passes | [Module scope](dmn-optimizer.md); external-call policy must cover folding |
| `dmn-compiler` | Compilation facade, DMNIR producer/exporter, and CLI (`--format text\|json`, `sha256`) | [P20 proposal owner](dmn-compiler.md); `R13-03` CLI diagnostics delivered |
| `dmn-lsp` | Pure-Java LSP 3.17 server (`dmn-lsp-*-server.jar`) + bounded VS Code extension (`editors/vscode`) | [Module scope](dmn-lsp.md); `R13-05` & `R13-07` delivered |
| `dmn-generator-java` | AOT Java source generation | [Module scope](dmn-generator-java.md); HARD-03 verified |
| `dmn-generator-sparksql` | Generator, hybrid bridge and native executable-TCK milestone | [Current scope and extensions](dmn-generator-sparksql.md) |
| `dmn-grpc` | Contract, adapter generation and integration tests | [Module scope](dmn-grpc.md); deployment responsibility investigation above |
| `dmn-smoke-test` | Local external-consumer verification | [Published-package verification](dmn-smoke-test.md) (`R13-06` / `P17.4`) |

## Opt-in verification, benchmark, sample, and standalone modules

| Module | Delivered foundation | Open work / details |
| --- | --- | --- |
| `dmn-tck` | Pre-compiled `v1.0` `.dmnir` TCK archive (172 artifacts, 3,437 cases) | `R13-06a` & `R13-02` delivered (retained `1.2.0` `v0` fixtures under `dmn-ir-codec`) |
| `dmn-tck-runner` | Official runner and accounting (3,437/3,437 across all 7 backends) | [Ratchet, timeout and rejection work](dmn-tck-runner.md) (`R13-06` / `P19.1`) |
| `dmn-generator-rust` | Standalone zero-JVM Rust generator (3,437/3,437 TCK), `v1` SHA-256 parity, and offline tarball packager | [Module scope](dmn-generator-rust.md); `R13-02`, `R13-06`, `R13-07` delivered |
| `dmn-benchmarks` | Benchmark suite and summarization | [CI monitoring](dmn-benchmarks.md) |
| `dmn-models` | Sample models and streaming ingestion helpers | [Module scope](dmn-models.md) |

## Proposed future initiatives

- **P20: additional cross-language code generation** (Go/C++/Wasm): Rust is delivered in `1.2.0` (`dmn-generator-rust`); Go, C++, and Wasm remain deferred proposals owned by [the compiler backlog](dmn-compiler.md). Do not promise zero-GC or latency targets without reproducible evidence.
- **LSP/VS Code extension, DMNIR `v1` stabilization, and external-consumer gates**: scoped in `prompts/details/release-1.3-work-package.md` and [roadmap](../roadmap.md).
- **Spark streaming integration and comparative benchmarks**: remain [roadmap](../roadmap.md) work (targeted for `1.4.0`). Revalidate scope and evidence before assigning implementation priority.

## TCK & build-time performance optimization opportunities

Observed bottlenecks during full 3,437-case TCK runs (harness/compilation overhead rather than runtime evaluation latency; unimplemented candidate optimizations):

| Backend / area | Observed bottleneck | Candidate optimization |
| --- | --- | --- |
| Standalone Rust (`dmn-generator-rust`) | Each of the 172 generated crates inlines its own full copy of the Rust FEEL runtime (`decimal.rs`, `date.rs`, `generated_*.rs.txt`), causing `rustc`/LLVM to compile the same runtime 172 times (~2.2 min warm). | Extract the shared FEEL runtime into a single pre-compiled `dmn-rust-runtime` library crate (zero JVM dependency) so `rustc` compiles it once instead of 172 times. |
| Typed gRPC (`dmn-grpc` / `TypedGrpcTckExecution`) | Generates 172 separate `.proto` files and `javac`-compiles 12 batches of thousands of Protobuf message/stub classes (e.g., `0100-arithmetic` generates 1,087 request/response pairs), taking ~10–15 min before RPC execution (~seconds). | Cache compiled `protoc` + `javac` outputs keyed by model/schema hash and share common `TypedValue_*` wrapper messages across generated schemas. |
| Spark SQL (`OfficialTckSuiteTest`) | Executes 3,437 separate 1-row Spark queries (`newSession()` + 1-row `DataFrame` + temp view + full Catalyst planning ≈ ~100 ms/case, ~6 min total) with `NO_CODEGEN`. | Batch test cases sharing the same model into a single multi-row `DataFrame` (keyed by `case_id`) so Catalyst plans each model's CTE once per model instead of once per test case. |
| Portable DMNIR Java & Maven runs | `OfficialTckSuiteTest` batch-compiles all 172 generated Java engines upfront (~50 s) on every run; `-pl dmn-tck-runner -am` walks all 17 modules (~15–20 s). | Cache pre-compiled `.class` outputs keyed by `dmn-tck` `.dmnir` manifest hash; install reactor once (`mvn -o install -DskipTests`) for fast single-module `-pl dmn-tck-runner` runs. |
