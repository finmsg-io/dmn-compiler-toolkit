# Choose Your Path

Use this routing guide to jump straight to the right documentation for your role. All links lead into the same canonical guides, contracts, and evidence records — there are no duplicated role trees to drift out of sync.

| Persona | Primary Question | Recommended Reading Path |
| --- | --- | --- |
| **Business / IT Sponsor** | Is this toolkit viable and low-risk for our organization? | [Assets & Evidence](architecture/toolkit-assets-and-differentiators.md) → [Business Value & Adoption](guides/business-value-and-sponsors.md) → [DMN Conformance](tck-conformance.md) → [Performance & Benchmarks](guides/performance-and-benchmarks.md) |
| **Engineering Manager** | Can our team deliver, test, and govern decisions safely? | [Quickstart](getting-started.md) → [Capability Maturity](capabilities.md) → [Engineering Manager Guide](guides/engineering-manager-guide.md) → [Build, CI & Releases](ci-and-publishing.md) |
| **DMN Modeler or Analyst** | Can I author, validate, and prove decision tables without boilerplate? | [Authoring Tutorial](guides/decision-authoring-tutorial.md) → [Modeler & Analyst Guide](guides/modeler-guide.md) → [`.decision` Language](dsl.md) → [Table Verification & Counterfactuals](guides/ortools-formal-verification-guide.md) |
| **Application Developer (Java / Rust / Wasm)** | How do I compile and execute decisions in-process or over gRPC? | [Quickstart](getting-started.md) → [Java Developer Guide](guides/developer-guide.md) · [Rust & Arrow Guide](guides/rust-generator-guide.md) · [WebAssembly Guide](guides/webassembly-guide.md) → [Test Data & Load Generation](guides/test-data-generation-guide.md) |
| **Data, Streaming or Security Engineer** | How do I run zero-UDF decisions in Spark, Flink, DuckDB, KQL, or Kafka — or audit legacy KQL rules? | [Supported Targets & Compatibility](architecture/backend-parity-matrix.md) → [Spark SQL](guides/spark-sql-developer-guide.md) · [Flink SQL](guides/flink-sql-developer-guide.md) · [Microsoft KQL](guides/kql-developer-guide.md) · [DuckDB SQL](guides/duckdb-sql-developer-guide.md) · [Kafka Streams](guides/kafka-streams-developer-guide.md) → [Test Data & Load Generation](guides/test-data-generation-guide.md) |
| **Enterprise / Systems Architect** | What are the wire contracts, trust boundaries, and trade-offs? | [Enterprise Architect Guide](guides/architect-guide.md) → [Architecture Overview](architecture.md) → [Portable DMNIR (v1.0)](dmnir.md) → [Architecture Specification](architecture/architecture-spec.md) → [ADRs](architecture/adr/generall-adr.md) |
| **IDE & AI Tooling Integrator** | How do editors and AI agents validate, preview, explain, and audit models? | [VS Code Plugin Tutorial](guides/vscode-plugin-tutorial.md) · [LSP & VS Code Extension](guides/lsp-and-vscode-guide.md) · [MCP & Workbench (17 Tools)](guides/mcp-server-tutorial.md) → [Codex Plain-MCP Setup](guides/codex-mcp-setup.md) → [Decision DevX Contracts (v1)](specs/decision-devx-contracts-v1.md) |

---

## Try It in 60 Seconds

- **Zero-install browser demo:** Open the [Live WASM Playground](playground.md) to evaluate compiled DMN models directly in your browser.
- **Turnkey banking showcase:** Explore `examples/sanctions-triage/` (ISO 20022 `pacs.008` real-time payment sanctions triage with inline tests, counterfactuals, KQL/DuckDB/DMNIR compilation, and deterministic load generation).
