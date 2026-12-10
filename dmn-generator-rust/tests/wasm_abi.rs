use std::fs;
use std::path::PathBuf;
use std::process::Command;

fn fixture_0001() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../dmn-ir-codec/src/test/resources/golden-vectors/gv-03-legacy-v0/0001-input-data-string.dmnir")
}

fn fixture_0014() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../dmn-ir-codec/src/test/resources/golden-vectors/gv-03-legacy-v0/0014-loan-comparison.dmnir")
}

fn fixture_0087() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../dmn-ir-codec/src/test/resources/golden-vectors/gv-03-legacy-v0/0087-chapter-11-example.dmnir")
}

fn has_node() -> bool {
    Command::new("node")
        .arg("--version")
        .output()
        .map(|o| o.status.success())
        .unwrap_or(false)
}

fn require_node_or_skip() -> bool {
    if has_node() {
        return true;
    }
    if std::env::var("CI").as_deref() == Ok("true")
        || std::env::var("REQUIRE_WASM_NODE_TEST").as_deref() == Ok("1")
    {
        panic!("Node.js is required for WebAssembly ABI execution tests when CI=true");
    }
    eprintln!("Skipping Node.js WebAssembly execution (node not found on PATH)");
    false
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

    // Verify real WebAssembly execution in Node.js (mandatory in CI)
    if require_node_or_skip() {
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
// Null input handling
const nullOut = dmn.evaluate({ "Full Name": null });
if (nullOut["Greeting Message"] !== null) {
  throw new Error("Expected null Greeting Message for null input: " + JSON.stringify(nullOut));
}
// Verify pre-compiled WebAssembly.Module instantiation path as well
const mod = new WebAssembly.Module(bytes);
const dmnFromMod = await loadDmnWasm(mod);
const out2 = dmnFromMod.evaluate({ "Full Name": "Jane" });
if (out2["Greeting Message"] !== "Hello Jane") {
  throw new Error("Unexpected Module Wasm output: " + JSON.stringify(out2));
}
// Non-object root JSON payload must return structured error envelope (not trap)
let gotRootErr = false;
try {
  dmn.evaluate([1, 2, 3]);
} catch (e) {
  gotRootErr = String(e.message).includes("object");
}
if (!gotRootErr) {
  throw new Error("Expected structured error for non-object JSON payload");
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

#[test]
fn cli_target_wasm_verifies_decimals_nulls_records_and_lists_in_nodejs() {
    if !has_wasm32_target() {
        eprintln!("Skipping wasm32-unknown-unknown multi-type ABI test (target not installed)");
        return;
    }

    let bin = env!("CARGO_BIN_EXE_dmn-generator-rust");

    // 1. 0087-chapter-11-example: nested records, booleans, exact DECIMAL128, null output
    let f0087 = fixture_0087();
    assert!(f0087.is_file(), "missing fixture: {}", f0087.display());
    let dir_0087 = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("target/wasm-abi-0087-crate");
    if dir_0087.exists() {
        fs::remove_dir_all(&dir_0087).expect("clean 0087 wasm dir");
    }
    let gen87 = Command::new(bin)
        .args(["--target", "wasm", f0087.to_str().unwrap(), dir_0087.to_str().unwrap()])
        .output()
        .expect("generate 0087 wasm crate");
    assert!(gen87.status.success(), "{}", String::from_utf8_lossy(&gen87.stderr));

    let build = Command::new("cargo")
        .current_dir(&dir_0087)
        .args(["build", "--release", "--target", "wasm32-unknown-unknown", "--offline"])
        .output()
        .expect("build 0087 wasm32");
    assert!(build.status.success(), "{}", String::from_utf8_lossy(&build.stderr));

    // 2. 0014-loan-comparison: decimals + list of records output
    let f0014 = fixture_0014();
    assert!(f0014.is_file(), "missing fixture: {}", f0014.display());
    let dir_0014 = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("target/wasm-abi-0014-crate");
    if dir_0014.exists() {
        fs::remove_dir_all(&dir_0014).expect("clean 0014 wasm dir");
    }
    let gen14 = Command::new(bin)
        .args(["--target", "wasm", f0014.to_str().unwrap(), dir_0014.to_str().unwrap()])
        .output()
        .expect("generate 0014 wasm crate");
    assert!(gen14.status.success(), "{}", String::from_utf8_lossy(&gen14.stderr));

    let build14 = Command::new("cargo")
        .current_dir(&dir_0014)
        .args(["build", "--release", "--target", "wasm32-unknown-unknown", "--offline"])
        .output()
        .expect("build 0014 wasm32");
    assert!(build14.status.success(), "{}", String::from_utf8_lossy(&build14.stderr));

    if require_node_or_skip() {
        let runner_87 = dir_0087.join("run_0087.mjs");
        fs::write(
            &runner_87,
            r#"import fs from "fs";
import { loadDmnWasm } from "./dmn_wasm_host.mjs";

const dmn = await loadDmnWasm(fs.readFileSync("./target/wasm32-unknown-unknown/release/generated_dmn.wasm"));
const schema = dmn.schema();
const appInput = schema.inputs.find((i) => i.name === "Applicant data");
if (!appInput || appInput.type.kind !== "record") {
  throw new Error("Expected nested record schema for Applicant data: " + JSON.stringify(schema));
}
const out = dmn.evaluate({
  "Applicant data": {
    Age: 35,
    MartitalStatus: "M",
    EmploymentStatus: "EMPLOYED",
    ExistingCustomer: true,
    Monthly: { Income: 10000, Repayments: 1000, Expenses: 2000 }
  },
  "Bureau data": { Bankrupt: false, CreditScore: 740 },
  "Requested product": { ProductType: "STANDARD LOAN", Rate: 0.045, Term: 36, Amount: 50000 },
  "Supporting documents": "YES"
});
if (out["Routing"] !== "ACCEPT" || out["Eligibility"] !== "ELIGIBLE") {
  throw new Error("Unexpected 0087 routing/eligibility: " + JSON.stringify(out));
}
if (out["Adjudication"] !== null) {
  throw new Error("Expected null Adjudication: " + JSON.stringify(out));
}
if (Math.abs(out["Required monthly installment"] - 1507.346223918779) > 1e-9) {
  throw new Error("Unexpected decimal installment: " + JSON.stringify(out));
}
console.log("WASM_0087_OK");
"#,
        )
        .expect("write run_0087.mjs");

        let run87 = Command::new("node")
            .current_dir(&dir_0087)
            .arg("run_0087.mjs")
            .output()
            .expect("run 0087 node");
        assert!(
            run87.status.success(),
            "0087 Wasm failed:\n{}\n{}",
            String::from_utf8_lossy(&run87.stdout),
            String::from_utf8_lossy(&run87.stderr)
        );

        let runner_14 = dir_0014.join("run_0014.mjs");
        fs::write(
            &runner_14,
            r#"import fs from "fs";
import { loadDmnWasm } from "./dmn_wasm_host.mjs";

const dmn = await loadDmnWasm(fs.readFileSync("./target/wasm32-unknown-unknown/release/generated_dmn.wasm"));
const out = dmn.evaluate({ RequestedAmt: 600000 });
const ranked = out["RankedProducts"];
if (!ranked || typeof ranked !== "object") {
  throw new Error("Expected RankedProducts record/list output: " + JSON.stringify(out));
}
if (!Array.isArray(ranked.metricsTable) || ranked.metricsTable.length < 3) {
  throw new Error("Expected metricsTable list of records: " + JSON.stringify(ranked));
}
console.log("WASM_0014_OK", ranked.metricsTable.length);
"#,
        )
        .expect("write run_0014.mjs");

        let run14 = Command::new("node")
            .current_dir(&dir_0014)
            .arg("run_0014.mjs")
            .output()
            .expect("run 0014 node");
        assert!(
            run14.status.success(),
            "0014 Wasm failed:\n{}\n{}",
            String::from_utf8_lossy(&run14.stdout),
            String::from_utf8_lossy(&run14.stderr)
        );
    }
}
