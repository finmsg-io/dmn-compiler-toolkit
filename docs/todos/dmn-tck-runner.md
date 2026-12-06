# `dmn-tck-runner` TODO

<!-- generated-toc:start -->
## Table of contents

- [Current status](#contents-section-1)
- [Open follow-up work](#contents-section-2)
<!-- generated-toc:end -->

Last reviewed: 2026-12-06

`dmn-tck-runner` executes the pinned official OMG DMN Technology Compatibility Kit (`tck-official`, revision `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`, **3,437 CL2/CL3 cases**) across all 7 execution backends with strict per-case accounting and zero silent exclusions. Current results and provenance live in the [TCK conformance record](../tck-conformance.md); historical 2026-10 Spark checkpoints are archived in [historical Spark checkpoints](../dev/history/spark-sql-checkpoints-through-2026-10-26.md).

<a id="contents-section-1"></a>
## Current status

| ID | Priority | Work item | Status | Evidence |
| --- | --- | --- | --- | --- |
| TCK-ALL-7 | P0 | `3,437 / 3,437` (`100.00%`) self-verified conformance across all 7 backends | `done` | `24,059 / 24,059` passing outcomes across Interpreter, Direct Java, Portable DMNIR Java, Standalone Rust, Native Spark SQL (`0` fallback), Generic gRPC, and Typed gRPC |
| P19.1 | P2 | Explicit TCK inventory/outcome regression ratchet | `done` (`R13-06`) | `tools/verify_tck_ratchet.py` + `docs/assets/tck-ratchet-baseline-3437.json` |
| DMN-XML-RT | P1 | DMNIR → DMN `1.3` / `1.5` / `1.6` XML round-trip parity | `done` | `3,437 / 3,437` on each version (`172 / 172` `.dmnir` artifacts) |

<a id="contents-section-2"></a>
## Open follow-up work

| ID | Priority | Work item | Status | Notes |
| --- | --- | --- | --- | --- |
| P19.2 (`TCK-COLD`) | P2 | Diagnose prior first-use timeout; evaluate warmup from measurements | `planned` | Later passing runs do not prove the root cause or a fix |
| `R15-04a` | P1 | Wire Apache Flink SQL backend into the `3,437`-case TCK harness (`100%` target) | `planned` | Tracked in `prompts/details/release-1.5-work-package.md` |
