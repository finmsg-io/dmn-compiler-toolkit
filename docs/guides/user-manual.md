# User Manual

This manual walks through the complete **DMN Compiler Toolkit** workflow from authoring a decision to executing it deterministically across Java, Rust, Spark SQL, gRPC, or standards-compliant DMN XML.

> **Release story:** *Author a decision in VS Code, test it immediately, compile a versioned `.dmnir` `v1.0` artifact with a canonical SHA-256 digest, and run it consistently in Java or standalone Rust.*

---

## 1. Prerequisites

| Tool | Required Version | Used For |
| --- | --- | --- |
| **JDK** | JDK 25+ | Compiler, CLI (`dmn-compiler-*-cli.jar`), LSP (`dmn-lsp-*-server.jar`), Java runtime |
| **Maven** | 3.9+ | Building from source or embedding Maven library artifacts |
| **Rust / Cargo** | Rust 2024 edition (`rustc` 1.85+) | Optional: compiling and running zero-JVM Rust code generated from `.dmnir` |
| **VS Code** | 1.90+ | Optional: authoring `.decision` files with live diagnostics, formatting, and Test Explorer |

---

## 2. Authoring Decisions (`.decision` DSL or DMN XML)

You can author models in either:

- **DMN XML** (`DMN 1.3`, `DMN 1.5`, or `DMN 1.6`), or
- **The `.decision` authoring DSL** — a concise, Git-friendly textual language lowered to the exact same DMN 1.6 semantic model (see [Authoring DSL](../dsl.md)).

### Multi-file example (`examples/data-quality-adoption/`)

A reusable Business Knowledge Model (BKM) library (`dq-library.decision`):

```decision
// Reusable Data Quality BKM Library
model DataQualityLibrary
namespace "urn:finmsg:examples:dq-library"

bkm IsNonEmpty(val: string): boolean
  = val != null and string length(val) > 0

bkm IsValidIsoCurrency(code: string): boolean
  = code = "EUR" or code = "USD" or code = "GBP" or code = "CHF" or code = "JPY"
```

A decision model importing the library (`payment-quality-check.decision`):

```decision
model PaymentQualityCheck
namespace "urn:finmsg:examples:payment-quality"

import DQ from "dq-library.decision" namespace "urn:finmsg:examples:dq-library"

type tPayment {
  Reference: string
  Currency: string
  Amount: number
  DebtorIban: string
}

input Payment: tPayment

decision ReleaseDecision: string
  requires QualityScore, Payment
  table FIRST {
    when QualityScore: number | Payment.Amount: number => ReleaseDecision: string
    | 100 | < 100000 => "AUTO_RELEASE"
    | 100 | >= 100000 => "MANUAL_REVIEW"
    | >= 75 | < 10000 => "MANUAL_REVIEW"
    | - | - => "REJECT"
  }

test "clean standard SEPA payment auto-releases" {
  given Payment = { Reference: "PAY-2026-0001", Currency: "EUR", Amount: 2500, DebtorIban: "DE89370400440532013000" }
  expect QualityScore = 100
  expect ReleaseDecision = "AUTO_RELEASE"
}
```

For live diagnostics, comment-preserving format-on-save, dot-completion, and VS Code Test Explorer integration, see the [LSP & VS Code Extension Guide](lsp-and-vscode-guide.md).

---

## 3. Using the Standalone CLI (`dmn-compiler-*-cli.jar`)

The standalone CLI (`dmnc` / `dmn-compiler-*-cli.jar`) exposes `check`, `format`, `test`, `synthesize`, `inspect`, `eval`, `diff`, `compile`, and `export` subcommands with both human-readable (`--format text`, default) and machine-readable (`--format json`) output.

### Exit codes

| Exit code | Meaning |
| ---: | --- |
| `0` | Success (all checks/tests passed) |
| `1` | Compilation, validation, formatting `--check`, inline test, or I/O failure |
| `2` | CLI usage error (unknown command, missing/invalid option) |

### Common CLI commands

```bash
# 1. Comment-preserving canonical format (idempotent: format(format(x)) == format(x))
java -jar dmn-compiler-cli.jar format payment-quality-check.decision --write
java -jar dmn-compiler-cli.jar format payment-quality-check.decision --check

# 2. Validate syntax, imports, types, and embedded FEEL (structured JSON diagnostics)
java -jar dmn-compiler-cli.jar --format json check payment-quality-check.decision

# 3. Execute inline `test` blocks (or synthesize minimal witness test scenarios)
java -jar dmn-compiler-cli.jar --format json test payment-quality-check.decision
java -jar dmn-compiler-cli.jar synthesize payment-quality-check.decision

# 4. Inspect a model schema or portable .dmnir artifact metadata & canonical SHA-256
java -jar dmn-compiler-cli.jar --format json inspect payment-quality-check.decision

# 5. Evaluate a model with optional interpreter tracing (matched vs. selected rules & dynamic dependencies)
java -jar dmn-compiler-cli.jar --format json eval payment-release-v1.decision --input @input.json --trace

# 6. Bounded policy replay diff between v1 and v2 over an explicit dataset (FEEL-aware equality)
java -jar dmn-compiler-cli.jar --format json diff payment-release-v1.decision payment-release-v2.decision --dataset dataset.json

# 7. Compile to portable DMNIR v1.0 and print the canonical-wire SHA-256 digest
java -jar dmn-compiler-cli.jar --format json compile payment-quality-check.decision --out payment-quality-check.dmnir

# 8. Export conforming DMN 1.6 (or 1.5 / 1.3) XML
java -jar dmn-compiler-cli.jar export payment-quality-check.decision --dmn-version 1.6 --out ./exported-xml
```

For a complete CI-tested adoption walkthrough (`check -> test -> synthesize -> eval --trace -> diff -> package`), see `examples/adoption-walkthrough/README.md`.

---

## 4. Portable DMNIR `v1.0` and Canonical SHA-256 Digests

Compiling a decision produces a self-contained binary `.dmnir` artifact conforming to the `v1.0` contract ([ADR-0027](../architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)):

- **Wire version:** `major = 1, minor = 0`, `semantics_version = "finmsg-dmnir/1"`, `required_capabilities = ["dmnir.v1"]`.
- **Legacy compatibility:** `1.3.0` Java and Rust consumers also read retained `1.2.0` `v0` (`0.0`–`0.11`) artifacts under the compatibility matrix, failing deterministically on unknown required capabilities or unsupported major versions.
- **Canonical digest:** Both Java (`DmnIrCanonicalizer.sha256(...)`) and Rust (`dmn-generator-rust --sha256 <file.dmnir>`) compute bit-for-bit identical `sha256:<64-hex>` digests over canonicalized Protobuf wire bytes.

See [Portable DMNIR](../dmnir.md) for wire details and capability negotiation.

---

## 5. Choosing an Execution Backend

Every backend is verified at **3,439 / 3,439 (100.00%)** on the pinned official OMG DMN TCK (revision `83608b156ec261462f55d9826ea11bc44f3d9c7d`; see [TCK Conformance](../tck-conformance.md)):

| Backend | Module / Crate | Best For |
| --- | --- | --- |
| **Java Interpreter** | `dmn-runtime` | Dynamic deployment, hot-reloading models without `javac` |
| **Generated Java** | `dmn-generator-java` | Low-latency, zero-reflection JVM services (2.2x–6.0x faster than interpreter) |
| **Standalone Rust & WebAssembly** | `dmn-generator-rust` | Zero-JVM native binaries, Arrow FFI, and browser/edge `.wasm` ([Rust Guide](rust-generator-guide.md), [WASM Guide](webassembly-guide.md)) |
| **Apache Spark SQL** | `dmn-generator-sparksql` | Batch & lakehouse decision evaluation in Apache Spark / Databricks (100% native TCK, 0 fallback; [Spark Guide](spark-sql-developer-guide.md)) |
| **Apache Flink SQL** | `dmn-generator-flinksql` | Pure-CTE batch & append-only streaming enrichment in Apache Flink 2.3.1 (100% native TCK, 0 fallback; [Flink Guide](flink-sql-developer-guide.md)) |
| **Apache Kafka Streams `4.x`** | `dmn-integration-kafka-streams` | In-process `FixedKeyProcessor` streaming enrichment with Lossless JSON, Protobuf, and Avro (`logicalType: decimal`) codecs, `dmn.outcome/1` envelopes/DLQ routing, and 100% TCK (`3,439 / 3,439`; [Kafka Streams Guide](kafka-streams-developer-guide.md)) |
| **gRPC Services** | `dmn-grpc` | Generic or strongly-typed HTTP/2 Protobuf decision microservices & GraalVM native sidecar |

---

## 6. Further Reading

- [LSP & VS Code Extension Guide](lsp-and-vscode-guide.md) — editor setup, diagnostics, formatting, and Test Explorer
- [Standalone Rust Generator Guide](rust-generator-guide.md) — zero-JVM Rust code generation and consumption
- [Apache Spark SQL Developer Guide](spark-sql-developer-guide.md) — pure-CTE batch & Structured Streaming decision evaluation in Spark `4.2.0`
- [Apache Flink SQL Developer Guide](flink-sql-developer-guide.md) — pure-CTE batch & append-only streaming enrichment in Flink `2.3.1`
- [Apache Kafka Streams 4.x Developer Guide](kafka-streams-developer-guide.md) — in-process Kafka Streams `4.x` enrichment, Lossless JSON/Protobuf/Avro codecs, and `dmn.outcome/1` DLQ routing
- [Java Developer Guide](developer-guide.md) — embedding the compiler, DMNIR codec, runtime, and code generators in Java
- [Enterprise Architect Guide](architect-guide.md) — trust boundaries, security policies, and deployment patterns
- [DMN Modeler & Analyst Guide](modeler-guide.md) — DMN modeling conventions and validation rules
