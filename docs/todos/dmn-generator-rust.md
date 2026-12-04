# `dmn-generator-rust` TODO

Last reviewed: 2026-12-04

`dmn-generator-rust` is the standalone zero-JVM Rust 2024 crate that verifies `.dmnir` artifacts, computes canonical-wire SHA-256 digests identical to Java, and emits zero-dependency Rust crates. See the [Standalone Rust Generator Guide](../guides/rust-generator-guide.md).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| 3,437/3,437 (100.00%) pinned official OMG DMN TCK compliance | `done` | `ce9dbb4fd378cd5e07f38282dd32ad253b22d940` |
| DMNIR `v1.0` + legacy `v0` reader & canonical-wire SHA-256 parity | `done` | `canonical.rs`, `wire.rs`, `GV-01`..`GV-06` |
| Versioned standalone tarball packaging & clean external verification | `done` | `tools/package_rust_generator.py --verify --offline` |

## Next planned work

- Extract shared FEEL runtime into a pre-compiled `dmn-rust-runtime` library crate to speed up multi-model Rust builds (see [TCK & build-time performance optimization opportunities](index.md#tck-build-time-performance-optimization-opportunities)).
