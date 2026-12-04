//! Standalone Rust code generator and verifier for portable DMNIR artifacts (ADR-0027).

mod bounds;
pub mod canonical;
mod date;
mod decimal;
pub mod model;
mod power;
mod types;
pub mod wire;

pub mod proto {
    include!(concat!(env!("OUT_DIR"), "/io.finmsg.dmn.dmnir.v0.rs"));
}

use prost::Message;
use std::error::Error;

/// Strictly verifies `bytes` (wire scan + semantic/version validation) and
/// generates standalone zero-dependency Rust source code.
pub fn verify_and_generate_from_bytes(bytes: &[u8]) -> Result<String, Box<dyn Error>> {
    wire::verify(bytes)?;
    let artifact = proto::DmnIrArtifact::decode(bytes)?;
    let source = model::verify_and_generate(&artifact)?;
    Ok(source)
}

/// Strictly verifies `bytes` and returns its ADR-0027 canonical Protobuf wire bytes.
pub fn verify_and_canonical_bytes(bytes: &[u8]) -> Result<Vec<u8>, Box<dyn Error>> {
    wire::verify(bytes)?;
    let artifact = proto::DmnIrArtifact::decode(bytes)?;
    let _ = model::verify_and_generate(&artifact)?;
    Ok(canonical::canonical_bytes(&artifact))
}

/// Strictly verifies `bytes` and returns its ADR-0027 canonical-wire-bytes SHA-256 digest
/// formatted as `sha256:<64 lowercase hex>`.
pub fn verify_and_sha256(bytes: &[u8]) -> Result<String, Box<dyn Error>> {
    let canonical = verify_and_canonical_bytes(bytes)?;
    Ok(canonical::sha256_bytes(&canonical))
}
