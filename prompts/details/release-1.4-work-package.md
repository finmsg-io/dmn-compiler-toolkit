# Release 1.4.0 work package — Native CLI distribution, comparative performance proof, and editor/operational maturity

Date: 2026-12-06. Status: **active (`feature/prep-rel-v1_4`)** — `R14-00`, `R14-01`, `R14-02`, `R14-02b`, `R14-03`, `R14-05` (VS Code / `dmn-lsp` Phase 2), and `R14-06` (hardening: `FEEL-FUZZ-CI`, multi-backend concurrency, calibrated JaCoCo coverage floors, `HARD-02` disposition) delivered; next slices are `R14-04` (`dmnc` cross-OS native CLI in CI), `R14-07`, and `R14-08`.
Delivery owner: unassigned.
Predecessor work package: [Release 1.3.0 work package](release-1.3-work-package.md) (complete).
Accepted architecture references: [ADR-0010](../../docs/architecture/adr/adr-0010-multi-backend-architecture.md) (multi-backend), [ADR-0012](../../docs/architecture/adr/adr-0012-diagnostics-as-first-class-objects.md) (first-class diagnostics), [ADR-0013](../../docs/architecture/adr/adr-0013-no-reflection-in-generated-code.md) (reflection-free generated code), [ADR-0017](../../docs/architecture/adr/adr-0017-runtime-independence-and-minimal-dependency-boundary.md) (minimal runtime boundary), [ADR-0026](../../docs/architecture/adr/adr-0026-structured-portable-dmnir.md) (structured portable DMNIR), and [ADR-0027](../../docs/architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) (DMNIR `v1.0` compatibility & canonical-wire SHA-256 digest).
Observed toolkit baseline: `v1.3.0` (`5941084` / `main` `9c04b98`, 2026-12-04; 16 default reactor modules + 5 opt-in/standalone modules, 3,437/3,437 TCK cases across all 7 backends on `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`).

## Execution progress (`feature/prep-rel-v1_4`)

| Slice | Status | Commit | Key verified evidence |
| --- | --- | --- | --- |
| `R14-00` | Done | `612d21e` | Verified `v1.3.0` baseline (`5941084`), audited `dmn-runtime` reflection (0 reflection in core FEEL/table/record/temporal evaluation; only opt-in `DmnRuntime.invokeExternalJava` gated by `ExternalJavaPolicy.denyAll()`), confirmed local host uses Zulu JDK 25.0.2 |
| `R14-03` | Done | `612d21e` | Shipped `META-INF/native-image/io.finmsg.dmn/dmn-runtime/native-image.properties` & `reachability-metadata.json` + `NativeImageMetadataTest` in `dmn-runtime` |
| `R14-01` | Done | `05409db`, `5c4c939` | Vendor-neutral 3-tier DMN 1.3 corpus (Small: `Traffic Violation`, Medium: Apache KIE `abigone.dmn` 86.5 KB, Big: OMG Ch. 11 Loan Origination 162 KB), `DifferentialParityOracle` + `CrossProviderParityOracleTest` (600/600 vectors exact parity), and isolated standalone `benchmarks/cross-provider/` Maven project (KIE `10.2.0`, jDMN `10.2.0`, Fluxnova `3.1.1`, Camunda `7.24.0`) |
| `R14-02` | Done | `c6c014c`, `fb71f9d`, `398e66f`, *(this commit)* | Delivered 7-engine parity-gated benchmark (`toolkit-generated-java`, `toolkit-generated-rust`, `toolkit-interpreter`, `goldmansachs-jdmn-aot-10.2.0`, `goldmansachs-jdmn-10.2.0`, `apache-kie-10.2.0`, `finos-fluxnova-3.1.1`) + DMNIR `<annotationEntry>` fix (`benchmarks/cross-provider/README.md`) + pure-CTE Spark 4.2.0 multi-table batch & Structured Streaming integration harness (`SparkSqlMultiTableBatchAndStreamingIntegrationTest`, 100% native / 0 fallback / exact `DmnRuntime` parity) |
| `R14-02b` | Done | `88c7fe1`..`259f7a5` | Delivered `RUST-OPT-01/02/03` (including Arrow C Data Interface FFI), `JAVA-OPT-01/02` (`13.7M` Small / `3.44M` Medium / `209k` Big), 100k unique worst-case payload anti-bias test, and regenerated 3-page Executive PDF (**3,437/3,437 [100.00%]** official OMG DMN Rust TCK passed) |
| `R14-05` | Done | `4004318` | VS Code & `dmn-lsp` Phase 2: `textDocument/hover`, cross-file `textDocument/definition` (including record fields & import paths), imported-alias `.` completions, read-only one-way DRG preview (`dmn/drgGraph` + offline SVG/Mermaid Webview with click-to-source navigation & last-good graph retention on syntax errors), Command Palette `dmn.compileDmnIr` / `dmn.exportDmnXml`, and self-contained `.vsix` packaging (`DmnLspServerTest` 4/4 incl. `examples/data-quality-adoption/`, `tsc -p ./`, `dmn-decision-dsl-1.3.0.vsix` 5.61 MB) |
| `R14-06` | Done | `edc9bd2` | `FEEL-FUZZ-CI` (`FeelContinuousFuzzTest` + `.github/workflows/feel-fuzz.yml`), 16-thread multi-backend concurrency & `ExternalJavaPolicy` isolation stress tests (`DmnRuntimeAndBackendConcurrencyTest`), calibrated per-module JaCoCo coverage floors (`tools/verify_coverage_floors.py` + `docs/assets/coverage-floors-1.4.json` wired into `.github/workflows/ci.yml`), gRPC host deployment boundary documented, and `HARD-02` closed under Spark 4.2.0 default-parser contract |
| `R14-04` | Ready for CI | `0e6dbec`, `546fa03` | Shipped `dmn-compiler` GraalVM `META-INF/native-image/` metadata (`--no-fallback`) + `DmncNativeMetadataTest`, opt-in `native-cli` Maven profile (`native-maven-plugin`), 6-command JVM-vs-native parity & zero-JDK verifier (`tools/verify_dmnc_parity.py`, `--self-check` passed), 3-OS GraalVM CE JDK 25 workflow (`.github/workflows/native-cli.yml`), and [GraalVM Native Image & `dmnc` CLI Guide](../../docs/guides/graalvm-native-guide.md); awaiting first CI run to record measured native startup/size/RSS |
| `R14-07` | Done (Accepted) | `e1c9309` | Approved [ADR-0028](../../docs/architecture/adr/adr-0028-release-1-5-capability-and-topology-decision.md) after full `dmn-compiler-toolkit-ideation` sync: **Tier 1 GO** for `1.5.0` (`IDEA-014` Ph. 1 bounded MCP server + pattern catalog seed, `IDEA-010` WebAssembly `wasm32`/WASI via `dmn-generator-rust`, `IDEA-005` MVP Decision Scenario Synthesizer); **Tier 2 Optional (pick 1)** (`IDEA-011` Flink SQL MVP OR `IDEA-021` Ph. 2 `dmn-grpc-native`); **DEFER** KQL/Go/C++/ONNX/OR-Tools/verticals; **NO-GO** on repo split (`IDEA-017`, keep monorepo) |
| `R14-08` | Verified (Pre-Tag) | *(pending commit)* | Release `1.4.0` readiness gates verified: 17/17 Maven reactor (`-Pformat verify`, 16:30 min, 0 failures), 66/66 Rust generator tests (`cargo test --locked --offline`), 13/13 JaCoCo coverage floors, 3,437-case TCK ratchet, API & Protobuf wire-compat (+9 additive, 0 breaking), `mkdocs build --strict`, `verify_documentation.py`, 86/86 Python tool tests, `dmn-decision-dsl-1.3.0.vsix` (5.61 MB), and `CHANGELOG.md` `[Unreleased]` draft. Pending only: user authorization for version bump (`1.3.0` → `1.4.0`), tag `v1.4.0`, and first 3-OS `native-cli.yml` CI run |

## 1. Outcome and release scope

Release 1.4.0 turns the stabilized `1.3.0` platform into a **broadly adoptable, independently benchmarked toolkit** by executing and graduating `IDEA-021` (native CLI) and `IDEA-016` (comparative benchmarks), enriching the VS Code authoring workflow, and closing remaining operational hardening items—while keeping new execution backends and repository splitting behind an explicit evidence-based decision gate for `1.5.0`.

**Release story:** *"Install a zero-JDK `dmnc` CLI or VS Code extension, navigate multi-file decision graphs interactively, and back architectural decisions with reproducible cross-provider and Spark benchmarks."*

### Entry gates from `1.3.0` (verified 2026-12-04)

| Entry gate | Status | Verified `1.3.0` evidence |
| --- | --- | --- |
| DMNIR `v1.0` contract, retained `1.2.0` `v0` compatibility & Java ↔ Rust canonical SHA-256 (`R13-02`) | **Met** | `ADR-0027`, `GV-01`..`GV-06`, 4 retained `v0` fixtures, `tools/package_rust_generator.py --verify --offline` (`e8c7bfc`, `381c451`) |
| Bounded `dmn-lsp` + `editors/vscode` MVP, UTF-16 `SourceSpan`s & comment-safe formatting (`R13-03`..`R13-05`) | **Met** | `dmn-lsp` (`DmnLspServerTest`), `editors/vscode`, `DmnDslCommentFormatterTest`, `DmnDslSpanAndCliJsonTest` (`63e1126`, `5e647ba`, `9850a94`) |
| 3,437-case 7-backend TCK parity, `P19.1` ratchet, `P17.4` external consumer smoke, API/wire gate & JMH baseline (`R13-06a`, `R13-06`) | **Met** | `tools/verify_tck_ratchet.py`, `tools/verify_external_consumer.py`, `tools/verify_api_and_wire_compat.py`, `docs/assets/jmh-baseline-1.3.json` (`61adaa1`, `5d7c3f0`) |
| End-to-end Data Quality adoption example, slimmed Maven Central bundle (`~14 MB`), User/Developer Manuals & `v1.3.0` release (`R13-07`, `R13-08`) | **Met** | `examples/data-quality-adoption/`, `tools/verify_adoption_example.py`, `docs/guides/user-manual.md`, `v1.3.0` tagged on `5941084` (`4ef38b0`, `d0b949b`, `c9f9838`, `e124694`) |
| Feasibility spikes for `IDEA-021` (single-OS native CLI) & `IDEA-016` (initial 2-provider parity harness) | **Kickoff in `R14-00`** | Intentionally deferred from `1.3.0` critical path; execute first in `R14-00` to confirm `1.4.0` scope lock |

### Mandatory outcomes

1. **Cross-provider DMN benchmark study and Spark comparative evidence (`IDEA-016` + `docs/roadmap.md` carry-over):**
   - Publish a reproducible, parity-gated benchmark harness comparing Toolkit (`DmnRuntime`, `dmn-generator-java`, `dmn-generator-rust`) against leading DMN engines (Apache KIE/Drools, FINOS Fluxnova, Camunda, Goldman Sachs jDMN) across Small (`Traffic Violation`), Medium (Apache KIE `abigone.dmn`), and Big (OMG DMN Chapter 11 Loan Origination) workload tiers.
   - Require every participating engine to pass a **differential semantic parity oracle** over the seeded input corpus before performance numbers are reported.
   - Deliver the remaining pure-CTE Spark SQL verification item from [roadmap.md](../../docs/roadmap.md): multi-table batch/streaming integration harness (pure Spark CTE only; no PySpark/Scala UDF benchmark).
2. **Standalone GraalVM Native CLI (`dmnc`) and Generated-Java AOT metadata (`IDEA-021`, Phases 1 & 3):**
   - Graduate the `1.3.0` single-OS feasibility spike into reproducible, checksummed standalone `dmnc` binaries (`check`, `format`, `test`, `compile`, `export`) for Linux, macOS, and Windows with zero host JDK prerequisite and verified behavioral parity against the JVM CLI.
   - Ship tested GraalVM Reachability Metadata (`META-INF/native-image/io.finmsg.dmn/`) in `dmn-runtime` so downstream `dmn-generator-java` consumers compile cleanly with `native-image` without manual reflection tracing.
   - Measure and report actual startup latency, binary size, and RSS footprint (never carry forward unmeasured ideation estimates as claims).
3. **VS Code & LSP Phase 2 ergonomics (`IDEA-015` follow-on):**
   - Add hover type/signature information, cross-file go-to-definition (`import` aliases, BKMs, types, decisions), read-only one-way DRG preview (Mermaid/SVG with click-to-navigate back to `.decision` source), and Command Palette actions (`Compile DMNIR v1`, `Export DMN 1.6 XML`).
   - Preserve strict one-way authority: `.decision` remains the sole editable source; no graphical XML editing or round-trip synchronization.
4. **Operational, security, and developer-velocity hardening (`docs/todos/index.md` closure):**
   - Add continuous bounded-budget FEEL grammar fuzzing in CI (`FEEL-FUZZ-CI`).
   - Enforce measured JaCoCo coverage baselines (`COVERAGE`) and close open concurrency/deployment-boundary investigations (`FOLLOW-UP`) and `HARD-02` legacy Spark timeout validation.
   - Optionally evaluate the build/TCK acceleration candidates recorded in `docs/todos/index.md` (shared pre-compiled `dmn-rust-runtime` crate, cached typed-gRPC `protoc`/`javac` outputs, batched multi-row Spark SQL TCK queries).
5. **Evidence-led `1.5.0` capability & topology decision gate (`R14-07`):**
   - Review `1.3.0`/`1.4.0` adopter feedback, DMNIR `v1` independent consumption, and benchmark evidence to issue explicit go/no-go ADRs for `1.5.0`: next target backend (`IDEA-011` Flink SQL vs. `IDEA-012` KQL vs. `IDEA-010` Wasm/Go/C++), `IDEA-018` ONNX, `IDEA-014` supported MCP server, and `IDEA-017` repository modularization.

### Explicitly deferred from `1.4.0` mandatory scope

- **Native gRPC sidecars & C-ABI shared libraries (`IDEA-021` Phases 2 & 4):** `dmn-grpc-native` (Netty/gRPC AOT) and `libdmnruntime.so` (`@CEntryPoint`) remain separate post-1.4 tracks once `dmnc` and `dmn-runtime` AOT metadata are proven in CI.
- **New execution backends:** Flink SQL (`IDEA-011`), Azure KQL (`IDEA-012`), Go/C++/Wasm (`IDEA-010`), and ONNX (`IDEA-018`) are not mandatory `1.4.0` deliverables (at most one customer-validated spike may run in parallel off the critical path).
- **Repository splitting (`IDEA-017`):** Do not split `dmn-compiler-toolkit` into Community/Enterprise repositories during `1.4.0`; evaluate at `R14-07` only if independent DMNIR `v1` consumption and commercial demand justify the coordination cost.
- **Optimization, agentic, and vertical tracks:** OR-Tools (`IDEA-002`, `IDEA-005`, `IDEA-013`), MCP server (`IDEA-014`), stateless flows (`IDEA-008`), sanctions triage (`IDEA-019`), and SHACL (`IDEA-020`).
- **Graphical DMN editing & step debugging:** Out of scope for `dmn-decision-vscode`.

---

## 2. Source evidence and reconciliation

Ideation root: `C:\00-finmsg.io\dmn-compiler-toolkit-ideation`.

| Source | Contribution / required reconciliation |
| --- | --- |
| `doc/IDEA-016-cross-provider-dmn-benchmark-study.md` | Benchmark tiers, `DataFaker` seeded corpus, parity oracle, and engine classification (interpreters vs. compilers); publish only measured, reproducible results with pinned versions and hardware specs. |
| `doc/IDEA-021-graalvm-native-image-cli-and-aot-decision-sidecars.md` | Scope `1.4.0` strictly to `dmnc` CLI (Phase 1) and `dmn-runtime` AOT metadata (Phase 3); treat `<15 ms` startup and `<40 MB` RSS as hypotheses to be measured, not guaranteed SLAs. |
| `doc/IDEA-015-decision-dsl-vs-code-extension-and-lsp.md` | Phase 2 editor features (hover, go-to-definition, one-way DRG preview, export commands) layered cleanly on `1.3.0`'s `dmn-lsp` foundation. |
| `docs/roadmap.md` (v1.1 carry-over) | Close the remaining pure-CTE Spark SQL item: batch/streaming multi-table integration harness (pure Spark CTE only; UDF benchmark dropped by user). |
| `docs/todos/index.md` | Close `FEEL-FUZZ-CI`, `COVERAGE`, `FOLLOW-UP` (concurrency & deployment boundaries), `TCK-COLD`, and `HARD-02` legacy Spark timeout disposition. |
| `doc/IDEA-011`, `IDEA-012`, `IDEA-014`, `IDEA-017`, `IDEA-018` | Inputs to the `R14-07` evidence-led `1.5.0` selection gate—not committed `1.4.0` code deliverables. |

---

## 3. Architecture and remaining contract gates

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    subgraph Tooling ["Developer & Distribution Layer"]
        DMNC["Native CLI (dmnc)<br/>Linux / macOS / Windows<br/>Zero host JDK"]
        VSCode2["VS Code Extension (Phase 2)<br/>Hover, Go-to-Def, One-way DRG Preview"]
        AOTMeta["dmn-runtime AOT Metadata<br/>META-INF/native-image/"]
    end

    subgraph Core ["Stabilized 1.3.0 Compiler Core"]
        LSP["dmn-lsp"]
        Compiler["dmn-compiler + dmn-frontend-dsl"]
        DMNIRv1["DMNIR v1 + SHA-256 Digest"]
        Backends["Java / Rust / Spark / gRPC"]
    end

    subgraph Evidence ["Reproducible Evidence & Hardening"]
        Bench["Cross-Provider Benchmark Suite<br/>Parity Oracle + JMH / Criterion"]
        SparkBench["Pure-CTE Spark Batch &<br/>Streaming Integration"]
        Hardening["CI Fuzzing, Coverage Gate &<br/>Concurrency Verification"]
    end

    VSCode2 <--> LSP --> Compiler --> DMNIRv1 --> Backends
    DMNC --> Compiler
    AOTMeta --> Backends
    Backends --> Bench
    Backends --> SparkBench
    Compiler --> Hardening
```

Detailed contract gates required before their respective implementation slices:
1. **Benchmark methodology & fairness gate (`R14-01`):** Pin exact versions of all third-party engines, JVM/Rust flags, seeded `DataFaker` input pools, and canonical parity comparison rules before running measurements; define how disqualifications or unsupported features are reported transparently.
2. **Native-image parity & license/toolchain gate (`R14-03`):** Verify GraalVM CE/Oracle licensing for CI distribution, confirm deterministic reachability metadata (no silent reflection fallbacks), and define the exact CLI parity suite that `dmnc` must pass against `dmn-compiler-*-cli.jar`.
3. **LSP navigation & DRG serialization gate (`R14-05`):** Define a lightweight, read-only JSON/Mermaid DRG topology endpoint on `dmn-lsp` with node-to-`SourceSpan` mapping so clicking any node jumps accurately to `.decision` source without adding layout persistence.
4. **Hardening & coverage gate (`R14-06`):** Set realistic, module-specific coverage floors from measured baselines (avoiding brittle blanket percentages) and document explicit thread-safety and deployment contracts.

---

## 4. Required contracts

### 4.1 Cross-provider & Spark benchmark contract
- Separate repository or isolated opt-in benchmark profile so third-party engine dependencies (Kogito, Camunda, Fluxnova, jDMN) never enter the core Maven reactor or transitive dependency graph.
- Mandatory **pre-benchmark parity check**: every engine evaluates the full seeded corpus (`100,000` vectors or documented per-tier count) and matches the canonical oracle before timings are recorded.
- Report throughput, latency percentiles (`p50`, `p99`, `p99.9`), allocation (`B/op`), GC overhead, and cold-start compilation time alongside full hardware, OS, JDK, and Rust toolchain provenance.
- Spark SQL multi-table suite verifies generated pure-CTE SQL in both batch and structured-streaming modes with exact parity against `DmnRuntime` (pure Spark CTE only; no UDF benchmark).

### 4.2 Native CLI (`dmnc`) and `dmn-runtime` AOT contract
- `dmnc` supports the full `DmnDslCli` command surface (`check`, `format`, `test`, `compile`, `export`) and produces byte-identical `.dmnir` artifacts, identical SHA-256 digests, identical DMN XML exports, and identical exit codes (`0`/`1`/`2`) as the JVM CLI.
- Cross-platform CI matrix builds and smoke-tests native binaries on Linux (`x86_64`), macOS (`arm64`), and Windows (`x86_64`), generating SHA-256/SHA-512 checksum manifests.
- `dmn-runtime` ships `META-INF/native-image/io.finmsg.dmn/dmn-runtime/` reachability metadata verified by an automated `native-maven-plugin` integration test compiling and executing a `dmn-generator-java` model inside a native executable.

### 4.3 VS Code / LSP Phase 2 contract
- `textDocument/hover` resolves inferred/declared FEEL and record types, BKM signatures, and constraint summaries.
- `textDocument/definition` navigates to declarations within the current file and across imported `.decision` files using workspace resolution.
- One-way DRG preview renders inputs, decisions, BKMs, and imports from the compiled semantic graph, updates cleanly on valid compiles, retains last-good graph on transient syntax errors, and supports click-to-source navigation.
- Command Palette actions invoke `dmn-lsp` (or `dmnc`) directly without shelling out to fragile ad-hoc scripts.

### 4.4 Operational hardening contract
- `FEEL-FUZZ-CI` runs a time-bounded, deterministically seeded randomized fuzzing job in CI that prints its seed on failure for exact local reproduction.
- Concurrency verification tests multi-threaded concurrent evaluation of shared compiled models across `DmnRuntime`, generated Java, portable DMNIR Java, and gRPC handlers, documenting explicit thread-safety guarantees and host-object immutability boundaries.

---

## 5. Work breakdown

Sizes are relative planning indicators (`S`/`M`/`L`), not dates. Assign an owner and ready slice contract before implementing each item.

| ID | Deliverable / affected responsibilities | Dependencies | Size | Exit evidence |
| --- | --- | --- | --- | --- |
| `R14-00` | `1.3.0` exit-gate audit, spike review (`IDEA-021`, `IDEA-016`), and `1.4.0` scope lock | `1.3.0` shipped | S | Verified `1.3.0` baseline; native-CLI and 2-provider benchmark spike findings recorded; `1.4.0` go/no-go gates confirmed |
| `R14-01` | Cross-provider benchmark methodology, parity oracle, and 3-tier corpus (`IDEA-016`) | `00` | M | Seeded Small/Medium/Big workloads and canonical parity oracle passing across Toolkit Interpreter, Generated Java, and Rust |
| `R14-02` | Full cross-provider benchmark execution & pure-CTE Spark batch/streaming integration | `01` | L | Reproducible parity-verified benchmark report (Kogito, Camunda, Fluxnova, jDMN vs. Toolkit) + pure-CTE Spark multi-table batch/streaming parity evidence |
| `R14-02b` | Standalone Rust runtime & codegen optimization (`RUST-OPT-01`: typed `Inputs`/`Outputs` API, zero-alloc `FIRST`/`UNIQUE` tables, borrow-based `&Value` comparisons, compact `i128` decimal fast path) | `02` | M | Zero-dependency generated Rust crates pass 3,437/3,437 TCK ratchet with verified before/after throughput & latency gains recorded in `benchmarks/cross-provider/README.md` and `docs/todos/dmn-generator-rust.md` |
| `R14-03` | `dmn-runtime` GraalVM reachability metadata & generated-Java native-image proof (`IDEA-021` Phase 3) | `00` | M | `META-INF/native-image/` descriptors shipped in `dmn-runtime`; automated native-image consumer test compiles and executes generated Java with exact parity |
| `R14-04` | Standalone native CLI (`dmnc`) cross-platform build, parity suite, and release packaging (`IDEA-021` Phase 1) | `03` | L | Linux/macOS/Windows `dmnc` binaries pass full JVM-CLI parity suite (byte-identical `.dmnir`, identical digests/exit codes); measured startup, binary size, and RSS recorded |
| `R14-05` | VS Code & `dmn-lsp` Phase 2: hover, cross-file go-to-definition, one-way DRG preview, and export commands (`IDEA-015`) | `00` | M | Automated LSP tests for hover/go-to-definition/DRG topology + packaged VSIX verified on multi-file adoption example |
| `R14-06` | Operational hardening: `FEEL-FUZZ-CI`, measured `COVERAGE` enforcement, concurrency verification (`FOLLOW-UP`), and `HARD-02` disposition | `00` | M | Seeded CI fuzz job green; module coverage floors enforced; concurrency & deployment-boundary doc published; `HARD-02` resolved or formally closed with evidence |
| `R14-07` | Evidence-led `1.5.0` capability & topology decision review (`IDEA-011`/`012`/`014`/`017`/`018`) | `02`, `04`, `05` | S | Recorded ADR/decision log selecting the `1.5.0` primary investment based on adopter feedback, benchmark findings, and DMNIR `v1` consumption evidence |
| `R14-08` | Release `1.4.0` readiness, documentation, and publication gates | `02`, `04`, `05`, `06`, `07` | S | Full reactor, 7-backend TCK ratchet, Rust CI, `dmnc` 3-OS smoke tests, VSIX package, docs/MkDocs strict build, and release dry-run pass; publishing authorized separately |

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    R00["R14-00<br/>1.3 audit & spike review"] --> R01["R14-01<br/>Benchmark corpus & oracle"]
    R01 --> R02["R14-02<br/>Cross-provider & Spark benchmarks"]
    R02 --> R02b["R14-02b<br/>Rust codegen & runtime optimization"]
    R00 --> R03["R14-03<br/>dmn-runtime AOT metadata"]
    R03 --> R04["R14-04<br/>Cross-OS dmnc native CLI"]
    R00 --> R05["R14-05<br/>VS Code / LSP Phase 2"]
    R00 --> R06["R14-06<br/>Fuzz, coverage & concurrency"]
    R02 --> R07["R14-07<br/>1.5.0 capability & repo decision"]
    R04 --> R07
    R05 --> R07
    R02 --> R08["R14-08<br/>Release 1.4.0 readiness"]
    R02b --> R08
    R04 --> R08
    R05 --> R08
    R06 --> R08
    R07 --> R08
```

---

## 6. Acceptance scenarios

1. **Zero-JDK CLI parity:** On a clean machine/container with no JDK installed, `dmnc` executes `check`, `format`, `test`, `compile`, and `export` on the multi-file adoption example and produces byte-identical `.dmnir` artifacts, identical SHA-256 digests, and identical exit codes compared to `java -jar dmn-compiler-1.4.0-cli.jar`.
2. **Generated-Java native image:** An external consumer compiles a `dmn-generator-java` engine + `dmn-runtime` into a GraalVM native executable using only the shipped `META-INF/native-image/` metadata (zero manual reflection config) and passes execution parity tests.
3. **Parity-gated cross-provider benchmark:** Running the benchmark suite reproduces the differential parity check across all included engines and outputs hardware/version-stamped latency, throughput, allocation, and compilation metrics; any engine failing parity is explicitly flagged rather than silently included.
4. **Pure-CTE Spark multi-table verification:** The Spark SQL batch and structured-streaming multi-table harness executes generated pure-CTE SQL with exact parity against `DmnRuntime` (no UDF fallback or UDF comparison).
5. **Multi-file IDE navigation & DRG preview:** In VS Code, hovering an imported BKM or record field shows its resolved type/signature, `Go to Definition` jumps across `.decision` files, and clicking a node in the read-only DRG preview navigates to the corresponding declaration without modifying source files.
6. **Continuous fuzzing & concurrency:** `FEEL-FUZZ-CI` completes within its configured CI budget with zero uncaught crashes or unbounded allocations, and multi-threaded stress tests across `DmnRuntime`, generated Java, portable DMNIR Java, and gRPC pass with zero cross-request state leakage.
7. **TCK & compatibility non-regression:** All 7 execution backends pass the pinned official TCK regression ratchet (zero silent skips or denominator changes), and `1.3.0` retained `.dmnir` `v1` artifacts remain 100% compatible with `1.4.0` Java and Rust consumers.

---

## 7. Verification and release gates

- **Maven & TCK:** `C:\10-tools\apache-maven-3.9.12\bin\mvn.cmd -Pformat verify`, 3,437-case 7-backend TCK regression ratchet (`python tools/verify_tck_ratchet.py`), clean external-consumer smoke tests (`python tools/verify_external_consumer.py --with-rust`), Java/Protobuf API & wire compatibility (`python tools/verify_api_and_wire_compat.py`), and end-to-end Java ↔ Rust adoption parity (`python tools/verify_adoption_example.py`).
- **Native Image CI:** Automated `native-image` builds on Linux, macOS, and Windows runners with parity assertions against the JVM CLI and checksum verification.
- **Benchmarks:** Isolated execution on documented hardware/OS with pinned engine versions, full parity-oracle logs, and reproducible invocation scripts checked into the benchmark suite.
- **VS Code / LSP:** Automated LSP integration tests (`DmnLspServerTest`) + VSIX packaging verification.
- **Documentation & repo hygiene:** `python tools/verify_documentation.py`, `mkdocs build --strict`, `python -m unittest discover -s tools/tests -v`, `python tools/verify_release.py --tag v1.4.0`, and `git diff --check`.
- **Claim discipline:** Every published benchmark figure, native startup time, or memory RSS figure must link to its exact command, revision, environment, and raw output. External publication requires explicit authorization under `prompts/details/guardrails.md`.

---

## 8. Risks and readiness questions

| Risk / decision | Resolution gate |
| --- | --- |
| GraalVM Native Image fails on VTD-XML, ANTLR4, or Protobuf reflection edge cases | `R14-00` reviews the `1.3.0` feasibility spike; if native-image friction is excessive on a target OS, ship supported OSes first rather than blocking `1.4.0`. |
| Third-party DMN engine benchmarks trigger fairness disputes or version drift | `R14-01` pins exact versions, uses open reproducible scripts, enforces a mandatory parity oracle, and clearly distinguishes interpreters from compilers. |
| Benchmark dependencies pollute core toolkit builds or license compliance | Isolate cross-provider benchmark adapters in an opt-in profile or dedicated companion repository outside the default Maven reactor. |
| One-way DRG Webview drifts into a graphical editor maintenance burden | Enforce strictly read-only Mermaid/SVG rendering in `R14-05`; reject two-way XML layout sync. |
| Coverage enforcement (`COVERAGE`) breaks velocity with flaky thresholds | Calibrate per-module floors in `R14-06` from measured baselines with explicit exclusions for generated Protobuf/ANTLR code. |
| Premature commitment to Flink/KQL/Wasm/ONNX or repo split (`IDEA-017`) | Defer all major new tracks to `R14-07` so `1.5.0` is driven by actual `1.3.0`/`1.4.0` adopter pull and benchmark evidence. |

---

## 9. Optional parallel track (targeting 1.5, non-blocking)

Only if capacity permits and **strictly off the `1.4.0` critical path**, one customer-validated spike may run in parallel using frozen DMNIR `v1` artifacts:
- **Candidate A (`IDEA-011`):** Scalar Flink SQL emitter prototype validating decimal/null/temporal semantics on bounded + append-only streams.
- **Candidate B (`IDEA-014`):** Bounded MCP server specification (explicit workspace sandboxing, cancellation, and tool schemas) wrapping `dmnc` / `dmn-compiler`.
- **Candidate C (`IDEA-018`):** DMN 1.6 `kind="ONNX"` XML/semantic ingestion + isolated `dmn-extension-onnx` spike.

---

## 10. Continuation prompt

Read `prompts/actual-task.md`, `prompts/generall-prompt.md`, `prompts/details/guardrails.md`, [Release 1.3.0 work package](release-1.3-work-package.md), and this work package (`prompts/details/release-1.4-work-package.md`).

All mandatory `1.3.0` exit gates (`R13-00` through `R13-08`, `v1.3.0` on `5941084`) are complete. Cut a `feature/release-1.4` branch from `main` and begin with **`R14-00`** to run and record the `IDEA-021` (single-OS native CLI feasibility) and `IDEA-016` (initial 2-provider benchmark parity harness) spikes and confirm the `1.4.0` scope lock. Enforce the parity oracle before publishing any benchmark numbers, keep `dmn-grpc-native`, new execution backends, and `IDEA-017` repository splitting out of mandatory `1.4.0` scope, and do not publish externally without explicit authorization.
