# `dmn-compiler` TODO

<!-- generated-toc:start -->
## Table of contents

- [Current status](#contents-section-1)
- [Next planned work](#contents-section-2)
<!-- generated-toc:end -->

Last reviewed: 2026-12-08

The `dmn-compiler` module owns public compilation orchestration and resolver-independent model-source contracts.
It provides `DmnCompiler` (one-call compiler facade), `DmnModelResolver` / `FilesystemDmnModelResolver` / `InMemoryDmnModelResolver` (transitive multi-model loader), `DmnCompilerDiagnostic` (phase-aware aggregated diagnostics), and `DmnCompilationResult` (immutable model-set compilation result).

<a id="contents-section-1"></a>
## Current status

| Priority | Work item | Status | Evidence |
| --- | --- | --- | --- |
| P1.1 | Transitive DMN XML model loader | `done` | `DmnModelLoader`, `FilesystemDmnModelResolver`, `InMemoryDmnModelResolver` |
| P1.2 | Compiler one-call facade (`DmnCompiler`) | `done` | `DmnCompiler.compile(DmnSource, DmnModelResolver)` |
| P1.3 | Phase-aware diagnostic contract | `done` | `DmnCompilerDiagnostic` aggregates Load, XML, FEEL, Semantic, and IR diagnostics |
| P1.4 | Immutable whole-model-set compilation result | `done` | `DmnCompilationResult` |
| P6 | Full official CL2/CL3 TCK conformance | `done` | 100% strict self-verified conformance (3,391/3,391 cases, 6,782/6,782 outcomes); see TCK-CONF-001 |
| P13 | Multi-file streaming resolver integration | `done` | `DmnStreamResolver` (in `dmn-models`) |
| P14 | Fail-fast TCK execution guard & build quality gates | `done` | `OfficialTckSuiteTest` throws `IllegalStateException` if assets missing |
| P14.11 | Automated FEEL parser fuzzing & hostile-input stress tests | `done` | `FeelParserFuzzAndHostileInputTest` |

<a id="contents-section-2"></a>
## Next planned work

| Priority | Work item | Status | Target / Evidence |
| --- | --- | --- | --- |
| `R15-12` | CLI (`dmnc`) UX, diagnostics & doc alignment | `planned` (`v1.5.0`) | Zero-reflection arg parser (`--version`, per-subcommand `--help`, `--flag=value`, flexible flag order); surface `WARNING`/`INFO` & `DmnIrProductionException` spans; `format --check`/`--diff` & unchanged-file guard; ANSI snippets + `--format sarif\|github` + `test --junit`; multi-file/glob, `-I/--import-path`, stdin `-`; `dmnc eval`/`inspect`; direct constant FEEL eval in `DmnDslTestRunner`; align `docs/guides/user-manual.md` |
| `R15-11` | GraalVM Native Image portability, coverage & distribution | `planned` (`v1.5.0`) | Add `-march=compatibility`, trace `synthesize`/XML paths in `native-image-agent`, `linux-arm64` runner + complete `paths:` triggers + single `build-jars` fan-out, `-Os` size benchmark, GNU `sha256sum` archive checksums, provenance attestations, and `native-maven-plugin` `0.11.x` alignment |
| P20 | Cross-language decision generators (Rust, Golang, C++) | `proposed` | Rust & WebAssembly delivered (`dmn-generator-rust`); Go and C++ remain deferred proposals |


P20 is the single cross-language generation proposal. Its scope includes the
backend SPI, candidate Rust/Go/C++ lowering, runtime/ABI contracts and validation.
Java-generator and Runtime-IR entries are dependencies of this proposal, not
separately approved projects. Existing Runtime IR persistence is distinct from a
future native execution format. No zero-GC guarantee is established by this proposal.
