use std::env;
use std::fs;
use std::path::{Path, PathBuf};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let out_dir = PathBuf::from(env::var("OUT_DIR")?);
    let target_file = out_dir.join("io.finmsg.dmn.dmnir.v0.rs");

    // Prefer the self-contained proto bundled in packaged releases (`proto/`),
    // falling back to the monorepo sibling module (`../dmn-ir-protobuf/...`).
    let manifest_dir = PathBuf::from(env::var("CARGO_MANIFEST_DIR")?);
    let bundled_dir = manifest_dir.join("proto");
    let monorepo_dir = manifest_dir.join("../dmn-ir-protobuf/src/main/proto");
    let schema_dir = if bundled_dir.join("dmnir/v0/dmnir.proto").exists() {
        bundled_dir
    } else if monorepo_dir.join("dmnir/v0/dmnir.proto").exists() {
        monorepo_dir
    } else {
        return Err(
            "Unable to locate dmnir/v0/dmnir.proto in crate proto/ or ../dmn-ir-protobuf/src/main/proto"
                .into(),
        );
    };
    let schema = schema_dir.join("dmnir/v0/dmnir.proto");
    println!("cargo:rerun-if-changed={}", schema.display());

    let mut config = prost_build::Config::new();
    let res = (|| -> Result<(), Box<dyn std::error::Error>> {
        if let Ok(protoc) = env::var("PROTOC") {
            config.protoc_executable(PathBuf::from(protoc));
        } else if let Ok(path) = protoc_bin_vendored::protoc_bin_path() {
            config.protoc_executable(path);
        }
        config.compile_protos(&[schema], &[schema_dir])?;
        Ok(())
    })();

    if let Err(ref e) = res {
        eprintln!("compile_protos failed: {e:?}");
        if let Some(cached) = find_cached_proto(&manifest_dir, &target_file) {
            fs::copy(&cached, &target_file)?;
            eprintln!("Copied cached schema from {}", cached.display());
            return Ok(());
        }
        res?;
    }
    Ok(())
}

fn find_cached_proto(manifest_dir: &Path, target_file: &Path) -> Option<PathBuf> {
    for profile in ["release", "debug"] {
        let build_dir = manifest_dir.join("target").join(profile).join("build");
        if let Ok(entries) = fs::read_dir(build_dir) {
            for entry in entries.flatten() {
                let candidate = entry.path().join("out/io.finmsg.dmn.dmnir.v0.rs");
                if candidate.exists() && candidate != target_file {
                    return Some(candidate);
                }
            }
        }
    }
    None
}
