use dmn_generator_rust::{
    verify_and_generate_from_bytes, verify_and_generate_wasm_bundle_from_bytes, verify_and_sha256,
    wasm, wire,
};
use std::error::Error;
use std::fs::{self, File};
use std::io::Read;
use std::path::Path;

fn read_bounded(path: &Path) -> Result<Vec<u8>, Box<dyn Error>> {
    let mut bytes = Vec::new();
    File::open(path)?
        .take((wire::MAX_BYTES + 1) as u64)
        .read_to_end(&mut bytes)?;
    Ok(bytes)
}

fn main() -> Result<(), Box<dyn Error>> {
    let arguments: Vec<_> = std::env::args_os().skip(1).collect();
    if arguments.len() == 2 && arguments[0] == "--sha256" {
        let bytes = read_bounded(Path::new(&arguments[1]))?;
        let digest = verify_and_sha256(&bytes)?;
        println!("{digest}");
        return Ok(());
    }

    let (target_kind, artifact, output) = match arguments.as_slice() {
        [artifact, output] => ("rust", artifact, output),
        [flag, target, artifact, output] if flag == "--target" && target == "rust" => {
            ("rust", artifact, output)
        }
        [flag, target, artifact, output] if flag == "--target" && target == "wasm" => {
            ("wasm", artifact, output)
        }
        [flag, target, artifact, output] if flag == "--target" && target == "cdylib" => {
            ("cdylib", artifact, output)
        }
        _ => {
            return Err(
                "usage: dmn-generator-rust [--target rust|wasm|cdylib] <artifact.dmnir> <new-output-directory>\n       dmn-generator-rust --sha256 <artifact.dmnir>"
                    .into(),
            );
        }
    };

    let bytes = read_bounded(Path::new(artifact))?;
    let (source, schema_json) = if target_kind == "wasm" || target_kind == "cdylib" {
        let (src, schema) = verify_and_generate_wasm_bundle_from_bytes(&bytes)?;
        (src, Some(schema))
    } else {
        (verify_and_generate_from_bytes(&bytes)?, None)
    };

    let output = Path::new(output);
    fs::create_dir(output)?;
    fs::write(output.join("lib.rs"), source)?;
    if target_kind == "wasm" {
        fs::write(
            output.join("Cargo.toml"),
            "[package]\nname = \"generated-dmn\"\nversion = \"0.1.0\"\nedition = \"2024\"\npublish = false\n\n[lib]\npath = \"lib.rs\"\ncrate-type = [\"cdylib\", \"rlib\"]\n\n[profile.release]\nopt-level = \"z\"\nlto = \"thin\"\ncodegen-units = 1\npanic = \"abort\"\nstrip = true\n",
        )?;
        fs::write(output.join("dmn_wasm_host.mjs"), wasm::WASM_HOST_MJS)?;
        if let Some(schema) = schema_json {
            fs::write(output.join("dmn_schema.json"), schema)?;
        }
        fs::write(output.join("index.html"), wasm::WASM_BROWSER_HTML)?;
    } else if target_kind == "cdylib" {
        fs::write(
            output.join("Cargo.toml"),
            "[package]\nname = \"generated-dmn\"\nversion = \"0.1.0\"\nedition = \"2024\"\npublish = false\n\n[lib]\npath = \"lib.rs\"\ncrate-type = [\"cdylib\", \"rlib\"]\n\n[profile.release]\nopt-level = 3\nlto = \"thin\"\ncodegen-units = 1\n",
        )?;
        if let Some(schema) = schema_json {
            fs::write(output.join("dmn_schema.json"), schema)?;
        }
    } else {
        fs::write(
            output.join("Cargo.toml"),
            "[package]\nname = \"generated-dmn\"\nversion = \"0.1.0\"\nedition = \"2024\"\npublish = false\n\n[lib]\npath = \"lib.rs\"\n\n[profile.release]\nopt-level = 3\nlto = \"thin\"\ncodegen-units = 1\n",
        )?;
    }
    Ok(())
}
