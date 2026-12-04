# `dmn-ir-protobuf` TODO

Last reviewed: 2026-12-04

`dmn-ir-protobuf` owns the portable structured DMNIR Protobuf schema (`dmnir/v0/dmnir.proto`) and generated Java bindings (`io.finmsg.dmn.dmnir.proto.v0`), supporting both `v1.0` (`ADR-0027`) and legacy `1.2.0` `v0` (`0.0`–`0.11`) artifacts.

## Current status

| Item | Status | Evidence |
| --- | --- | --- |
| Portable DMNIR schema (`0.0`–`0.11`) | `done` | `dmn-ir-protobuf/src/main/proto/dmnir/v0/dmnir.proto` |
| DMNIR `v1.0` wire compatibility contract | `done` | [ADR-0027](../architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) |
| Automated Protobuf wire-compatibility gate | `done` | `tools/verify_api_and_wire_compat.py` + `docs/assets/api-baseline-1.3.json` |

## Next planned work

- Additive capability extensions (`v1.x`) governed by [ADR-0027](../architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md) and [ADR-0018](../architecture/adr/adr-0018-protobuf-schema-evolution-and-compatibility-contract.md).
