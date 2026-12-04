//! Deterministic canonicalizer and canonical-wire-bytes SHA-256 digester for
//! portable DMNIR artifacts (ADR-0027).

use crate::proto::*;
use prost::Message;
use std::collections::{BTreeMap, BTreeSet};

const V1_CAPABILITY: &str = "dmnir.v1";

fn ref_key(r: &DmnIrReference) -> (&str, &str) {
    (r.model_namespace.as_str(), r.element_id.as_str())
}

fn identity_id(id: &Option<DmnIrElementIdentity>) -> &str {
    id.as_ref().map(|i| i.id.as_str()).unwrap_or("")
}

fn sort_refs(refs: &mut [DmnIrReference]) {
    refs.sort_by(|a, b| ref_key(a).cmp(&ref_key(b)));
}

/// Returns a deterministically ordered copy of `artifact` conforming to
/// ADR-0027 canonical graph ordering rules.
pub fn canonicalize(artifact: &DmnIrArtifact) -> DmnIrArtifact {
    let mut out = artifact.clone();

    if out.schema_version.as_ref().and_then(|v| v.major).unwrap_or(0) >= 1 {
        out.required_capabilities.sort_by(|a, b| {
            let a_base = a == V1_CAPABILITY;
            let b_base = b == V1_CAPABILITY;
            match (a_base, b_base) {
                (true, false) => std::cmp::Ordering::Less,
                (false, true) => std::cmp::Ordering::Greater,
                _ => a.cmp(b),
            }
        });
    }

    for model in &mut out.models {
        model
            .imports
            .sort_by(|a, b| (a.name.as_str(), a.model_namespace.as_str()).cmp(&(b.name.as_str(), b.model_namespace.as_str())));
        model
            .inputs
            .sort_by(|a, b| identity_id(&a.identity).cmp(identity_id(&b.identity)));
        for decision in &mut model.decisions {
            sort_refs(&mut decision.dependencies);
            sort_refs(&mut decision.knowledge_dependencies);
        }
        model
            .decisions
            .sort_by(|a, b| identity_id(&a.identity).cmp(identity_id(&b.identity)));
        model
            .record_definitions
            .sort_by(|a, b| identity_id(&a.identity).cmp(identity_id(&b.identity)));
        model
            .collection_definitions
            .sort_by(|a, b| identity_id(&a.identity).cmp(identity_id(&b.identity)));
        for bkm in &mut model.bkms {
            sort_refs(&mut bkm.knowledge_dependencies);
        }
        model
            .bkms
            .sort_by(|a, b| identity_id(&a.identity).cmp(identity_id(&b.identity)));
        for service in &mut model.decision_services {
            sort_refs(&mut service.output_decisions);
            sort_refs(&mut service.encapsulated_decisions);
            sort_refs(&mut service.input_decisions);
            sort_refs(&mut service.input_data);
        }
        model
            .decision_services
            .sort_by(|a, b| identity_id(&a.identity).cmp(identity_id(&b.identity)));
    }
    out.models.sort_by(|a, b| a.namespace.cmp(&b.namespace));

    let eval_order = canonicalize_evaluation_order(&out.models, &out.evaluation_order);
    out.evaluation_order = eval_order;
    out
}

fn canonicalize_evaluation_order(
    models: &[DmnIrModel],
    existing: &[DmnIrReference],
) -> Vec<DmnIrReference> {
    let mut decision_map: BTreeMap<(String, String), &DmnIrDecision> = BTreeMap::new();
    for model in models {
        for decision in &model.decisions {
            let id = identity_id(&decision.identity).to_string();
            decision_map.insert((model.namespace.clone(), id), decision);
        }
    }
    if decision_map.is_empty() || existing.len() != decision_map.len() {
        return existing.to_vec();
    }

    let mut in_degree: BTreeMap<(String, String), usize> = BTreeMap::new();
    let mut dependents: BTreeMap<(String, String), Vec<(String, String)>> = BTreeMap::new();
    for key in decision_map.keys() {
        in_degree.insert(key.clone(), 0);
        dependents.insert(key.clone(), Vec::new());
    }
    for (target, decision) in &decision_map {
        for dep in &decision.dependencies {
            let dep_key = (dep.model_namespace.clone(), dep.element_id.clone());
            if decision_map.contains_key(&dep_key) {
                *in_degree.get_mut(target).unwrap() += 1;
                dependents.get_mut(&dep_key).unwrap().push(target.clone());
            }
        }
    }

    let mut ready: BTreeSet<(String, String)> = BTreeSet::new();
    for (key, &deg) in &in_degree {
        if deg == 0 {
            ready.insert(key.clone());
        }
    }

    let mut result = Vec::with_capacity(decision_map.len());
    while let Some(next) = ready.pop_first() {
        result.push(DmnIrReference {
            model_namespace: next.0.clone(),
            element_id: next.1.clone(),
        });
        if let Some(deps) = dependents.get(&next) {
            for dependent in deps {
                let deg = in_degree.get_mut(dependent).unwrap();
                *deg -= 1;
                if *deg == 0 {
                    ready.insert(dependent.clone());
                }
            }
        }
    }

    if result.len() == decision_map.len() {
        result
    } else {
        existing.to_vec()
    }
}

/// Returns the canonical Protobuf wire bytes of `artifact`.
pub fn canonical_bytes(artifact: &DmnIrArtifact) -> Vec<u8> {
    crate::wire::canonicalize_wire(&canonicalize(artifact).encode_to_vec())
}

/// Computes the ADR-0027 canonical-wire-bytes SHA-256 digest (`sha256:...`).
pub fn sha256(artifact: &DmnIrArtifact) -> String {
    sha256_bytes(&canonical_bytes(artifact))
}

/// Pure FIPS 180-4 SHA-256 over raw bytes, formatted as `sha256:<64-hex>`.
pub fn sha256_bytes(data: &[u8]) -> String {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4,
        0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe,
        0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f,
        0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
        0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
        0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
        0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116,
        0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
        0xc67178f2,
    ];

    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab,
        0x5be0cd19,
    ];

    let bit_len = (data.len() as u64).wrapping_mul(8);
    let mut padded = Vec::with_capacity(((data.len() + 9 + 63) / 64) * 64);
    padded.extend_from_slice(data);
    padded.push(0x80);
    while (padded.len() % 64) != 56 {
        padded.push(0);
    }
    padded.extend_from_slice(&bit_len.to_be_bytes());

    for chunk in padded.chunks_exact(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                chunk[i * 4],
                chunk[i * 4 + 1],
                chunk[i * 4 + 2],
                chunk[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }

        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let temp1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);

            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }

        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }

    let mut out = String::with_capacity(7 + 64);
    out.push_str("sha256:");
    for word in h {
        use std::fmt::Write;
        let _ = write!(&mut out, "{word:08x}");
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nist_sha256_vectors() {
        assert_eq!(
            sha256_bytes(b""),
            "sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );
        assert_eq!(
            sha256_bytes(b"abc"),
            "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(
            sha256_bytes(b"abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
            "sha256:248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"
        );
    }
}
