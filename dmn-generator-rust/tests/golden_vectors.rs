use dmn_generator_rust::{
    verify_and_canonical_bytes, verify_and_generate_from_bytes, verify_and_sha256,
};
use std::fs;
use std::path::PathBuf;
use std::process::Command;

fn golden_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../dmn-ir-codec/src/test/resources/golden-vectors")
}

#[test]
fn golden_vectors_match_java_digests_and_contract() {
    let dir = golden_dir();
    let tsv = fs::read_to_string(dir.join("digests.tsv"))
        .expect("missing golden-vectors/digests.tsv");

    let mut count = 0usize;
    for line in tsv.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with("file\t") {
            continue;
        }
        let mut parts = trimmed.split('\t');
        let rel = parts.next().expect("file column");
        let expected_sha = parts.next().expect("sha256 column");
        let raw = fs::read(dir.join(rel)).unwrap_or_else(|e| panic!("failed reading {rel}: {e}"));

        // Must verify & generate valid Rust code (both v1.0 and retained 1.2.0 v0 fixtures)
        let generated = verify_and_generate_from_bytes(&raw)
            .unwrap_or_else(|e| panic!("Rust rejected valid golden vector {rel}: {e}"));
        assert!(
            generated.contains("pub fn evaluate"),
            "generated Rust missing evaluate() for {rel}"
        );

        // Must produce bit-for-bit identical SHA-256 digest as Java
        let actual_sha = verify_and_sha256(&raw)
            .unwrap_or_else(|e| panic!("Rust sha256 failed for {rel}: {e}"));
        assert_eq!(
            actual_sha, expected_sha,
            "Cross-language SHA-256 mismatch between Java and Rust for {rel}"
        );

        // For v1.0 golden vectors, canonical bytes must also match committed bytes bit-for-bit
        if !rel.starts_with("gv-03-legacy-v0/") {
            let canonical = verify_and_canonical_bytes(&raw).expect("canonical bytes");
            assert_eq!(
                canonical, raw,
                "Cross-language canonical wire bytes mismatch for {rel}"
            );
        }
        count += 1;
    }
    assert_eq!(count, 6, "expected 6 positive golden vectors (GV-01, GV-02, 4x GV-03)");

    // GV-04a: v1.99 rejected deterministically
    let gv04a = fs::read(dir.join("gv-04a-unsupported-minor-v1.99.dmnir")).unwrap();
    let err = verify_and_generate_from_bytes(&gv04a).unwrap_err().to_string();
    assert!(
        err.contains("unsupported DMNIR version"),
        "expected unsupported DMNIR version for GV-04a, got: {err}"
    );

    // GV-04b: unknown required_capabilities rejected deterministically
    let gv04b = fs::read(dir.join("gv-04b-unknown-capability-v1.dmnir")).unwrap();
    let err = verify_and_generate_from_bytes(&gv04b).unwrap_err().to_string();
    assert!(
        err.contains("unsupported DMNIR capability"),
        "expected unsupported DMNIR capability for GV-04b, got: {err}"
    );

    // GV-05: unknown wire field tag rejected before Protobuf decode
    let gv05 = fs::read(dir.join("gv-05-unknown-wire-field-v1.dmnir")).unwrap();
    let err = verify_and_generate_from_bytes(&gv05).unwrap_err().to_string();
    assert!(
        err.contains("field outside scalar profile") || err.contains("unknown"),
        "expected unknown wire field rejection for GV-05, got: {err}"
    );

    // GV-06: major = 2 rejected deterministically
    let gv06 = fs::read(dir.join("gv-06-unsupported-major-v2.dmnir")).unwrap();
    let err = verify_and_generate_from_bytes(&gv06).unwrap_err().to_string();
    assert!(
        err.contains("unsupported DMNIR version"),
        "expected unsupported DMNIR version for GV-06, got: {err}"
    );
}

#[test]
fn cli_sha256_matches_golden_digest() {
    let dir = golden_dir();
    let tsv = fs::read_to_string(dir.join("digests.tsv")).unwrap();
    let expected = tsv
        .lines()
        .find(|l| l.starts_with("gv-01-minimal-scalar-v1.dmnir\t"))
        .unwrap()
        .split('\t')
        .nth(1)
        .unwrap()
        .trim();

    let output = Command::new(env!("CARGO_BIN_EXE_dmn-generator-rust"))
        .arg("--sha256")
        .arg(dir.join("gv-01-minimal-scalar-v1.dmnir"))
        .output()
        .expect("failed running dmn-generator-rust --sha256");
    assert!(
        output.status.success(),
        "CLI failed: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    assert_eq!(String::from_utf8_lossy(&output.stdout).trim(), expected);
}
