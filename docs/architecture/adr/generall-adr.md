

# Appendix A — Architecture Decision Records (ADR)

<!-- generated-toc:start -->
## Table of contents

- [A.1 Purpose](#contents-section-1)
- [Accepted decisions](#contents-section-2)
- [ADR lifecycle](#contents-section-3)
- [ADR template](#contents-section-4)
- [Future ADRs](#contents-section-5)
- [ADR management guidelines](#contents-section-6)
<!-- generated-toc:end -->


<a id="contents-section-1"></a>
## A.1 Purpose

Architecture Decision Records (ADRs) capture the rationale behind significant architectural decisions made during the development of the DMN Compiler Toolkit.

Terms used by the ADRs have their normative definitions in the project
[glossary](../../glossary.md).

While the architecture specification describes *what* the system is, ADRs explain *why* it was designed that way.

Each ADR documents:

* the problem being addressed
* the decision that was made
* the alternatives that were considered
* the consequences of the decision

ADRs provide historical context, improve maintainability, and help future contributors understand the reasoning behind architectural choices.

<a id="contents-section-2"></a>
## Accepted decisions

| ADR | Decision |
| --- | --- |
| [ADR-0001](adr-0001-compiler-architecture-instead-of-interpreter.md) | Compiler architecture instead of interpreter |
| [ADR-0002](adr-0002-protobuf-as-internal-semantic-representation.md) | Protobuf as internal semantic representation |
| [ADR-0003](adr-0003-vtd-xml-instead-of-dom-or-jaxb.md) | VTD-XML instead of DOM or JAXB |
| [ADR-0004](adr-0004-antlr-for-feel-parsing.md) | ANTLR for FEEL parsing |
| [ADR-0005](adr-0005-immutable-intermediate-representations.md) | Immutable intermediate representations |
| [ADR-0006](adr-0006-runtime-ir.md) | Runtime IR |
| [ADR-0007](adr-0007-compiler-pass-architecture.md) | Compiler pass architecture |
| [ADR-0008](adr-0008-runtime-without-xml-knowledge.md) | Runtime without XML knowledge |
| [ADR-0009](adr-0009-integer-based-runtime-references.md) | Integer-based runtime references |
| [ADR-0010](adr-0010-multi-backend-architecture.md) | Multi-backend architecture |
| [ADR-0011](adr-0011-deterministic-compilation.md) | Deterministic compilation |
| [ADR-0012](adr-0012-diagnostics-as-first-class-objects.md) | Diagnostics as first-class objects |
| [ADR-0013](adr-0013-no-reflection-in-generated-code.md) | No reflection in generated code |
| [ADR-0014](adr-0014-maven-multi-module-architecture.md) | Maven multi-module architecture |
| [ADR-0015](adr-0015-open-extension-model.md) | Open extension model |
| [ADR-0016](adr-0016-generated-java-package-and-naming-policy.md) | Generated Java package and class naming policy |
| [ADR-0017](adr-0017-runtime-independence-and-minimal-dependency-boundary.md) | Runtime independence and minimal dependency boundary |
| [ADR-0018](adr-0018-protobuf-schema-evolution-and-compatibility-contract.md) | Protobuf schema evolution and compatibility contract |
| [ADR-0019](adr-0019-generic-grpc-dynamic-value-schema.md) | Generic gRPC dynamic-value schema |
| [ADR-0020](adr-0020-distributed-sql-execution-model.md) | Distributed SQL execution model (pure-CTE lowering for Spark & Flink) |
| [ADR-0021](adr-0021-webassembly-backend-via-rust.md) | WebAssembly backend (`wasm32-unknown-unknown`) via `dmn-generator-rust` |
| [ADR-0022](adr-0022-kafka-streams-integration-and-outcome-contract.md) | Apache Kafka Streams `4.x` integration, lossless serdes (JSON, Protobuf, Avro decimal), and `dmn.outcome/1` envelope contract |
| [ADR-0023](adr-0023-kafka-streams-pluggable-execution-runtimes.md) | Pluggable Kafka Streams execution runtimes (hot-reloadable DMNIR, Linux Panama FFM Rust `cdylib`, and sandboxed embedded WASM) |
| [ADR-0024](adr-0024-lsp-and-bounded-mcp-integration.md) | Pure-Java LSP 3.17 server, VS Code extension & bounded MCP integration |
| [ADR-0025](adr-0025-runtime-ir-persistence-and-compatibility-boundary.md) | Runtime IR persistence and compatibility boundary |
| [ADR-0026](adr-0026-structured-portable-dmnir.md) | One authoritative structured portable DMNIR |
| [ADR-0027](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) | DMNIR `v1` wire compatibility, evolution policy, and canonical-wire digest |
| [ADR-0028](adr-0028-release-1-5-capability-and-topology-decision.md) | Release `1.5.0` capability selection and repository topology decision gate |
| [ADR-0029](adr-0029-microsoft-kql-backend.md) | Microsoft KQL backend (Azure Data Explorer, Microsoft Fabric & Microsoft Sentinel) |
| [ADR-0030](adr-0030-ortools-cpsat-formal-verifier.md) | Formal decision-table verification & counterfactual solving via Google OR-Tools CP-SAT |

---

<a id="contents-section-3"></a>
## ADR lifecycle

Each Architecture Decision Record progresses through one of the following states.

| Status     | Description                               |
| ---------- | ----------------------------------------- |
| Proposed   | Decision under discussion                 |
| Accepted   | Approved and implemented                  |
| Superseded | Replaced by another ADR                   |
| Deprecated | No longer recommended but still supported |
| Rejected   | Considered but intentionally not adopted  |

---

<a id="contents-section-4"></a>
## ADR template

Every Architecture Decision Record should follow a consistent structure.

```text
ADR-XXXX
Title
Status
Context
Decision
Alternatives Considered
Consequences
References
```

---

<a id="contents-section-5"></a>
## Future ADRs

Unnumbered future topics (such as incremental compilation strategy, runtime caching, bytecode versus source generation, and GraalVM native image sidecar topology) will be allocated sequential IDs starting from `ADR-0031` when formal architectural decisions are made. Do not reuse retired or previously accepted ADR numbers.

---

<a id="contents-section-6"></a>
## ADR management guidelines

Architecture Decision Records should be:

* version-controlled alongside the source code
* immutable once accepted (except for status updates)
* referenced from relevant documentation and code where appropriate
* reviewed as part of major architectural changes

When a decision is replaced, the original ADR should be marked **Superseded** and linked to its successor, preserving the historical reasoning.

---
