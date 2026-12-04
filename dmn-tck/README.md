# `dmn-tck`

Opt-in pre-compiled portable DMNIR (`v1.0`) archive of the pinned official OMG DMN Technology Compatibility Kit (TCK) corpus.

## Contents

- **172** deduplicated `.dmnir` `v1.0` binary artifacts covering all **3,437** official TCK test cases (pinned TCK revision `ce9dbb4fd378cd5e07f38282dd32ad253b22d940`).
- Consumed by `dmn-tck-runner` (`optimized-generated-portable-java` and `TckDmnIrDmnXmlRoundTripTest` across DMN 1.3/1.5/1.6) and by `dmn-generator-rust` (`dmn-rust-tck-runner`).
- Retained `1.2.0` `v0` compatibility fixtures are stored separately under `dmn-ir-codec/src/test/resources/golden-vectors/gv-03-legacy-v0/`.

## Usage

Activated via the `-Ptck` Maven profile:

```bash
mvn -Ptck -pl dmn-tck-runner -Dtest=OfficialTckSuiteTest -Dtck.backend=optimized-generated-portable-java test
```

See [TCK Conformance](../docs/tck-conformance.md) and [Portable DMNIR](../docs/dmnir.md) for full details.
