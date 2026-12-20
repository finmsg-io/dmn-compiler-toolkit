# ADR-0023 — Pluggable Kafka Streams Execution Runtimes (Hot-Reloadable DMNIR, Linux Panama FFM Rust `cdylib`, and Sandboxed Embedded WASM)

| Field | Value |
| --- | --- |
| Status | Accepted (Implemented in `v1.6.0`) |
| Decision | ADR-0023 |
| Date | 2026-12-20 |
| Delivery target | `1.6.0` |

## Context

[ADR-0022](adr-0022-kafka-streams-integration-and-outcome-contract.md) established the core Apache Kafka Streams `4.x` integration (`dmn-integration-kafka-streams`) with `DmnKafkaStreamsEvaluator`, `DmnKafkaStreamsTopology`, lossless JSON/Protobuf/Avro codecs, `DmnTombstonePolicy`, and the `dmn.outcome/1` envelope and header contract.

Production Kafka Streams deployments exhibit four distinct operational profiles that should all share **one unchanged topology and `dmn.outcome/1` contract**:

1. **Default low-latency JVM streaming:** Zero-reflection Generated Java (`dmn-generator-java` via `DmnKafkaStreamsEvaluator.forFunction`).
2. **Dynamic policy hot-reloading without `javac`:** Atomic mid-stream updates from a compacted Kafka policy topic (`GlobalKTable`), config store, or file watcher while automatically updating `dmn.model.digest` and `dmn.model.version` headers on every emitted record.
3. **Zero-GC native execution on heavy models (Linux `x86_64` / `aarch64` Kubernetes pods):** Invoking `dmn-generator-rust` compiled as a native Linux shared library (`--target cdylib`, `.so`) directly on Kafka Streams task threads via JDK 25 Panama FFM (`java.lang.foreign`), eliminating JVM heap allocation and GC tail-latency spikes on deep financial decision graphs.
4. **Sandboxed, OS-independent hot-swappable policy bundles:** Executing `dmn-generator-rust --target wasm` `.wasm` artifacts inside a pure-Java memory-sandboxed WebAssembly runtime (`com.dylibso.chicory:runtime`, `provided` scope) with zero JNI/native libraries and zero JVM classloader leaks.

---

## Decision

### 1. Unified Supplier-Backed Topology Contract (`DmnReloadableEvaluator`)

- Add `DmnReloadableEvaluator` (`implements Supplier<DmnKafkaStreamsEvaluator>`) backed by an `AtomicReference<DmnKafkaStreamsEvaluator>` for lock-free, per-record atomic hot-swapping.
- Extend `DmnFixedKeyProcessorSupplier` and `DmnKafkaStreamsTopology` with `Supplier<DmnKafkaStreamsEvaluator>` overloads so each record reads the active evaluator snapshot in a single volatile read (~1 ns), guaranteeing that the evaluated logic, `dmn.model.digest`, and `dmn.model.version` headers switch atomically with zero dropped records and zero topology restarts.
- Provide `reloadDmnIr(byte[] dmnirBytes, ...)` (verifying `DMNIR v1.0` via `DmnIrArtifactReader` and computing the canonical `sha256:...` digest) and `reload(DmnKafkaStreamsEvaluator)` (supporting atomic hot-swap of `DmnRuntime`, WASM, or Generated Java evaluators).

### 2. Linux `x86_64` / `aarch64` Rust `cdylib` via JDK 25 Panama FFM (`DmnRustFfmEvaluator`)

- **Target OS scope (`v1.6.0`):** Explicitly scoped to **uniform Linux `x86_64` and `aarch64` (`arm64`) container / Kubernetes pods** (`lib<name>.so`). Windows and macOS native `.dll`/`.dylib` loading is explicitly out of scope for `v1.6.0`; `DmnRustFfmEvaluator` fails fast with a clear `UnsupportedOperationException` on non-Linux hosts.
- **Rust C-ABI (`dmn-generator-rust --target cdylib`):** Emit a zero-dependency Rust crate (`crate-type = ["cdylib", "rlib"]`, `opt-level = 3`) exporting 64-bit pointer-safe C-ABI symbols:
  - `dmn_ffm_alloc(len: usize) -> *mut u8`
  - `dmn_ffm_dealloc(ptr: *mut u8, len: usize)`
  - `dmn_ffm_eval_json(in_ptr: *const u8, in_len: usize, out_len_ptr: *mut usize) -> *mut u8`
- **Java FFM bridge (`DmnRustFfmEvaluator`):** Implemented strictly with standard JDK 25 `java.lang.foreign` (`Linker`, `SymbolLookup`, `Arena`, `MemorySegment`) — **zero external Java dependencies**. Uses `DmnLosslessJsonCodec` to preserve exact `BigDecimal` and `$dmnType` temporal semantics across the off-heap boundary and implements `AutoCloseable` to release the shared native library `Arena` cleanly.

### 3. Sandboxed Embedded WASM (`DmnWasmEvaluator`)

- Add `DmnWasmEvaluator` consuming `.wasm` binaries produced by `dmn-generator-rust --target wasm` (`dmn_alloc`, `dmn_dealloc`, `dmn_eval_json`).
- Execute inside **Chicory** (`com.dylibso.chicory:runtime`), a pure-Java WebAssembly runtime with **zero JNI / native dependencies**, declared with `<scope>provided</scope>` in `dmn-integration-kafka-streams` so services that do not use WASM pull zero transitive Chicory JARs.
- Use `ThreadLocal<Instance>` per compiled `WasmModule` so each Kafka Streams task thread operates on its own isolated linear memory with zero lock contention.

```mermaid
%%{init: {'theme':'neutral'}}%%
flowchart LR
    In[("Kafka Input Topic\nJSON / Protobuf / Avro")] --> Proc["DmnFixedKeyProcessor\n(Supplier<DmnKafkaStreamsEvaluator>)"]
    Proc --> R["DmnReloadableEvaluator\n(AtomicReference)"]
    R --> J["Generated Java\n(Default JVM Hot Path)"]
    R --> I["DmnRuntime\n(Hot-Reload DMNIR v1.0)"]
    R --> F["DmnRustFfmEvaluator\n(Linux x86_64/arm64 .so via JDK 25 FFM)"]
    R --> W["DmnWasmEvaluator\n(Sandboxed Chicory .wasm)"]
    Proc -->|OK / Tombstone| Out[("Enriched Topic\ndmn.outcome/1")]
    Proc -->|MALFORMED / ERROR| Dlq[("DLQ Topic")]
```

---

## Consequences

- **Positive:**
  - Adopters choose the exact runtime trade-off per Kafka Streams service — default Generated Java, dynamic DMNIR hot-reload, zero-GC Linux native Rust FFM, or sandboxed OS-independent WASM — without changing topology code or the `dmn.outcome/1` contract.
  - `dmn-integration-kafka-streams` keeps its strict minimal compile dependency boundary (`kafka-streams`, `avro`, and `chicory:runtime` are all `provided`; JDK 25 Panama FFM requires zero dependencies).
  - Closes the final ADR numbering gap (`ADR-0023`).
- **Negative / Trade-offs:**
  - `DmnRustFfmEvaluator` requires `--enable-native-access=ALL-UNNAMED` (or the caller module) on JDK 25+ and Linux `x86_64`/`aarch64` container images.
  - `DmnWasmEvaluator` trades peak raw throughput for pure-Java memory sandboxing and OS-independent hot-swap.

## References

- [ADR-0017 — Runtime independence and minimal dependency boundary](adr-0017-runtime-independence-and-minimal-dependency-boundary.md)
- [ADR-0021 — WebAssembly backend via `dmn-generator-rust`](adr-0021-webassembly-backend-via-rust.md)
- [ADR-0022 — Kafka Streams 4.x integration, lossless serde, and `dmn.outcome/1` contract](adr-0022-kafka-streams-integration-and-outcome-contract.md)
- [ADR-0027 — DMNIR `v1` compatibility and canonical-wire digest](adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)
