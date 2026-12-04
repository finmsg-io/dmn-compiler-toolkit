# `dmn-ir-codec` TODO

Last reviewed: 2026-12-04

`dmn-ir-codec` provides bounded wire decoding (`DmnIrArtifactReader`), semantic graph verification (`DmnIrLimits`), and canonical-wire SHA-256 digesting (`DmnIrCanonicalizer`).

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| Bounded wire decoding & semantic verification (`v1.0` + `v0`) | `done` | `DmnIrArtifactReader`, `DmnIrLimits`, `DmnIrValidationException` |
| Canonical-wire SHA-256 digest (`sha256:<hex>`) | `done` | `DmnIrCanonicalizer` (`GV-01`..`GV-06` Java ↔ Rust parity) |
| Retained `1.2.0` `v0` compatibility fixtures | `done` | `dmn-ir-codec/src/test/resources/golden-vectors/gv-03-legacy-v0/` |

## Next planned work

- Maintain golden-vector digests and unknown-capability fail-closed tests for every future `v1.x` minor addition.
