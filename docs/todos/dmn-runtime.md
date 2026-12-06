# `dmn-runtime` TODO

<!-- generated-toc:start -->
## Table of contents

- [Current status](#contents-section-1)
- [Open follow-up work](#open-follow-up-work)
<!-- generated-toc:end -->

Last reviewed: 2026-10-24

`dmn-runtime` is the process-local interpreter for executable Runtime IR models (`RuntimeModel`). It operates with zero runtime dependencies on XML, ANTLR, or Protobuf reflection, evaluating dependency schedules, global and lexical slots, contexts, functions, closures, FEEL built-ins, and decision table hit policies.

<a id="contents-section-1"></a>
## Current status

| Priority | Work item | Status | Evidence |
| --- | --- | --- | --- |
| P0 | Process-local Runtime IR interpreter | `done` | `DmnRuntime` |
| P0 | FEEL null propagation & 3-valued logic | `done` | Evaluates FEEL nulls, overloads, and temporal operations |
| P0 | Decision table hit policies | `done` | Evaluates `UNIQUE`, `FIRST`, `COLLECT`, `RULE ORDER`, `OUTPUT ORDER` |
| HARD-01 | Default-deny external Java policy with exact-target permission | `done` | `ExternalJavaPolicy` + `DmnRuntimeAndBackendConcurrencyTest` |
| P1 | Full official CL2/CL3 TCK compliance | `done` | 100% strict self-verified conformance (3,437/3,437 cases); see [TCK conformance](../tck-conformance.md) |
| P1 | Dual-engine value parity with `dmn-generator-java` | `done` | 6,874/6,874 required Java backend outcomes pass (100% parity) |


## Open follow-up work

| ID | Priority | Work item | Status | Owner |
| --- | --- | --- | --- | --- |
| FOLLOW-UP | P2 | Verify concurrency/ownership guarantees with distinct evaluation inputs and policies | `done` (`R14-06`) | `DmnRuntimeAndBackendConcurrencyTest` (16-thread isolation verified) |
