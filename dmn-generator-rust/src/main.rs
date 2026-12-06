use dmn_generator_rust::{
    verify_and_generate_from_bytes, verify_and_generate_wasm_from_bytes, verify_and_sha256, wasm,
    wire,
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

    let (wasm_target, artifact, output) = match arguments.as_slice() {
        [artifact, output] => (false, artifact, output),
        [flag, target, artifact, output] if flag == "--target" && target == "rust" => {
            (false, artifact, output)
        }
        [flag, target, artifact, output] if flag == "--target" && target == "wasm" => {
            (true, artifact, output)
        }
        _ => {
            return Err(
                "usage: dmn-generator-rust [--target rust|wasm] <artifact.dmnir> <new-output-directory>\n       dmn-generator-rust --sha256 <artifact.dmnir>"
                    .into(),
            );
        }
    };

    let bytes = read_bounded(Path::new(artifact))?;
    let source = if wasm_target {
        verify_and_generate_wasm_from_bytes(&bytes)?
    } else {
        verify_and_generate_from_bytes(&bytes)?
    };

    let output = Path::new(output);
    fs::create_dir(output)?;
    fs::write(output.join("lib.rs"), source)?;
    if wasm_target {
        fs::write(
            output.join("Cargo.toml"),
            "[package]\nname = \"generated-dmn\"\nversion = \"0.1.0\"\nedition = \"2024\"\npublish = false\n\n[lib]\npath = \"lib.rs\"\ncrate-type = [\"cdylib\", \"rlib\"]\n\n[profile.release]\nopt-level = \"z\"\nlto = \"thin\"\ncodegen-units = 1\npanic = \"abort\"\nstrip = true\n",
        )?;
        fs::write(output.join("dmn_wasm_host.mjs"), wasm::WASM_HOST_MJS)?;
    } else {
        fs::write(
            output.join("Cargo.toml"),
            "[package]\nname = \"generated-dmn\"\nversion = \"0.1.0\"\nedition = \"2024\"\npublish = false\n\n[lib]\npath = \"lib.rs\"\n\n[profile.release]\nopt-level = 3\nlto = \"thin\"\ncodegen-units = 1\n",
        )?;
    }
    Ok(())
}
