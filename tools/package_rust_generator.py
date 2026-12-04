#!/usr/bin/env python3
"""Package dmn-generator-rust as a self-contained, versioned source release archive
and optionally verify it by extracting and running it from a clean directory
outside the monorepo (R13-02).
"""

from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RUST_DIR = ROOT / "dmn-generator-rust"
PROTO_SRC = ROOT / "dmn-ir-protobuf" / "src" / "main" / "proto" / "dmnir" / "v0" / "dmnir.proto"
LICENSE_SRC = ROOT / "LICENSE"
GOLDEN_DIR = ROOT / "dmn-ir-codec" / "src" / "test" / "resources" / "golden-vectors"


def read_crate_version() -> str:
    for line in (RUST_DIR / "Cargo.toml").read_text(encoding="utf-8").splitlines():
        if line.strip().startswith("version"):
            return line.split("=", 1)[1].strip().strip('"')
    raise RuntimeError("Could not determine crate version from dmn-generator-rust/Cargo.toml")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def stage_crate(dest: Path) -> None:
    dest.mkdir(parents=True, exist_ok=True)
    for rel in ["Cargo.toml", "Cargo.lock", "README.md", "build.rs", "rust-toolchain.toml"]:
        shutil.copy2(RUST_DIR / rel, dest / rel)
    shutil.copy2(LICENSE_SRC, dest / "LICENSE")
    shutil.copytree(RUST_DIR / "src", dest / "src")
    proto_dest = dest / "proto" / "dmnir" / "v0" / "dmnir.proto"
    proto_dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(PROTO_SRC, proto_dest)


def create_archive(output_dir: Path) -> tuple[Path, Path]:
    version = read_crate_version()
    archive_base = f"dmn-generator-rust-{version}"
    output_dir.mkdir(parents=True, exist_ok=True)
    archive_path = output_dir / f"{archive_base}.tar.gz"
    checksum_path = output_dir / f"{archive_base}.tar.gz.sha256"

    with tempfile.TemporaryDirectory(prefix="dmn-rust-pkg-") as tmp:
        stage_root = Path(tmp) / archive_base
        stage_crate(stage_root)
        with tarfile.open(archive_path, "w:gz") as tar:
            for item in sorted(stage_root.rglob("*")):
                arcname = item.relative_to(Path(tmp)).as_posix()
                info = tar.gettarinfo(item, arcname=arcname)
                info.uid = 0
                info.gid = 0
                info.uname = ""
                info.gname = ""
                info.mtime = 0
                if item.is_file():
                    with item.open("rb") as fh:
                        tar.addfile(info, fh)
                else:
                    tar.addfile(info)

    digest = sha256_file(archive_path)
    checksum_path.write_text(f"{digest}  {archive_path.name}\n", encoding="utf-8")
    return archive_path, checksum_path


def verify_external_consumer(archive_path: Path, offline: bool) -> None:
    gv01 = GOLDEN_DIR / "gv-01-minimal-scalar-v1.dmnir"
    expected_sha = None
    for line in (GOLDEN_DIR / "digests.tsv").read_text(encoding="utf-8").splitlines():
        if line.startswith("gv-01-minimal-scalar-v1.dmnir\t"):
            expected_sha = line.split("\t", 1)[1].strip()
            break
    if not expected_sha:
        raise RuntimeError("Missing GV-01 expected digest in digests.tsv")

    with tempfile.TemporaryDirectory(prefix="dmn-rust-external-") as tmp:
        extract_dir = Path(tmp)
        with tarfile.open(archive_path, "r:gz") as tar:
            if hasattr(tarfile, "data_filter"):
                tar.extractall(extract_dir, filter="data")
            else:
                tar.extractall(extract_dir)

        crate_dirs = [p for p in extract_dir.iterdir() if p.is_dir()]
        if len(crate_dirs) != 1:
            raise RuntimeError(f"Expected 1 extracted crate directory, found {len(crate_dirs)}")
        crate_dir = crate_dirs[0]

        cmd = ["cargo", "build", "--release", "--locked", "--bin", "dmn-generator-rust"]
        if offline:
            cmd.append("--offline")
        subprocess.run(cmd, cwd=crate_dir, check=True)

        exe = crate_dir / "target" / "release" / ("dmn-generator-rust.exe" if os.name == "nt" else "dmn-generator-rust")
        sha_out = subprocess.run([str(exe), "--sha256", str(gv01)], capture_output=True, text=True, check=True)
        actual_sha = sha_out.stdout.strip()
        if actual_sha != expected_sha:
            raise RuntimeError(f"External Rust --sha256 mismatch: expected {expected_sha}, got {actual_sha}")

        gen_dir = extract_dir / "generated-gv01"
        subprocess.run([str(exe), str(gv01), str(gen_dir)], check=True)

        # Build and execute a clean consumer binary against the generated zero-dependency crate
        consumer_dir = extract_dir / "consumer"
        (consumer_dir / "src").mkdir(parents=True)
        (consumer_dir / "Cargo.toml").write_text(
            '[package]\nname = "external-consumer"\nversion = "0.1.0"\nedition = "2024"\n\n'
            '[dependencies]\ngenerated-dmn = { path = "../generated-gv01" }\n',
            encoding="utf-8",
        )
        (consumer_dir / "src" / "main.rs").write_text(
            'use generated_dmn::{Value, evaluate};\n'
            'use std::collections::BTreeMap;\n'
            'fn main() {\n'
            '    let mut inputs = BTreeMap::new();\n'
            '    inputs.insert(("urn:finmsg:gv01:scalar", "amount"), Value::Number { coefficient: "215".into(), scale: 1 });\n'
            '    let out = evaluate(&inputs).expect("evaluate failed");\n'
            '    let doubled = out.get(&("urn:finmsg:gv01:scalar", "doubled")).expect("missing doubled");\n'
            '    assert_eq!(doubled, &Value::Number { coefficient: "430".into(), scale: 1 });\n'
            '    println!("EXTERNAL_CONSUMER_OK");\n'
            '}\n',
            encoding="utf-8",
        )
        run_cmd = ["cargo", "run", "--release"]
        if offline:
            run_cmd.append("--offline")
        run_out = subprocess.run(run_cmd, cwd=consumer_dir, capture_output=True, text=True, check=True)
        if "EXTERNAL_CONSUMER_OK" not in run_out.stdout:
            raise RuntimeError(f"Unexpected consumer output: {run_out.stdout}")
        print(f"Verified standalone Rust package {archive_path.name} from clean external directory ({actual_sha}).")


def main() -> int:
    parser = argparse.ArgumentParser(description="Package and verify dmn-generator-rust release archive.")
    parser.add_argument("--output-dir", type=Path, default=ROOT / "target" / "rust-dist")
    parser.add_argument("--verify", action="store_true", help="Extract to a clean temp dir and verify end-to-end")
    parser.add_argument("--offline", action="store_true", help="Pass --offline to cargo during verification")
    args = parser.parse_args()

    archive_path, checksum_path = create_archive(args.output_dir)
    print(f"Created {archive_path} ({archive_path.stat().st_size} bytes)")
    print(f"Checksum {checksum_path}: {checksum_path.read_text(encoding='utf-8').strip()}")
    if args.verify:
        verify_external_consumer(archive_path, offline=args.offline)
    return 0


if __name__ == "__main__":
    sys.exit(main())
