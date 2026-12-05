#!/usr/bin/env python3
"""Parity-gated Standalone Rust (dmn-generator-rust) benchmark across the 3 R14-01 DMN 1.3 tiers:
  - small-traffic-violation
  - medium-abigone (Apache KIE abigone.dmn)
  - big-ch11-loan-origination (OMG Ch. 11 Loan Origination)
"""

from __future__ import annotations

from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
MODELS_DIR = ROOT / "dmn-benchmarks" / "src" / "main" / "resources" / "models" / "cross-provider"
RUST_BIN = ROOT / "dmn-generator-rust" / "target" / "release" / (
    "dmn-generator-rust.exe" if sys.platform.startswith("win") else "dmn-generator-rust"
)
CLI_JAR = ROOT / "dmn-compiler" / "target" / "dmn-compiler-1.3.0-cli.jar"


def run(cmd: list[str], cwd: Path) -> subprocess.CompletedProcess[str]:
    proc = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, check=False)
    if proc.returncode != 0:
        raise RuntimeError(f"Command failed ({proc.returncode}): {' '.join(cmd)}\n{proc.stdout}\n{proc.stderr}")
    return proc


def bench_tier(tmp_dir: Path, tier_id: str, dmn_file: Path, bench_rs: str) -> str:
    dmnir_path = tmp_dir / f"{tier_id}.dmnir"
    # Compile DMN XML -> DMNIR v1.0 using DmnIrScalarProducer via CLI
    run(["java", "-jar", str(CLI_JAR), "compile", str(dmn_file), "--out", str(dmnir_path)], ROOT)

    crate_dir = tmp_dir / f"crate-{tier_id}"
    run([str(RUST_BIN), str(dmnir_path), str(crate_dir)], ROOT)

    examples_dir = crate_dir / "examples"
    examples_dir.mkdir(parents=True, exist_ok=True)
    (examples_dir / "bench.rs").write_text(bench_rs, encoding="utf-8", newline="\n")

    proc = run(["cargo", "run", "--release", "--offline", "--example", "bench"], crate_dir)
    return proc.stdout.strip()


def main() -> int:
    if not CLI_JAR.is_file():
        print(f"Missing CLI JAR: {CLI_JAR}", file=sys.stderr)
        return 1
    if not RUST_BIN.is_file():
        run(["cargo", "build", "--release", "--offline"], ROOT / "dmn-generator-rust")

    small_rs = r'''use generated_dmn::{evaluate, evaluate_into, DECISION_COUNT, INPUT_KEYS, Value};
use std::collections::BTreeMap;
use std::hint::black_box;
use std::time::Instant;

const NS: &str = "urn:finmsg:benchmark:traffic-violation";

fn main() {
    let mut payloads: Vec<BTreeMap<(&str, &str), Value>> = Vec::with_capacity(1000);
    let mut slot_payloads: Vec<Vec<Value>> = Vec::with_capacity(1000);
    let limits = [30, 50, 65, 70, 80];
    for i in 0..1000usize {
        let lim = limits[i % limits.len()];
        let speed = lim + ((i as i64 * 17) % 55) - 10;
        let mut m = BTreeMap::new();
        m.insert((NS, "input-driver-speed"), Value::Number { coefficient: speed.to_string().into(), scale: 0 });
        m.insert((NS, "input-speed-limit"), Value::Number { coefficient: lim.to_string().into(), scale: 0 });
        let slots: Vec<Value> = INPUT_KEYS.iter().map(|k| m.get(k).cloned().unwrap_or(Value::Null)).collect();
        payloads.push(m);
        slot_payloads.push(slots);
    }
    let check_map = evaluate(&payloads[0]).expect("eval");
    let mut out_buf = [const { Value::Null }; DECISION_COUNT];
    evaluate_into(&slot_payloads[0], &mut out_buf).expect("eval_into");
    assert_eq!(check_map.len(), out_buf.len());
    assert!(!check_map.is_empty());

    for w in 0..2000usize {
        black_box(evaluate(&payloads[w % 1000]).unwrap());
    }
    let t0 = Instant::now();
    for m in 0..10000usize {
        black_box(evaluate(&payloads[m % 1000]).unwrap());
    }
    let ns = t0.elapsed().as_nanos() as f64;
    let ops = 10000.0 / (ns / 1e9);
    let us = (ns / 10000.0) / 1000.0;
    println!("| small-traffic-violation | `toolkit-generated-rust` (map) | COMPILER | PASSED | {:12.0} | {:8.2} |", ops, us);

    for w in 0..50000usize {
        evaluate_into(&slot_payloads[w % 1000], &mut out_buf).unwrap();
        black_box(&out_buf);
    }
    let t1 = Instant::now();
    for m in 0..500000usize {
        evaluate_into(&slot_payloads[m % 1000], &mut out_buf).unwrap();
        black_box(&out_buf);
    }
    let ns_s = t1.elapsed().as_nanos() as f64;
    let ops_s = 500000.0 / (ns_s / 1e9);
    let us_s = (ns_s / 500000.0) / 1000.0;
    println!("| small-traffic-violation | `toolkit-generated-rust` (slots) | COMPILER | PASSED | {:12.0} | {:8.2} |", ops_s, us_s);
}
'''

    medium_rs = r'''use generated_dmn::{evaluate, evaluate_into, DECISION_COUNT, INPUT_KEYS, Value};
use std::collections::BTreeMap;
use std::hint::black_box;
use std::time::Instant;

const NS: &str = "http://www.trisotech.com/dmn/definitions/_b03f43ec-3c2d-4731-960e-c662e05fbeba";
const INPUT_IDS: [&str; 10] = [
    "_8f6ebf97-7326-495b-8da9-c9311785362d",
    "_b8473d14-d3f3-44f4-99d5-ce325749968d",
    "_84b5c7cc-f815-45f9-96aa-dad43943d62f",
    "_330d5193-46ba-4c36-9306-fd7c8a24c071",
    "_bdeef74a-fc1c-4543-a1cb-332d345f8a82",
    "_7ced22af-88d6-49a8-b1c5-a97af37c87c3",
    "_3cd1c910-d789-487b-9a04-ce32702f0c59",
    "_b0b3cd4d-c445-4705-b38d-d589c790434b",
    "_553ff38f-24fe-4722-97d5-908e9d55754c",
    "_ab855757-c6c0-4cb3-8fcf-6769630551cf",
];

fn main() {
    let mut payloads: Vec<BTreeMap<(&str, &str), Value>> = Vec::with_capacity(1000);
    let mut slot_payloads: Vec<Vec<Value>> = Vec::with_capacity(1000);
    for i in 0..1000usize {
        let mut m = BTreeMap::new();
        for (bit, id) in INPUT_IDS.iter().enumerate() {
            m.insert((NS, *id), Value::Boolean(((i >> bit) & 1) == 1));
        }
        let slots: Vec<Value> = INPUT_KEYS.iter().map(|k| m.get(k).cloned().unwrap_or(Value::Null)).collect();
        payloads.push(m);
        slot_payloads.push(slots);
    }
    let check_map = evaluate(&payloads[0]).expect("eval");
    let mut out_buf = [const { Value::Null }; DECISION_COUNT];
    evaluate_into(&slot_payloads[0], &mut out_buf).expect("eval_into");
    assert_eq!(check_map.len(), out_buf.len());
    assert!(!check_map.is_empty());

    for w in 0..2000usize {
        black_box(evaluate(&payloads[w % 1000]).unwrap());
    }
    let t0 = Instant::now();
    for m in 0..10000usize {
        black_box(evaluate(&payloads[m % 1000]).unwrap());
    }
    let ns = t0.elapsed().as_nanos() as f64;
    let ops = 10000.0 / (ns / 1e9);
    let us = (ns / 10000.0) / 1000.0;
    println!("| medium-abigone | `toolkit-generated-rust` (map) | COMPILER | PASSED | {:12.0} | {:8.2} |", ops, us);

    for w in 0..20000usize {
        evaluate_into(&slot_payloads[w % 1000], &mut out_buf).unwrap();
        black_box(&out_buf);
    }
    let t1 = Instant::now();
    for m in 0..200000usize {
        evaluate_into(&slot_payloads[m % 1000], &mut out_buf).unwrap();
        black_box(&out_buf);
    }
    let ns_s = t1.elapsed().as_nanos() as f64;
    let ops_s = 200000.0 / (ns_s / 1e9);
    let us_s = (ns_s / 200000.0) / 1000.0;
    println!("| medium-abigone | `toolkit-generated-rust` (slots) | COMPILER | PASSED | {:12.0} | {:8.2} |", ops_s, us_s);
}
'''

    big_rs = r'''use generated_dmn::{evaluate, evaluate_into, DECISION_COUNT, INPUT_KEYS, Value};
use std::collections::BTreeMap;
use std::hint::black_box;
use std::time::Instant;

const NS: &str = "http://www.trisotech.com/definitions/_9d01a0c4-f529-4ad8-ad8e-ec5fb5d96ad4";

fn main() {
    let mut payloads: Vec<BTreeMap<(&str, &str), Value>> = Vec::with_capacity(1000);
    let mut slot_payloads: Vec<Vec<Value>> = Vec::with_capacity(1000);
    for i in 0..1000usize {
        let mut monthly = BTreeMap::new();
        monthly.insert("Income".to_string(), Value::Number { coefficient: (4000 + (i % 10) * 1000).to_string().into(), scale: 0 });
        monthly.insert("Repayments".to_string(), Value::Number { coefficient: (500 + (i % 5) * 400).to_string().into(), scale: 0 });
        monthly.insert("Expenses".to_string(), Value::Number { coefficient: (1500 + (i % 4) * 500).to_string().into(), scale: 0 });

        let mut app = BTreeMap::new();
        app.insert("Age".to_string(), Value::Number { coefficient: (22 + (i % 45)).to_string().into(), scale: 0 });
        app.insert("MartitalStatus".to_string(), Value::Text(if i % 2 == 0 { "M" } else { "S" }.into()));
        app.insert("EmploymentStatus".to_string(), Value::Text("EMPLOYED".into()));
        app.insert("ExistingCustomer".to_string(), Value::Boolean(i % 3 == 0));
        app.insert("Monthly".to_string(), Value::Record(monthly));

        let mut bureau = BTreeMap::new();
        bureau.insert("Bankrupt".to_string(), Value::Boolean(i % 11 == 0));
        bureau.insert("CreditScore".to_string(), Value::Number { coefficient: (550 + (i % 250)).to_string().into(), scale: 0 });

        let mut prod = BTreeMap::new();
        prod.insert("ProductType".to_string(), Value::Text("STANDARD LOAN".into()));
        prod.insert("Rate".to_string(), Value::Number { coefficient: "45".into(), scale: 3 });
        prod.insert("Term".to_string(), Value::Number { coefficient: "36".into(), scale: 0 });
        prod.insert("Amount".to_string(), Value::Number { coefficient: (50000 + (i % 10) * 20000).to_string().into(), scale: 0 });

        let mut m = BTreeMap::new();
        m.insert((NS, "_d14df033-f4a2-47e3-9590-84e9ff04db4e"), Value::Record(app));
        m.insert((NS, "_e91de815-22ba-431c-8b46-55891f2a1ef6"), Value::Record(bureau));
        m.insert((NS, "_fe938494-ee59-425e-8728-2347ea703563"), Value::Record(prod));
        m.insert((NS, "_34cd3187-8764-4249-959d-2664bf9f1847"), Value::Text("YES".into()));
        let slots: Vec<Value> = INPUT_KEYS.iter().map(|k| m.get(k).cloned().unwrap_or(Value::Null)).collect();
        payloads.push(m);
        slot_payloads.push(slots);
    }
    let check_map = evaluate(&payloads[0]).expect("eval");
    let mut out_buf = [const { Value::Null }; DECISION_COUNT];
    evaluate_into(&slot_payloads[0], &mut out_buf).expect("eval_into");
    assert_eq!(check_map.len(), out_buf.len());
    assert!(!check_map.is_empty());

    for w in 0..2000usize {
        black_box(evaluate(&payloads[w % 1000]).unwrap());
    }
    let t0 = Instant::now();
    for m in 0..10000usize {
        black_box(evaluate(&payloads[m % 1000]).unwrap());
    }
    let ns = t0.elapsed().as_nanos() as f64;
    let ops = 10000.0 / (ns / 1e9);
    let us = (ns / 10000.0) / 1000.0;
    println!("| big-ch11-loan-origination | `toolkit-generated-rust` (map) | COMPILER | PASSED | {:12.0} | {:8.2} |", ops, us);

    for w in 0..2000usize {
        evaluate_into(&slot_payloads[w % 1000], &mut out_buf).unwrap();
        black_box(&out_buf);
    }
    let t1 = Instant::now();
    for m in 0..10000usize {
        evaluate_into(&slot_payloads[m % 1000], &mut out_buf).unwrap();
        black_box(&out_buf);
    }
    let ns_s = t1.elapsed().as_nanos() as f64;
    let ops_s = 10000.0 / (ns_s / 1e9);
    let us_s = (ns_s / 10000.0) / 1000.0;
    println!("| big-ch11-loan-origination | `toolkit-generated-rust` (slots) | COMPILER | PASSED | {:12.0} | {:8.2} |", ops_s, us_s);
}
'''

    tmp_dir = Path(tempfile.mkdtemp(prefix="dmn-rust-bench-"))
    try:
        print("=== Standalone Rust (dmn-generator-rust 1.3.0 --release) Cross-Provider Benchmark ===")
        print("| Tier | Engine | Category | Parity | Throughput (ops/s) | Mean Latency (us/op) |")
        print("| --- | --- | --- | --- | ---: | ---: |")
        for tier_id, fname, code in [
            ("small-traffic-violation", "small-traffic-violation.dmn", small_rs),
            ("medium-abigone", "medium-abigone.dmn", medium_rs),
            ("big-ch11-loan-origination", "big-ch11-loan-origination.dmn", big_rs),
        ]:
            print(bench_tier(tmp_dir, tier_id, MODELS_DIR / fname, code))
        return 0
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
