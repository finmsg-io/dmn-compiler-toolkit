# Capability maturity

Last reviewed: 2026-12-19 (`v1.5.2`)

This page is the canonical summary of product maturity. Detailed module ownership belongs in the
[module catalogue](modules.md), conformance counts belong in the
[TCK conformance record](tck-conformance.md), and milestones in the [roadmap](roadmap.md).

| Capability | Maturity | Evidence boundary |
| --- | --- | --- |
| Compiler, semantic analysis, Runtime IR, interpreter & tracing (`dmn-compiler`, `dmn-runtime`) | Established (`1.5.2`) | `3,437 / 3,437` (`100.00%`) self-verified OMG DMN TCK CL2/CL3 conformance (`ce9dbb4fd378cd5e07f38282dd32ad253b22d940`); 16-thread concurrency, `ExternalJavaPolicy` isolation, and zero-overhead-when-disabled `evaluateWithTrace(...)` verified |
| Static optimizer (`dmn-optimizer`) | Established | Constant folding, algebraic simplification, and rule pruning enabled by default; verified across all `3,437` TCK cases |
| Portable `DMNIR v1.0` (`dmn-ir-protobuf`, `dmn-ir-codec`) & `dmnir -> java` | Established | [ADR-0027](architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) wire contract; bit-for-bit Java ↔ Rust canonical SHA-256 parity; `3,437 / 3,437` (`172` `.dmnir` artifacts) |
| DMNIR → DMN `1.3` / `1.5` / `1.6` XML synthesis (`DmnIrScalarDmnExporter`) | Established | Artifact-only XML export verified across all `172` TCK artifacts (`3,437 / 3,437` round-trip parity on each of DMN `1.3`, `1.5`, and `1.6`) |
| Java source generator (`dmn-generator-java`) | Established | `3,437 / 3,437` (`100.00%`) TCK parity; `JAVA-OPT-01/02` JMH benchmarks (`13.70M` Small / `3.44M` Medium / `209.5k` Big ops/s on measured host) |
| Standalone Rust generator (`dmn-generator-rust`) & Arrow FFI | Established | Dynamic `evaluate(&BTreeMap)` API verified at `3,437 / 3,437` (`100.00%`) TCK with zero JVM / zero external crates; `pub mod typed` (`1,000`-case parity) and `pub mod arrow_ffi` (`10,000`-case parity) |
| Spark SQL pure-CTE generator (`dmn-generator-sparksql`) | Established | `3,437 / 3,437` (`100.00%`) native TCK passes (`0` fallback) on Spark `4.2.0`; batch (`946k` S / `358k` M / `52k` Big rows/s) & Structured Streaming integration tests |
| Apache Flink SQL pure-CTE generator (`dmn-generator-flinksql`) | Established (`1.5.2`) | `3,437 / 3,437` (`100.00%`) native TCK passes (`0` fallback) gated explicitly in release verification (`-Ptck-flink -Dtck.requireFull=true`) plus CI-verified streaming enrichment example; see [Flink SQL guide](guides/flink-sql-developer-guide.md) |
| Generic & Typed gRPC adapters (`dmn-grpc`, `dmn-grpc-native`) | Established (`1.5.1`) | `3,437 / 3,437` (`100.00%`) TCK over Netty HTTP/2 (`3,437` generic RPCs; `3,540` typed RPCs) plus zero-JDK `dmn-grpc-native` loopback HTTP/2 self-test |
| `.decision` Authoring DSL, DevX CLI, Policy Replay Diff & Synthesizer (`dmn-frontend-dsl`, `dmn-compiler`) | Established (`1.5.2`) | ANTLR4 grammar, canonical formatter, `fixture/v1` + `DmnValueCodec` + `dmn.outcome/1` exit codes, `init`/`doctor`/`check`/`format`/`lint`/`test --affected`/`watch`/`eval --trace`/`diff --format pr-md`/`sanitize`/`synthesize`/`counterfactual`/`build --profile`/`compile`/`export`; see [Authoring DSL guide](dsl.md) and [Decision Authoring Tutorial](guides/decision-authoring-tutorial.md) |
| Language Server (LSP 3.17) & VS Code extension (`dmn-lsp`, `editors/vscode`) | Established (`1.5.2`) | Live diagnostics, comment-safe formatting, completion, hover, cross-file definition, `signatureHelp`, `references`, safe `rename`, `codeAction` quick fixes, DRG preview, Try-Decision workbench (exact-decimal stepper, live gutters, target preflight, null provenance, overlap explainer, counterfactuals, trace replay), `.dmn`/`.dmnir` → `.decision` conversion, CI TypeScript check, early release VSIX gate, and SHA-256 checksummed VSIX; see [LSP & VS Code guide](guides/lsp-and-vscode-guide.md) |
| TCK runner, fuzzing & coverage gates (`dmn-tck-runner`, `FEEL-FUZZ-CI`) | Established | Automated `3,437`-case 8-backend ratchet (`verify_tck_ratchet.py`), calibrated JaCoCo line floors (`verify_coverage_floors.py`), and seeded nightly/PR FEEL fuzzing |
| Bounded MCP Server & DMN Workbench MCP App (`dmn-lsp --mcp`, `editors/mcp-app`) | Incubating (`1.5.2`) | 12 workspace-sandboxed stdio MCP tools (`dmn_check`, `dmn_evaluate --trace`, `dmn_diff_policy`, `dmn_convert_to_decision`, etc.), embedded `ui://dmn/workbench.html` MCP App, Codex plain-MCP setup, and CI stdio smoke test; see [MCP Server tutorial](guides/mcp-server-tutorial.md) |
| WebAssembly target (`dmn-generator-rust --target wasm`) | Incubating | Zero-dependency `wasm32-unknown-unknown` `cdylib` (`pub mod wasm_abi`) + `dmn_wasm_host.mjs`; verified across `0001`/`0087`/`0014` fixtures (strings, nulls, nested records, booleans, exact `DECIMAL128`, lists, error envelopes) under mandatory Node CI, Playwright browser E2E, and 4-model [Live WASM Playground](playground.md); see [WebAssembly guide](guides/webassembly-guide.md) |
| GraalVM Native Image `dmnc` CLI | Incubating | `META-INF/native-image/` metadata, `native-cli` profile, 3-OS CI binaries (`native-cli.yml`), and CLI parity checks; see [GraalVM Native guide](guides/graalvm-native-guide.md) |

Maturity labels describe evidence, compatibility, and supportability—not merely whether source code
exists. Claims for an individual release must link to evidence produced from that release.
