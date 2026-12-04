# End-to-End Data Quality Adoption Example (Release 1.3.0)

This bounded example (`IDEA-009` minimal slice) demonstrates the complete Release 1.3.0 authoring, compilation, and cross-language execution workflow:

- [`dq-library.decision`](dq-library.decision) — reusable data-quality BKM library (`IsNonEmpty`, `IsValidIsoCurrency`, `IsPositiveAmount`, `IsValidIbanLength`) with comments preserved under canonical formatting.
- [`payment-quality-check.decision`](payment-quality-check.decision) — multi-file payment quality gate importing `dq-library.decision`, combining a structured record input (`tPayment`), BKM calls, weighted scoring (`QualityScore`), a `FIRST` decision table (`ReleaseDecision`), and 3 inline `test` blocks.

## Reproducible Workflow Commands

```bash
# 1. Run inline DSL tests (structured JSON output)
java -jar dmn-compiler/target/dmn-compiler-1.2.0-cli.jar --format json test examples/data-quality-adoption/payment-quality-check.decision

# 2. Compile to portable DMNIR v1.0 and print canonical-wire SHA-256
java -jar dmn-compiler/target/dmn-compiler-1.2.0-cli.jar --format json compile examples/data-quality-adoption/payment-quality-check.decision --out payment-quality-check.dmnir

# 3. Verify identical canonical-wire SHA-256 and generate standalone zero-JVM Rust crate
dmn-generator-rust/target/release/dmn-generator-rust --sha256 payment-quality-check.dmnir
dmn-generator-rust/target/release/dmn-generator-rust payment-quality-check.dmnir ./generated-dmn

# 4. Run full automated cross-language parity check (Java CLI + Rust SHA-256 + Rust execution)
python tools/verify_adoption_example.py --offline

# 5. Run Java JUnit end-to-end check (comment-safe formatting, inline tests, DMNIR v1.0, DMN 1.6 XML round-trip)
mvn -o -pl dmn-compiler -Dtest=DataQualityAdoptionExampleTest test
```

## Recorded Verification Snapshot (2026-12-04)

Environment: Windows x86_64, OpenJDK `25.0.2+10-LTS`, Rust `edition = "2024"` (`--release --offline`), `feature/release-1.3` (`5d7c3f0`).

| Step | Measured Result |
| --- | --- |
| Comment-safe formatting (`DmnDslFormatter`) | Idempotent (`format(format(x)) == format(x)`), all `//` comments preserved |
| Inline DSL tests (`DmnDslCli --format json test`) | **3 / 3 passed** (`968.7 ms` cold JVM) |
| DMNIR `v1.0` compilation | `5,474 bytes` (`1,664.0 ms` cold JVM) |
| Canonical-wire SHA-256 (`Java == Rust`) | `sha256:54b24134c80f2477da5d7db5965b81aab034a1fd186937862db5c7eb577e2095` (`78.8 ms` Rust verify) |
| DMN 1.6 XML export & round-trip parity | **3 / 3 scenarios identical** (`DataQualityAdoptionExampleTest`) |
| Standalone zero-JVM Rust codegen & execution | Codegen `73.3 ms`; `cargo run --release` `9,556.5 ms`; 3 scenarios evaluated in `474 µs` — **100% identical** (`AUTO_RELEASE` / `MANUAL_REVIEW` / `REJECT`) |
