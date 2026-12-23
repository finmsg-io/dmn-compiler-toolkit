# Choose Your Path

Choose the question closest to your work, then follow the suggested reading path.

| Persona | Primary Question | Recommended Reading Path |
| --- | --- | --- |
| **Business / IT Sponsor** | Is this toolkit viable and low-risk for our organization? | [Assets & Evidence](architecture/toolkit-assets-and-differentiators.md) → [Business & IT Sponsors](guides/business-value-and-sponsors.md) → [DMN Conformance](tck-conformance.md) → [Performance & Methodology](guides/performance-and-benchmarks.md) |
| **Engineering Manager** | Can our team deliver, test, and govern decisions safely? | [Quickstart](getting-started.md) → [Capability Maturity](capabilities.md) → [Engineering Managers](guides/engineering-manager-guide.md) → [Build, CI & Releases](ci-and-publishing.md) |
| **DMN Modeler or Analyst** | Can I express, test, and verify decision tables cleanly? | [Authoring Tutorial](guides/decision-authoring-tutorial.md) → [Modeler & Analyst Guide](guides/modeler-guide.md) → [`.decision` Language](dsl.md) → [Table Verification & Counterfactuals](guides/ortools-formal-verification-guide.md) |
| **Application Developer** | How do I execute decisions in my application or service? | [Quickstart](getting-started.md) → choose a target ([Java](guides/developer-guide.md), [Rust & Arrow](guides/rust-generator-guide.md), or [WebAssembly](guides/webassembly-guide.md)) → [CLI Commands](reference/cli-commands.md) |
| **Data or Streaming Engineer** | How do I run decisions in Spark, Flink, DuckDB, KQL, or Kafka without UDFs? | [Supported Targets & Compatibility](architecture/backend-parity-matrix.md) → choose a platform ([Spark SQL](guides/spark-sql-developer-guide.md), [Flink SQL](guides/flink-sql-developer-guide.md), [DuckDB SQL](guides/duckdb-sql-developer-guide.md), [Microsoft KQL](guides/kql-developer-guide.md), or [Kafka Streams](guides/kafka-streams-developer-guide.md)) → [Test Data & Load Generation](guides/test-data-generation-guide.md) |
| **Security / SOC Analyst** | How do I audit legacy Microsoft Sentinel / ADX KQL rules for gaps and overlaps? | [Microsoft KQL Guide](guides/kql-developer-guide.md) → [CLI Commands (`dmnc import`)](reference/cli-commands.md) → [Table Verification & Counterfactuals](guides/ortools-formal-verification-guide.md) |
| **Enterprise / Systems Architect** | What are the wire contracts, execution boundaries, and trade-offs? | [Architecture Overview](architecture.md) → [Portable DMNIR (v1.0)](dmnir.md) → [Deployment & Security](reference/deployment-and-security.md) → [Architecture Specification](architecture/architecture-spec.md) → [ADRs](architecture/adr/generall-adr.md) |
| **IDE & AI Tooling Integrator** | How do editors and agents validate, preview, and diff models? | [VS Code Tutorial](guides/vscode-plugin-tutorial.md) · [MCP & Workbench](guides/mcp-server-tutorial.md) → [Codex Setup](guides/codex-mcp-setup.md) → [Interface Contracts (DevX v1)](specs/decision-devx-contracts-v1.md) |

---

## Try It in 60 Seconds

- **Zero-install browser demo:** Open the [Live WASM Playground](playground.md) to evaluate compiled DMN models directly in your browser.
- **Reference banking example:** Explore `examples/sanctions-triage/` (ISO 20022 `pacs.008` payment sanctions triage with inline tests, counterfactuals, KQL/DuckDB/DMNIR compilation, and deterministic load generation).
