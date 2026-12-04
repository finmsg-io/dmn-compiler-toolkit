# Release 1.3.0 work package — Dependable authoring, artifact compatibility, and release verification

Date: 2026-12-04. Status: **READY FOR RELEASE** — all slices `R13-00` through `R13-08` complete on `feature/release-1.3`; external publication (tag push, Maven Central, GitHub Releases, VS Code Marketplace) awaits explicit user authorization.
Delivery owner: unassigned.
Accepted representation architecture: [ADR-0026](../../docs/architecture/adr/adr-0026-structured-portable-dmnir.md) (structured portable DMNIR), [ADR-0027](../../docs/architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) (DMNIR `v1` compatibility & canonical digest), [ADR-0012](../../docs/architecture/adr/adr-0012-diagnostics-as-first-class-objects.md) (first-class diagnostics), [ADR-0018](../../docs/architecture/adr/adr-0018-protobuf-schema-evolution-and-compatibility-contract.md) (Protobuf schema evolution), and [ADR-0025](../../docs/architecture/adr/adr-0025-runtime-ir-persistence-and-compatibility-boundary.md) (persistence boundary).
Observed toolkit baseline: `v1.2.0` (`c7091ce`, 2026-11-26).

## Execution progress (`feature/release-1.3`)

| Slice | Status | Commit | Key verified evidence |
| --- | --- | --- | --- |
| `R13-00` | Done | `6e1ec57` | Baseline inventory, CI verification, doc reconciliation (`SECURITY.md`, `docs/dmnir.md`, `docs/todos/index.md`) |
| `R13-01` | Done | `c7d4ee1` | Accepted `ADR-0027` (DMNIR `v1` compatibility contract & canonical-wire SHA-256 digest) |
| `R13-06a` | Done | `61adaa1` | Updated OMG DMN TCK to `ce9dbb4fd378cd5e07f38282dd32ad253b22d940` (**3,437 cases**); **100.00%** across all 7 backends (`24,059/24,059`, `0` Spark fallback) + DMN 1.3/1.5/1.6 XML round-trip (`10,311/10,311`) |
| `R13-02` | Done | `e8c7bfc`, `381c451` | DMNIR `v1.0` + legacy `1.2.0` `v0` reader compatibility, Java ↔ Rust canonical-wire SHA-256 parity (`GV-01`..`GV-06`, 4 retained `v0` fixtures), 172/172 `v1.0` `dmn-tck` artifacts, standalone Rust tarball (`tools/package_rust_generator.py`); Maven CI & Rust CI green |
| `R13-03` | Done | `63e1126` | Immutable `SourceSpan`, `SourceLineIndex` (UTF-16 LSP ranges + non-BMP), `FeelSourceMap`, `DmnDslCli --format text\|json` + `sha256` + exit codes (`0`/`1`/`2`) |
| `R13-04` | Done | `5e647ba` | Hidden-channel `LINE_COMMENT` / `BLOCK_COMMENT` capture + comment-preserving `DmnDslFormatter` with strict `format(format(x)) == format(x)` idempotence |
| `R13-05` | Done | `9850a94` | Pure-Java LSP 3.17 server (`dmn-lsp`, `dmn-lsp-*-server.jar`) with unsaved overlays, stale-version discard, diagnostics, comment-safe formatting, completions, `dmn.runTests` + bounded VS Code extension (`editors/vscode`) |
| `R13-06` | Done | `5d7c3f0` | `P19.1` 3,437-case TCK ratchet (`tools/verify_tck_ratchet.py`, `docs/assets/tck-ratchet-baseline-3437.json`), `P17.4` clean external Maven + CLI + Rust consumer smoke (`tools/verify_external_consumer.py`), Java public API & Protobuf wire gate (`tools/verify_api_and_wire_compat.py`, `docs/assets/api-baseline-1.3.json`), and reproducible JMH baseline (`docs/assets/jmh-baseline-1.3.json`) |
| `R13-07` | Done | `4ef38b0` | Bounded Data Quality adoption example (`examples/data-quality-adoption/`: `dq-library.decision` + `payment-quality-check.decision`), `DataQualityAdoptionExampleTest` (comment-safe formatting, 3 inline tests, DMNIR `v1.0`, DMN 1.6 XML round-trip), and `tools/verify_adoption_example.py` (Java ↔ Rust SHA-256 & execution parity) |
| `R13-08` | Done | *(this commit)* | Release `1.3.0` readiness: reactor + Rust + VS Code bumped to `1.3.0`, `CHANGELOG.md` updated, `--no-fonts` Central bundle slimming (`d0b949b`), User/Developer Manuals + all module READMEs (`c9f9838`), `verify_release.py --tag v1.3.0`, full reactor `mvn -o -Pformat verify`, Rust `cargo test --locked --offline`, TCK ratchet, API/wire gate, and docs/MkDocs strict verified |

## 1. Outcome and release scope

Release 1.3.0 focuses on **dependable authoring, stable artifact compatibility, and repeatable external-consumer evidence**, exploiting the breadth already delivered in `1.2.0` rather than adding new execution backends.

**Release story:** *"Author a decision in VS Code, test it immediately, compile a versioned `.dmnir` artifact, and run it consistently in Java or Rust."*

### Mandatory outcomes

1. **DMNIR `v1` compatibility contract and canonical-wire hashing (`IDEA-003` completion):**
   - Graduate `dmn-ir-protobuf` / `dmn-ir-codec` from experimental `v0` (`0.0`–`0.11`) to a documented `v1` wire compatibility contract with explicit reader/writer matrices, capability evolution, and unknown-field policy.
   - Define and implement a deterministic **canonical-wire-bytes SHA-256 digest** (with explicit rules for ordering, numeric spelling, and included/excluded metadata).
   - Verify retained `1.2.0` `.dmnir` artifacts against `1.3.0` Java and Rust consumers under the documented compatibility/migration policy; unsupported combinations fail explicitly.
   - Package `dmn-generator-rust` as a usable, versioned distribution alongside Maven Central artifacts.
2. **DSL authoring foundations (prerequisite for `IDEA-015`):**
   - Preserve `//` and `/* */` comments during canonical formatting before enabling editor format-on-save.
   - Retain full start/end source spans (`startLine`, `startColumn`, `endLine`, `endColumn`, and character offsets) across DSL declarations, embedded FEEL expressions, and imports; verify multiline and Unicode locations.
   - Expose consistent structured diagnostics across library API and CLI (`DmnDslCli`).
3. **Focused VS Code extension and Language Server (`IDEA-015` bounded MVP):**
   - Thin JVM Language Server (LSP) backed directly by `dmn-frontend-dsl`, `dmn-semantic-analysis`, `DmnDslFormatter`, and `DmnDslTestRunner` (no duplicate JavaScript/TypeScript FEEL parser).
   - Deliver TextMate syntax highlighting, live compiler-backed diagnostics (with unsaved-buffer handling and stale-result cancellation/discard), comment-safe formatting, basic symbol/field completion, and inline `test` execution.
4. **Official OMG DMN TCK update (`3,407` → `3,437` cases) and 100% compliance across all 7 engines:**
   - Update the pinned `dmn-tck-runner/src/test/resources/tck-official` submodule (`https://github.com/dmn-tck/tck.git`) to the target official TCK revision expanding the inventory from **3,407** to **3,437** cases (+30 cases).
   - Achieve **3,437 / 3,437 (100.00%)** passing compliance across **all 7 execution backends** (`optimized-interpreter`, `optimized-generated-java`, `optimized-generated-portable-java`, `dmnir -> rust`, `optimized-generated-sparksql-hybrid` with `0` fallback, `optimized-generated-grpc`, and `optimized-generated-typed-grpc`), plus DMNIR → DMN 1.3 / 1.5 / 1.6 XML round-trip parity (`10,311 / 10,311` executions).
   - Regenerate the pre-compiled `dmn-tck` `.dmnir` archive at `v1.0` for the 3,437-case inventory while preserving a dedicated retained `1.2.0` `v0` compatibility fixture set for `GV-03`.
5. **Release, compatibility, and regression verification:**
   - Clean external-consumer smoke verification of published release packages (`P17.4`).
   - Explicit TCK case-key and outcome regression ratchet across all seven backends locked to the new **3,437**-case denominator (`P19.1`).
   - Automated Java public API and Protobuf wire-compatibility checks under an explicit policy.
   - Reproducible internal performance baselines and regression checks (`dmn-benchmarks`).
   - Documentation and ideation portfolio reconciliation (`SECURITY.md`, `docs/todos/index.md`, `docs/dmnir.md`, conformance ledgers, `tools/verify_documentation.py`, and ideation `doc/index.md` / `README.md`).
6. **One bounded end-to-end adoption example (`IDEA-009` minimal slice):**
   - One reusable data-quality BKM library and one realistic multi-file `.decision` model exercising the complete 1.3 workflow: VS Code authoring, inline tests, `.dmnir` compilation, DMN 1.6 XML export, and identical Java/Rust execution with reproducible measurements.

Toolkit release `1.3.0`, DMN standard version (`1.3`/`1.5`/`1.6`), DSL syntax version, DMNIR wire version, and semantic-runtime version remain independent version axes.

### Explicitly deferred from 1.3.0 mandatory scope

- **Additional execution backends:** Go, C++, WebAssembly (`IDEA-010`), Flink SQL (`IDEA-011`), Azure KQL (`IDEA-012`), and ONNX (`IDEA-018`).
- **Optimization, synthesis, and verticals:** OR-Tools policy optimization (`IDEA-002`), scenario synthesis (`IDEA-005`), stateless decision flow (`IDEA-008`), payment routing (`IDEA-013`), sanctions triage (`IDEA-019`), and SHACL/ontology compilation (`IDEA-020`).
- **Broad agentic/MCP tooling (`IDEA-014`):** Supported MCP tool contracts, path sandboxing, cancellation, and packaging require dedicated design.
- **Repository / commercial modularization (`IDEA-017`):** Prove independently consumable artifact boundaries and adopter demand first; do not split repositories during 1.3.0.
- **Advanced IDE features:** Graphical DMN editing, step debugging, automated rule-overlap proofs, and interactive DRG layout (a read-only DRG preview may follow only after core editor workflows pass all gates).
- **Non-blocking parallel experiments (Section 9):** GraalVM Native Image CLI feasibility (`IDEA-021`) and cross-provider benchmark harness (`IDEA-016`) run in parallel targeting 1.4 and are **not** 1.3.0 release gates.

---

## 2. Source evidence and reconciliation

Ideation root: `C:\00-finmsg.io\dmn-compiler-toolkit-ideation`.

| Source | Contribution / required reconciliation |
| --- | --- |
| `doc/IDEA-003-portable-runtime-ir-artifact.md` | Wire stability, compatibility matrix, capability negotiation, and canonical digest; ideation index still marks `exploring` despite `v0` shipping in 1.2.0. |
| `doc/IDEA-004-decision-authoring-dsl.md` | DSL source authority and editor requirements; ideation index still marks `exploring` despite `dmn-frontend-dsl` shipping in 1.2.0. |
| `doc/IDEA-015-decision-dsl-vs-code-extension-and-lsp.md` | Bounded VS Code + LSP architecture; assumes richer `SourceSpan` precision and comment-safe formatting than `1.2.0` currently implements. |
| `doc/IDEA-009-data-quality-dmn-pattern-library-and-authoring-toolkit.md` | Source for the single bounded multi-file adoption example (reusable BKM library + realistic model); do not expand into a broad pattern catalog in 1.3.0. |
| `doc/IDEA-001-dmn-conformance-accelerator.md` | Regression ratchet (`P19.1`) and durable TCK evidence across all 7 backends; reconcile ideation status with 1.2.0's recorded 3,407/3,407 parity. |
| `doc/IDEA-010-native-multi-language-code-generation-and-visual-tooling.md` | Package existing `dmn-generator-rust` for external consumption; keep Go/C++/Wasm deferred; reconcile Rust status in ideation index. |
| `doc/IDEA-016-cross-provider-dmn-benchmark-study.md` | Internal benchmark baselines in 1.3.0; run cross-provider adapters in parallel targeting 1.4. |
| `doc/IDEA-021-graalvm-native-image-cli-and-aot-decision-sidecars.md` | Optional parallel feasibility experiment only; treat `<15 ms` startup and `<40 MB` RSS as hypotheses until measured. |
| `doc/business-model-canvas-dmn-compiler-toolkit.md` | Update TCK counts from `3,391` to `3,407` and keep unmeasured latency/adoption claims framed as hypotheses. |

### Observed `1.2.0` codebase baseline (verified by inspection)

- **TCK baseline (recorded in `CHANGELOG.md` and `docs/architecture/backend-parity-matrix.md`; not re-executed during planning):** 3,407 / 3,407 passing cases on pinned TCK revision `5cd912f281831bc535e710aba435e16de198028a` across all 7 backends plus 10,221 DMN 1.3/1.5/1.6 round-trip executions.
- **DMNIR wire state:** `dmn-ir-protobuf/src/main/proto/dmnir/v0/dmnir.proto` and `dmn-ir-codec` implement experimental profiles `0.0`–`0.11`. Canonical content hashing and `v1` wire compatibility remain explicitly deferred (`docs/roadmap.md`, `docs/dmnir.md`).
- **DSL span limitation:** `DmnDslDiagnostic` (`dmn-frontend-dsl`) is `record DmnDslDiagnostic(String code, int line, int column, String message)` with no end position or offset. `DslModel` retains only a single start `int line` on top-level records and no location metadata on `DslParam`, `DslRef`, `DslTableInput`, or `DslTableOutput`.
- **DSL formatter comment loss:** `DmnDslFormatter.format(DslModel)` reconstructs source strictly from `DslModel`, which has no comment nodes; formatting currently strips all `//` and `/* */` comments.
- **Documentation drift:**
  - `SECURITY.md` still lists `1.0.x` as the current active release line.
  - `docs/todos/index.md` (last reviewed `2026-10-29`) omits `1.2.0` modules (`dmn-ir-protobuf`, `dmn-ir-codec`, `dmn-frontend-dsl`, `dmn-generator-rust`) and still describes Rust/DSL as future initiatives.
  - `docs/dmnir.md` line 456 still states `DmnIrScalarDmnExporter` supports only `DMN_1_6`, contradicting line 25 and `1.2.0`'s verified 1.3/1.5/1.6 export.
  - Ideation `README.md` omits `IDEA-021`, and `doc/index.md` understates delivered `1.2.0` work.

---

## 3. Architecture and remaining contract gates

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    VSCode["VS Code Extension<br/>TextMate, Test Explorer, LSP Client"] <-->|JSON-RPC / stdio| LSP["JVM Language Server<br/>LSP4J, unsaved buffers, cancellation"]
    LSP --> DSL["dmn-frontend-dsl<br/>Full SourceSpans + Comment-Preserving Formatter"]
    DSL --> Compiler["dmn-compiler + dmn-semantic-analysis<br/>Structured Diagnostics + Inline Test Runner"]
    Compiler --> DMNIR["Versioned DMNIR v1<br/>Frozen wire contract + Canonical SHA-256 Digest"]
    DMNIR --> Codec["dmn-ir-codec<br/>Bounded Verifier + 1.2/1.3 Compatibility Matrix"]
    Codec --> Java["Java Runtime / AOT Generator"]
    Codec --> Rust["Packaged Rust Generator<br/>Versioned external distribution"]
    Codec --> XML["DMN 1.3 / 1.5 / 1.6 XML Export"]
```

Architectural constraints:
- **One authoritative compiler:** The VS Code extension must never implement a parallel FEEL/DSL type checker or formatter in TypeScript. All semantic diagnostics, completions, formatting, and test execution delegate to the JVM compiler pipeline.
- **Clean dependency boundaries:** LSP dependencies (e.g., LSP4J) must live in a dedicated module (e.g., `dmn-lsp`), keeping `dmn-compiler`, `dmn-frontend-dsl`, `dmn-runtime`, and `dmn-ir-codec` free of editor/JSON-RPC dependencies.
- **Architecture principles:** Follow [02-Architecture Principles](../../docs/architecture/chapters/02-Architecture%20Principles.md) (`AP-003/004/009` acyclic passes, `AP-005/008` immutability/determinism, `AP-010/016` typed stable contracts, `AP-014/017` evidence-backed docs/tests, `AP-019/020` security and first-class diagnostics).

Detailed contract gates required before their respective implementation slices:
1. **DMNIR `v1` evolution & migration gate (`R13-01`):** Decide whether `1.3` readers support both `v0` (`0.11` retained `1.2.0` fixtures) and `v1` or require an explicit migration/rejection contract; define unknown-field handling vs. additive minor capabilities.
2. **Canonical digest scope gate (`R13-01`):** Explicitly specify a **canonical-wire-bytes SHA-256 digest** (exact ordering, numeric spelling, and excluded non-semantic provenance) rather than claiming general semantic-equivalence hashing across arbitrary source rewrites.
3. **DSL trivia & span gate (`R13-02`):** Define comment attachment rules (leading, trailing, inline, EOF, and table-row comments) and UTF-16 vs. Unicode code-point column mapping required by LSP 3.17.
4. **Compatibility policy gate (`R13-06`):** Define which Java packages and Protobuf messages are covered by binary/wire compatibility checks and what constitutes a breaking change across `1.x`.

---

## 4. Required contracts

### 4.1 DMNIR `v1` wire contract and canonical hashing
- Define exact supported reader/writer version combinations (including retained `1.2.0` `dmn-tck` `.dmnir` artifacts).
- Specify how new optional vs. required capabilities are introduced without breaking older readers (unknown required capability fails deterministically before execution/codegen).
- Reconcile strict unknown-field rejection with additive schema evolution; document reserved field numbers and retired fields explicitly.
- Specify canonical-wire-bytes SHA-256 hashing: deterministic field/collection/model ordering, exact decimal coefficient/scale encoding, excluded provenance metadata (if any), and cross-language golden hash vectors verified identically in Java (`dmn-ir-codec`) and Rust (`dmn-generator-rust`).
- Keep integrity vs. authenticity distinct: SHA-256 detects mutation/drift; cryptographic signing remains an optional deployment concern.

### 4.2 DSL source spans and comment-preserving formatting
- Introduce an immutable `SourceSpan` (`startLine`, `startColumn`, `endLine`, `endColumn`, `startOffset`, `endOffset`) across `DslModel`, `DmnDslDiagnostic`, and lowered DMN/FEEL error mapping.
- Map embedded FEEL parse and semantic diagnostics accurately back to original `.decision` file ranges, including multiline expressions, quoted identifiers, non-BMP Unicode characters (LSP UTF-16 code units vs. code points), and imported files.
- Preserve comments (`//` and `/* */`) across `DmnDslFormatter` with strict idempotence: `format(format(x)) == format(x)` and zero comment loss across all fixture types (headers, types, inputs, BKMs, expressions, decision tables, inline tests).
- Expose consistent machine-readable CLI diagnostics (e.g., `--format json` or stable structured output) with documented exit codes.

### 4.3 LSP and VS Code extension contract
- Support unsaved in-memory document overlays (`didOpen` / `didChange` / `didClose`) and cross-file workspace import resolution.
- Implement request versioning and cancellation so stale diagnostic/completion results from earlier document versions are discarded and never overwrite newer edits.
- Provide bounded, deterministic completion (declared types, record fields after `.`, inputs/decisions/BKMs in scope, hit policies, and core FEEL built-ins).
- Integrate inline `test` blocks with VS Code Test Explorer (`vscode.TestController`) displaying pass/fail status and expected-vs-actual diffs.
- Keep startup and memory bounded; document the required JDK/runtime discovery mechanism for the extension clearly.

### 4.4 Rust distribution and external consumer verification
- Provide a repeatable, versioned distribution for `dmn-generator-rust` (source crate packaging / release archive + documented Cargo consumption against `.dmnir` artifacts) verified from a clean directory outside the monorepo.
- Verify published Maven artifacts (`dmn-compiler`, `dmn-ir-codec`, `dmn-runtime`, `dmn-generator-java`, `dmn-frontend-dsl`, CLI JAR) from a clean external consumer project (`P17.4`) without reactor-internal access.

---

## 5. Work breakdown

Sizes are relative planning indicators (`S`/`M`/`L`), not dates. Assign an owner and ready slice contract before implementing each item.

| ID | Deliverable / affected responsibilities | Dependencies | Size | Exit evidence |
| --- | --- | --- | --- | --- |
| `R13-00` | Baseline inventory, CI run verification, and doc/ideation reconciliation | None | S | Recorded baseline revision and actual CI run status; `SECURITY.md`, `docs/todos/index.md`, `docs/dmnir.md`, and ideation `doc/index.md` / `README.md` reconciled with `1.2.0` reality |
| `R13-01` | DMNIR `v1` compatibility policy, capability evolution, and canonical-wire SHA-256 specification (ADR/spec) | `00` | M | Approved compatibility matrix (1.2 retained artifacts vs. 1.3 consumers), unknown-field policy, and canonical-wire hash rules with golden test vector spec |
| `R13-02` | DMNIR `v1` codec/producer/Rust implementation, retained-1.2 fixture tests, and Rust release packaging | `01` | L | Java and Rust pass all golden vectors and identical SHA-256 digests; retained `1.2.0` `.dmnir` fixtures pass/fail per matrix; clean external Rust consumer builds and runs |
| `R13-03` | DSL full `SourceSpan` propagation (including embedded FEEL & imports) and structured CLI diagnostics | `00` | M | Multiline, Unicode, embedded-FEEL, and cross-file diagnostics report exact start/end ranges; CLI structured output and exit codes verified |
| `R13-04` | Comment-preserving canonical DSL formatter | `03` | M | `format(format(x)) == format(x)` with zero comment loss across headers, records, tables, expressions, and tests; existing formatter tests preserved |
| `R13-05` | JVM Language Server (`dmn-lsp`) and bounded VS Code extension (`IDEA-015` MVP) | `03`, `04` | L | Highlighting, live diagnostics (unsaved buffers + stale-result discard), comment-safe formatting, basic symbol/field completion, and inline test execution verified end-to-end |
| `R13-06a` | Official OMG DMN TCK update (`3,407` → `3,437` cases) and 100% compliance across all 7 engines + DMN XML round-trip | `02` | L | `tck-official` submodule updated; **3,437 / 3,437 (100.00%)** verified across all 7 backends (`0` Spark fallback) and DMN 1.3/1.5/1.6 round-trip (`10,311 / 10,311`); `dmn-tck` `.dmnir` archive regenerated at `v1.0` (with retained `1.2.0` `v0` fixtures preserved); ledgers and `verify_documentation.py` updated |
| `R13-06` | Release & compatibility gates: external consumer smoke (`P17.4`), 3,437-case TCK regression ratchet (`P19.1`), Java/Protobuf API checks, and internal benchmark baselines | `02`, `03`, `06a` | M | Clean external Maven + Rust consumer projects pass; TCK case-key/outcome ratchet guards all 7 backends at 3,437 cases; API/wire checks and internal benchmark baseline recorded |
| `R13-07` | One bounded end-to-end adoption example (`IDEA-009` minimal slice) | `02`, `05`, `06` | M | Reusable data-quality BKM library + one multi-file `.decision` model passing VS Code inline tests, `.dmnir` compilation, DMN 1.6 XML export, and Java/Rust parity with reproducible measurements |
| `R13-08` | Release `1.3.0` readiness, changelog, and publication gates | `06`, `07` | S | Full reactor, TCK ratchet, Rust CI, VS Code extension package, docs/link/MkDocs checks, and release dry-run pass; publishing authorized separately |

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart TD
    R00["R13-00<br/>Baseline & doc reconciliation"] --> R01["R13-01<br/>DMNIR v1 & hash contract"]
    R01 --> R02["R13-02<br/>DMNIR v1 impl & Rust pkg"]
    R00 --> R03["R13-03<br/>DSL SourceSpans & CLI diag"]
    R03 --> R04["R13-04<br/>Comment-preserving formatter"]
    R03 --> R05["R13-05<br/>dmn-lsp & VS Code MVP"]
    R04 --> R05
    R02 --> R06a["R13-06a<br/>TCK 3,437 update & 100% 7-engine parity"]
    R02 --> R06["R13-06<br/>Consumer, TCK ratchet & API gates"]
    R03 --> R06
    R06a --> R06
    R02 --> R07["R13-07<br/>End-to-end adoption example"]
    R05 --> R07
    R06 --> R07
    R06 --> R08["R13-08<br/>Release 1.3.0 readiness"]
    R07 --> R08
```

First vertical milestone (prove before expanding editor features):

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    Edit["Edit .decision with comments<br/>in VS Code"] --> Diag["Live FEEL + DSL diagnostics<br/>at exact ranges"]
    Diag --> Fmt["Format-on-save<br/>comments preserved"]
    Fmt --> Test["Run inline test<br/>in Test Explorer"]
    Test --> Compile["Compile DMNIR v1<br/>+ SHA-256 digest"]
    Compile --> Run["Identical Java & Rust<br/>execution"]
```

---

## 6. Acceptance scenarios

1. **Retained artifact compatibility:** A retained `1.2.0` `.dmnir` artifact loaded by `1.3.0` Java and Rust consumers follows the documented compatibility policy—either executing with exact parity or failing with a deterministic version/capability diagnostic, never silently mis-evaluating.
2. **Cross-language canonical digest:** Compiling the same model produces identical canonical `.dmnir` bytes and identical SHA-256 digests in Java (`dmn-ir-codec`) and Rust (`dmn-generator-rust`); mutating any semantic field changes the digest; unknown required capabilities and malformed/oversized payloads fail deterministically before execution or codegen.
3. **Comment-safe formatting:** Formatting a `.decision` file containing line comments, block comments, table comments, and inline tests twice produces identical output (`format(format(x)) == format(x)`) with zero comments dropped or corrupted.
4. **Precise diagnostics:** Syntax errors, type mismatches, and unresolved references inside multiline FEEL expressions, decision table cells, Unicode identifiers, and imported `.decision` files report accurate start/end line and column ranges in both CLI and VS Code.
5. **VS Code unsaved-buffer & stale-result safety:** Rapidly editing an unsaved `.decision` file updates diagnostics accurately without stale diagnostics from an older revision overwriting newer state; inline `test` blocks run from the editor and report expected-vs-actual diffs.
6. **External consumer verification:** A clean external Maven project (consuming published `1.3.0` artifacts) and a clean external Rust project (consuming packaged `dmn-generator-rust` + `.dmnir`) compile and execute the adoption example with identical named results and errors, without monorepo internals.
7. **Official TCK 3,437-case parity & regression ratchet:** All 7 execution backends pass the updated pinned official TCK inventory (**3,437 / 3,437 cases each**, `0` failures, `0` errors, `0` Spark fallbacks) plus DMNIR → DMN 1.3/1.5/1.6 XML round-trip (`10,311 / 10,311`), guarded automatically by the committed case-key/outcome regression ratchet (`P19.1`).
8. **End-to-end adoption example:** The multi-file data-quality example (`IDEA-009` slice) passes inline tests, exports valid DMN 1.6 XML, compiles to DMNIR `v1`, and produces identical outputs in Java and Rust with reproducible recorded timings.
9. **Documentation & portfolio truth:** `SECURITY.md`, `docs/todos/index.md`, `docs/dmnir.md`, `CHANGELOG.md`, and ideation `doc/index.md` / `README.md` match actual delivered capabilities, verified evidence, and current supported release lines.

---

## 7. Verification and release gates

Use the existing Maven/JUnit/TCK/Cargo harness and [evidence-backed method](../../docs/dev/evidence-backed-spec-driven-development.md).

- **Maven toolchain:** `C:\10-tools\apache-maven-3.9.12\bin\mvn.cmd` (JDK 25). Run focused module tests first, downstream modules for shared contract changes, and full `mvn -Pformat verify` for schema/POM/API changes.
- **Rust toolchain:** `cargo test` and full pinned Rust TCK verification against the committed `.dmnir` corpus (`dmn-generator-rust`), plus clean-directory external consumer verification.
- **LSP & VS Code extension:** Automated LSP JSON-RPC integration tests (diagnostics, formatting, completion, cancellation, unsaved buffers, inline tests) + extension packaging (`vsce package` / VSIX verification).
- **TCK regression ratchet (`P19.1`):** Report exact case counts, passes, failures, errors, rejections, and fallback counts per backend separately; never shrink the denominator or weaken expected values.
- **Documentation & repo hygiene:** `python tools/verify_documentation.py`, `mkdocs build --strict`, `pytest tools/tests`, and `git diff --check`.
- **Claim discipline:** Record exact commands, tool versions, git revision, hardware/OS environment, and fixture inventory for every measurement. Never promote unmeasured targets (`<1 µs`, `<20 ms`, `<40 MB`) into release claims.
- **Release authorization:** External publication (Maven Central, GitHub Releases, VS Code Marketplace, or Cargo registry) requires explicit user authorization under `prompts/details/guardrails.md`.

---

## 8. Risks and readiness questions

| Risk / decision | Resolution gate |
| --- | --- |
| Canonical hashing turns into an unbounded semantic-equivalence problem | `R13-01` scopes 1.3 hashing explicitly to canonical-wire-bytes SHA-256 with documented inclusion/exclusion rules. |
| Renaming `v0` to `v1` breaks retained `1.2.0` artifacts unexpectedly | `R13-01`/`R13-02` define and test explicit 1.2 → 1.3 reader compatibility or deterministic rejection before freezing `v1`. |
| Comment-preserving formatter breaks idempotence on edge-case table layouts | `R13-04` gates editor format-on-save behind property/fixture tests verifying `format(format(x)) == format(x)` and zero comment loss. |
| UTF-16 vs. code-point offset mismatch shifts VS Code squiggles on Unicode | `R13-03`/`R13-05` require dedicated multiline and non-BMP Unicode span tests across CLI and LSP. |
| VS Code extension scope creeps into graphical modeling or full debugging | `R13-05` enforces the bounded MVP checklist; visual DRG and debugging remain explicitly deferred. |
| Parallel benchmark or native-CLI spikes delay `1.3.0` | Section 9 tracks `IDEA-021` and `IDEA-016` strictly off the 1.3 critical path; confirmed defects feed back into 1.3 without blocking release. |
| Rust packaging creates dual-version drift with Maven releases | `R13-02`/`R13-08` tie Rust distribution versioning and smoke verification into the release checklist. |

---

## 9. Parallel non-blocking tracks (targeting 1.4)

These workstreams may proceed in parallel using pinned `1.2.0`/`1.3.0` artifacts, but **must not block `1.3.0` release gates**:

1. **Native CLI feasibility experiment (`IDEA-021`, Phase 1 spike):**
   - Measure GraalVM Native Image buildability, binary size, cold-start latency, memory footprint, and behavioral parity for `DmnDslCli` on one host OS first before committing to 3-OS release packaging.
   - Confirmed reflection/resource metadata fixes may land in `dmn-runtime` if low-risk and tested.
2. **Cross-provider benchmark harness (`IDEA-016`, initial 2-provider slice):**
   - Build an independent benchmark harness with pinned release artifacts and a differential semantic parity oracle, starting with Toolkit (`DmnRuntime`, `dmn-generator-java`, `dmn-generator-rust`) vs. two reference providers before expanding to full multi-provider and Spark comparisons for 1.4.
   - Feed any confirmed semantic defects or performance regressions back into `1.3.0` as targeted fixes.

---

## 10. Continuation prompt

Read `prompts/actual-task.md`, `prompts/generall-prompt.md`, `prompts/details/guardrails.md`, this work package (`prompts/details/release-1.3-work-package.md`), `docs/architecture/chapters/02-Architecture Principles.md`, and ADRs `0012`, `0018`, `0025`, and `0026`.

Start with **`R13-00`** (baseline inventory, CI run verification, and documentation/ideation reconciliation) and **`R13-01`** (DMNIR `v1` compatibility matrix and canonical-wire SHA-256 specification). Do not freeze `dmnir/v1` or wire format-on-save into VS Code before completing their prerequisite contract gates (`R13-01` and `R13-03`/`R13-04`). Keep `IDEA-021` (native CLI) and `IDEA-016` (cross-provider benchmarks) off the `1.3.0` critical path, treat unmeasured performance numbers as hypotheses, and do not publish externally without explicit authorization.

---

## 11. `R13-00` baseline inventory and reconciliation — 2026-12-03

Status: **complete** (local uncommitted changes on `feature/release-1.3` and `dmn-compiler-toolkit-ideation`).

### Verified baseline & local toolchains
- **Branch / HEAD:** `feature/release-1.3` at `f1eb8e894bdc93b1bbe5b193c5710a1db5fa6af2` (branched from `v1.2.0` / `main` at `c7091ce3b4c24f4b4709ecaa34d7f25ac9b8b68d`).
- **Java:** OpenJDK `25.0.2` (Zulu `25.32+21-CA`, Windows 11 `amd64`).
- **Maven:** Apache Maven `3.9.12` (`C:\10-tools\apache-maven-3.9.12\bin\mvn.cmd`).
- **Rust:** `rustc 1.99.1`, `cargo 1.99.1`.
- **Python:** `3.11.1`.

### Verified GitHub Actions CI run status (`gh run list`)
- **`v1.2.0` / `main` (`c7091ce3b4c24f4b4709ecaa34d7f25ac9b8b68d`, 2026-11-26):**
  - `Maven CI` (`main`, run `45901354947`): `success`
  - `Rust artifact parity` (`main`, run `45901354907`; `v1.2.0`, run `45901363194`): `success`
  - `Deploy Documentation` (`main`, run `45901355016`): `success`
  - `Publish Maven release` (`v1.2.0`, run `45901363182`): `success`
- **`feature/release-1.3` (`f1eb8e894bdc93b1bbe5b193c5710a1db5fa6af2`, 2026-12-03):**
  - `Maven CI` (run `47183638157`): triggered on push (`in_progress` at check time).

### Reconciled documentation & ideation files
- `dmn-compiler-toolkit`:
  - `SECURITY.md` — updated active supported line to `1.2.x` and aligned security boundary wording with `dmn-ir-codec` and default-deny external Java policy.
  - `docs/dmnir.md` — fixed `DmnIrScalarDmnExporter` overload note to reflect verified `DMN_1_3`, `DMN_1_5`, and `DMN_1_6` support (verified against `DmnIrScalarDmnExporter.java` lines 362–368).
  - `docs/todos/index.md` — refreshed review date (`2026-12-03`), recorded `1.2.0` milestone, added `1.2.0` reactor/standalone modules (`dmn-ir-protobuf`, `dmn-ir-codec`, `dmn-frontend-dsl`, `dmn-tck`, `dmn-generator-rust`), and updated future initiatives.
- `dmn-compiler-toolkit-ideation`:
  - `README.md` — updated index range from `IDEA-001 through IDEA-020` to `IDEA-001 through IDEA-021`.
  - `doc/index.md` — reconciled statuses for `IDEA-001`, `IDEA-003`, `IDEA-004`, `IDEA-009`, `IDEA-010`, `IDEA-015`, `IDEA-016`, and `IDEA-021` against `1.2.0` reality and `1.3.0`/`1.4.0` plans.

### Verification evidence
- `python tools/verify_documentation.py` — **exit 0** (15 reactor modules verified; Spark checkpoint matches 3,407 unique native passing outcomes; 71 maintained pages and all navigation targets checked).
- `python -m unittest discover -s tools/tests -v` — **exit 0** (`Ran 73 tests in 20.858s — OK`).
- `mkdocs build --strict` — **exit 0** (`Documentation built in 16.58 seconds`).
