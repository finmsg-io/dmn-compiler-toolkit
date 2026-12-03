# ADR-0027 — DMNIR `v1` Wire Compatibility, Evolution Policy, and Canonical-Wire Digest

| Field | Value |
| --- | --- |
| Status | Accepted |
| Decision | ADR-0027 |
| Date | 2026-12-03 |
| Approval | Approved by user on 2026-12-03 |
| Work Package | `R13-01` ([Release 1.3.0 work package](../../../prompts/details/release-1.3-work-package.md)) |
| Delivery target | 1.3.0 |

## Context

[ADR-0026](adr-0026-structured-portable-dmnir.md) established one authoritative structured portable DMNIR encoded with Protobuf, and Release `1.2.0` proved the experimental `v0` wire schema (`dmnir/v0/dmnir.proto`, profiles `0.0`–`0.11`) across all **3,407 / 3,407** pinned official OMG DMN TCK cases in both Java (`dmn-ir-codec` + `dmn-compiler`) and standalone zero-JVM Rust (`dmn-generator-rust`), plus DMN 1.3 / 1.5 / 1.6 XML regeneration.

However, `v0` explicitly carries no stability guarantee, no cross-version compatibility matrix, and no canonical content digest contract. Before `.dmnir` artifacts can be distributed and stored as independently deployed assets—or consumed by external Java/Rust pipelines—the toolkit must settle four concrete questions:

1. Which existing `v0` (`1.2.0`) and future `v1.x` artifacts new readers must accept or reject.
2. How additive minor features and semantic changes are introduced without breaking older consumers.
3. How strict unknown-field rejection (`DmnIrWireScanner` in Java and `wire.rs` in Rust) interacts with schema evolution.
4. What a canonical SHA-256 digest actually identifies (exact canonical wire bytes vs. general semantic equivalence).

## Decision

Graduate the proven `0.11` structured DMNIR graph to **`DMNIR v1.0`** with an explicit compatibility matrix, strict capability-gated evolution, and a deterministic **canonical-wire-bytes SHA-256 digest**.

### 1. Version identity and wire layout

- **Schema version:** `DmnIrSchemaVersion { major = 1, minor = 0 }`.
- **Semantics version:** `"finmsg-dmnir/1"`.
- **Baseline capability:** `required_capabilities = ["dmnir.v1"]` for `1.0` artifacts. Additive `1.x` minor extensions append stable, dot-namespaced capability strings (e.g., `dmnir.v1.<feature>`).
- **Wire layout continuity:** `v1.0` preserves the proven `0.11` message structures and field numbers without renumbering. Any future retired field number or enum value must be explicitly marked `reserved` in `.proto` per [ADR-0018](adr-0018-protobuf-schema-evolution-and-compatibility-contract.md).

### 2. Reader / writer compatibility matrix

| Artifact version | `1.2.0` consumers (`v0`) | `1.3.0` Java & Rust consumers (`v1.0`) | Future `1.x` consumers (`v1.y`, `y > 0`) |
| --- | --- | --- | --- |
| `v0` (`0.0`–`0.11`, retained `1.2.0` artifacts) | Accepted | **Accepted (deprecated transition window)**; verified against all 151 retained `1.2.0` TCK artifacts | May be removed in `2.0` with explicit deprecation notice |
| `v1.0` (`schema_version = 1.0`, `["dmnir.v1"]`) | Rejected (`UNSUPPORTED_VERSION`) | **Accepted** (default emitted format in `1.3.0`) | **Accepted** (guaranteed backward compatibility within major `1`) |
| `v1.y` (`y > reader_minor`, or unknown `required_capabilities`) | Rejected | **Rejected deterministically** (`UNSUPPORTED_VERSION` / `UNSUPPORTED_CAPABILITY`) before execution or codegen | Accepted if `y <= reader_minor` and all `required_capabilities` are known |
| `v2.0+` (`major >= 2`) | Rejected | **Rejected deterministically** (`UNSUPPORTED_VERSION`) | Rejected by `v1` readers |

Rules:
- `1.3.0` producers emit `v1.0` by default and never silently downgrade to `v0` or omit unsupported constructs.
- Compatibility is symmetric across Java (`dmn-ir-codec`) and Rust (`dmn-generator-rust`): both must accept and reject the exact same version/capability/wire-validity matrix.

### 3. Unknown-field policy and additive minor evolution

Both `DmnIrWireScanner` (Java) and `wire.rs` (Rust) **retain strict unknown-field rejection** before Protobuf decoding.

- In a decision compiler, silently discarding an unknown wire field (default `proto3` / `prost` behavior) could silently drop a constraint, guard, or semantic modifier and produce a wrong business decision.
- Therefore, **every additive `1.x` wire field MUST be accompanied by both a minor version increment (`1.1`, `1.2`, …) and a new `required_capabilities` label**.
- Older `1.0` readers reject newer `1.1` artifacts fail-fast (`UNSUPPORTED_VERSION` / `UNSUPPORTED_CAPABILITY` / `UNKNOWN_FIELD`) rather than silently ignoring new fields.
- Newer `1.1` readers accept both `1.0` and `1.1` artifacts, providing strict backward compatibility within major version `1` while guaranteeing zero silent semantic loss.

### 4. Canonical-wire-bytes SHA-256 digest

Define the artifact digest strictly as a **canonical-wire-bytes SHA-256 digest**, formatted as lowercase 64-character hexadecimal prefixed with `sha256:` (e.g., `sha256:e3b0c442...`).

- **Scope boundary:** The digest identifies **canonical serialized `.dmnir` wire bytes**, not general semantic equivalence across arbitrary source refactorings or rewrites.
- **Canonical serialization rules (enforced identically in Java and Rust):**
  1. **Protobuf wire canonicalization:** Fields emitted in ascending tag order; default `proto3` scalar values omitted; `optional` fields emitted only when explicitly present; no unknown fields; no duplicate singular/oneof tags; shortest canonical varint encoding; valid UTF-8 strings.
  2. **Deterministic graph ordering:**
     - `models` sorted by `namespace` (lexicographic UTF-8 code-point order).
     - `imports` sorted by `name`.
     - `inputs`, `decisions`, `record_definitions`, `collection_definitions`, `bkms`, and `decision_services` sorted by `identity.id`.
     - `dependencies` and `knowledge_dependencies` sorted by `(model_namespace, element_id)`.
     - `evaluation_order` topologically sorted with deterministic `(model_namespace, element_id)` tie-breaking.
     - `required_capabilities` emitted in canonical ascending order (with `"dmnir.v1"` first).
  3. **Exact decimal spelling:** `DmnIrDecimal.coefficient` matches `0|-?[1-9][0-9]*` (ASCII digits, no leading `+` or redundant leading zeros) with explicit signed `scale`.
  4. **Digest coverage:** Computed over the complete canonical `DmnIrArtifact` byte array (`schema_version`, `semantics_version`, `required_capabilities`, `root_model_namespace`, `models`, `evaluation_order`). `DmnIrImport.location_uri`, when present, is normalized to a deterministic relative hint and included in the hashed bytes.
  5. **Integrity vs. authenticity:** SHA-256 detects corruption and unintended drift. Cryptographic signing and producer identity verification remain separate outer-envelope deployment concerns.

### 5. Mandatory golden test vector specification (for `R13-02`)

Implementation of `R13-02` requires a committed cross-language golden vector suite verified identically by `dmn-ir-codec` (Java) and `dmn-generator-rust` (Rust):

| Vector ID | Artifact shape | Expected Java & Rust outcome |
| --- | --- | --- |
| `GV-01` | Minimal scalar `v1.0` artifact | Accepted; canonical bytes and `sha256:...` digest match bit-for-bit across Java and Rust |
| `GV-02` | Multi-model `v1.0` artifact (records, tables, dates, collections, BKMs, closures) | Accepted; identical `sha256:...` digest and identical evaluation outputs |
| `GV-03` | Retained `1.2.0` `v0` (`0.11`) `.dmnir` fixtures preserved from `1.2.0` (separate from the regenerated `v1.0` `dmn-tck` archive) | Accepted under deprecated `v0` transition policy; exact evaluation parity preserved in Java and Rust |
| `GV-04` | `v1.99` header or unknown `required_capabilities` entry | Rejected deterministically (`UNSUPPORTED_VERSION` / `UNSUPPORTED_CAPABILITY`) |
| `GV-05` | `v1.0` payload with an injected unknown wire field tag | Rejected deterministically (`UNKNOWN_FIELD`) before Protobuf decode |
| `GV-06` | `major = 2` artifact header | Rejected deterministically (`UNSUPPORTED_VERSION`) |

## Alternatives Considered

| Alternative | Reason not selected |
| --- | --- |
| Allow unknown wire fields in `v1` readers (standard `proto3` forward compatibility) | Risks silently dropping constraints or semantic modifiers in older runtimes, violating decision-correctness safety guarantees |
| General semantic-equivalence hashing across arbitrary source rewrites | Unbounded complexity (requires canonicalizing equivalent FEEL expressions and table factorizations); delays `1.3.0` without clear benefit over canonical-wire hashing |
| Drop `v0` (`1.2.0`) reader support immediately in `1.3.0` | Breaks existing `1.2.0` `.dmnir` artifacts and `dmn-tck` retained fixtures unnecessarily; a bounded `1.3.x` transition window is low-cost because `v1.0` preserves `0.11` wire tags |
| Compute digest only over a subset of fields via a custom binary serializer | Duplicates serialization code in Java and Rust and increases drift risk; hashing canonical Protobuf wire bytes reuses the verified wire format directly |

## Consequences

- External Java and Rust consumers gain a frozen, documented `v1.0` contract with deterministic SHA-256 artifact identity.
- Retained `1.2.0` `.dmnir` artifacts continue to work on `1.3.0` consumers during the documented deprecation window, tested continuously in CI.
- Any future `1.x` additive feature must declare a capability string and bump `minor`, keeping security and correctness fail-closed.
- `dmn-ir-codec` and `dmn-generator-rust` must expose a small public digest API (`VerifiedArtifact.sha256()` / Rust equivalent) backed by the golden vectors in `R13-02`.

## References

- [ADR-0018 — Protobuf Schema Evolution and Compatibility Contract](adr-0018-protobuf-schema-evolution-and-compatibility-contract.md)
- [ADR-0025 — Runtime IR Persistence and Compatibility Boundary](adr-0025-runtime-ir-persistence-and-compatibility-boundary.md)
- [ADR-0026 — One Authoritative Structured Portable DMNIR](adr-0026-structured-portable-dmnir.md)
- [Experimental portable DMNIR documentation](../../dmnir.md)
- [Release 1.3.0 work package](../../../prompts/details/release-1.3-work-package.md)
