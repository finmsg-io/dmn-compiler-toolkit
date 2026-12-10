use std::fs;
use std::path::PathBuf;
use std::process::Command;

fn fixture_0001() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../dmn-ir-codec/src/test/resources/golden-vectors/gv-03-legacy-v0/0001-input-data-string.dmnir")
}

fn has_wasm32_target() -> bool {
    Command::new("rustup")
        .args(["target", "list", "--installed"])
        .output()
        .map(|o| {
            o.status.success()
                && String::from_utf8_lossy(&o.stdout)
                    .lines()
                    .any(|l| l.trim() == "wasm32-unknown-unknown")
        })
        .unwrap_or(false)
}

#[test]
fn cli_target_wasm_compiles_and_executes_in_nodejs_webassembly() {
    let fixture = fixture_0001();
    assert!(fixture.is_file(), "missing fixture: {}", fixture.display());

    let out_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("target/wasm-abi-test-crate");
    if out_dir.exists() {
        fs::remove_dir_all(&out_dir).expect("clean previous wasm test dir");
    }

    let bin = env!("CARGO_BIN_EXE_dmn-generator-rust");
    let gen_out = Command::new(bin)
        .args([
            "--target",
            "wasm",
            fixture.to_str().unwrap(),
            out_dir.to_str().unwrap(),
        ])
        .output()
        .expect("run dmn-generator-rust --target wasm");
    assert!(
        gen_out.status.success(),
        "wasm codegen failed: {}",
        String::from_utf8_lossy(&gen_out.stderr)
    );

    let lib_rs = fs::read_to_string(out_dir.join("lib.rs")).expect("read generated lib.rs");
    assert!(lib_rs.contains("pub mod wasm_abi"));
    assert!(lib_rs.contains("pub unsafe extern \"C\" fn dmn_eval_json"));
    assert!(lib_rs.contains("pub extern \"C\" fn dmn_schema_json"));
    let cargo_toml =
        fs::read_to_string(out_dir.join("Cargo.toml")).expect("read generated Cargo.toml");
    assert!(cargo_toml.contains("cdylib"));
    assert!(out_dir.join("dmn_wasm_host.mjs").is_file());
    assert!(out_dir.join("dmn_schema.json").is_file());
    assert!(out_dir.join("index.html").is_file());
    let schema_file =
        fs::read_to_string(out_dir.join("dmn_schema.json")).expect("read generated dmn_schema.json");
    assert!(schema_file.contains("\"Full Name\""), "schema={schema_file}");
    assert!(
        schema_file.contains("\"Greeting Message\""),
        "schema={schema_file}"
    );

    // Always verify native Rust compilation of wasm_abi::eval_json_str
    let check = Command::new("cargo")
        .current_dir(&out_dir)
        .args(["check", "--offline"])
        .output()
        .expect("cargo check generated wasm crate");
    assert!(
        check.status.success(),
        "cargo check failed:\n{}",
        String::from_utf8_lossy(&check.stderr)
    );

    // If wasm32-unknown-unknown target is installed, build actual .wasm and run in Node.js!
    if !has_wasm32_target() {
        eprintln!("Skipping wasm32-unknown-unknown build (target not installed)");
        return;
    }

    let build = Command::new("cargo")
        .current_dir(&out_dir)
        .args(["build", "--release", "--target", "wasm32-unknown-unknown", "--offline"])
        .output()
        .expect("cargo build --target wasm32-unknown-unknown");
    assert!(
        build.status.success(),
        "wasm32 build failed:\n{}",
        String::from_utf8_lossy(&build.stderr)
    );

    let wasm_path = out_dir.join("target/wasm32-unknown-unknown/release/generated_dmn.wasm");
    assert!(wasm_path.is_file(), "missing .wasm output at {}", wasm_path.display());
    let wasm_bytes = fs::metadata(&wasm_path).unwrap().len();
    eprintln!("Compiled standalone DMN WebAssembly binary: {} bytes", wasm_bytes);

    // Verify real WebAssembly execution in Node.js if available
    if Command::new("node").arg("--version").output().is_ok() {
        let runner = out_dir.join("run_wasm_test.mjs");
        fs::write(
            &runner,
            r#"import fs from "fs";
import { loadDmnWasm } from "./dmn_wasm_host.mjs";

const bytes = fs.readFileSync("./target/wasm32-unknown-unknown/release/generated_dmn.wasm");
const dmn = await loadDmnWasm(bytes);
const schema = dmn.schema();
const sidecar = JSON.parse(fs.readFileSync("./dmn_schema.json", "utf8"));
if (!schema || JSON.stringify(schema) !== JSON.stringify(sidecar)) {
  throw new Error("Schema mismatch: " + JSON.stringify({ schema, sidecar }));
}
if (!schema.inputs.some((i) => i.name === "Full Name")) {
  throw new Error("Missing Full Name input in schema: " + JSON.stringify(schema));
}
const out = dmn.evaluate({ "Full Name": "John Doe" });
if (out["Greeting Message"] !== "Hello John Doe") {
  throw new Error("Unexpected Wasm output: " + JSON.stringify(out));
}
// Verify pre-compiled WebAssembly.Module instantiation path as well
const mod = new WebAssembly.Module(bytes);
const dmnFromMod = await loadDmnWasm(mod);
const out2 = dmnFromMod.evaluate({ "Full Name": "Jane" });
if (out2["Greeting Message"] !== "Hello Jane") {
  throw new Error("Unexpected Module Wasm output: " + JSON.stringify(out2));
}
console.log("WASM_NODE_PARITY_OK", JSON.stringify(out));
"#,
        )
        .expect("write run_wasm_test.mjs");

        let run = Command::new("node")
            .current_dir(&out_dir)
            .arg("run_wasm_test.mjs")
            .output()
            .expect("run node wasm test");
        assert!(
            run.status.success(),
            "Node.js Wasm execution failed:\nstdout: {}\nstderr: {}",
            String::from_utf8_lossy(&run.stdout),
            String::from_utf8_lossy(&run.stderr)
        );
        let stdout = String::from_utf8_lossy(&run.stdout);
        assert!(stdout.contains("WASM_NODE_PARITY_OK"), "stdout={stdout}");
    }
}
