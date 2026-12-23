# Deployment & Security Reference

This reference summarizes the execution boundaries, sandboxing controls, artifact integrity guarantees, and security posture of the DMN Compiler Toolkit across JVM, Rust, WebAssembly, SQL/KQL, and AI/MCP deployments.

---

## 1. Execution Boundaries & Zero-Compiler Runtime

The toolkit separates **compile-time** authoring/lowering from **runtime** execution so production services never need XML parsers, FEEL compilers, or external code generators on the runtime classpath:

| Target | Deployed Production Artifact | Compiler Required at Runtime? | Runtime Dependencies |
| --- | --- | --- | --- |
| **Java Interpreter** | Precompiled `.dmnir` (`DMNIR v1.0`) | No | `dmn-runtime` + `dmn-ir-codec` |
| **Generated Java** | Compiled `.class` / `.jar` | No | `dmn-runtime` (lightweight FEEL helpers only) |
| **Standalone Rust** | Native binary or `cdylib` crate | No | **Zero** external crates |
| **WebAssembly (`wasm32`)** | Standalone `.wasm` module | No | Any Wasm runtime (browser, Wasmtime, Chicory) |
| **Spark SQL / Flink SQL / DuckDB SQL** | Pure-CTE `.sql` files | No | **Zero UDFs**, zero JVM jars on executors |
| **Microsoft KQL** | `.kql` tabular query or `.create-or-alter function` | No | Native ADX / Fabric / Sentinel engine |
| **Kafka Streams `4.x`** | `.dmnir`, Java class, `.wasm`, or Rust `cdylib` | No | Atomic hot-reload without restarting streams |

---

## 2. External Java Function Policy (`ExternalJavaPolicy`)

DMN 1.3+ allows Business Knowledge Models (BKMs) to declare external Java methods. By default, **all external Java reflection is denied**:

- **Default (`ExternalJavaPolicy.denyAll()`):** Blocks every `external java` invocation at runtime and compile-time constant folding.
- **Allowlist (`ExternalJavaPolicy.allowlist(...)`):** Permits only explicitly approved `(className, methodSignature)` pairs (for example, `java.lang.Math` functions required by official OMG TCK cases).
- **Zero-trust recommendation:** Keep `denyAll()` in untrusted or multi-tenant environments, or deploy to pure-SQL, KQL, Rust, or `wasm32` backends where reflection cannot exist by construction.

---

## 3. MCP Server & AI Tooling Sandboxing

The built-in MCP server (`dmn-lsp`, `17` tools) enforces strict workspace isolation:

- **Workspace root confinement:** Every file path argument is canonicalized and verified to reside inside the configured `--workspace` root; path traversal (`..`, symlinks escaping root) is rejected before file I/O.
- **Bounded execution:** Evaluation, synthesis, and CP-SAT verification enforce deterministic resource/time budgets.
- **No arbitrary code execution:** External Java BKMs remain denied by default (`ExternalJavaPolicy.denyAll()`).
- **Auditable changes:** All rule modifications emit canonical `.decision` diffs and can be verified with `dmn_diff_policy` and `dmn_prove_table_health` before merging.

---

## 4. Artifact Integrity & Supply-Chain Verification

- **Canonical `DMNIR v1.0` SHA-256 Digest ([ADR-0027](../architecture/adr/adr-0027-dmnir-v1-compatibility-and-canonical-digest.md)):** Every `.dmnir` artifact carries a deterministic SHA-256 digest with bit-for-bit Java ↔ Rust parity. Generated KQL and SQL artifacts embed this digest in header comments for end-to-end provenance tracking.
- **Release Attestation:** Maven Central JARs are GPG-signed and accompanied by SHA-256/SHA-512 checksums; GraalVM native `dmnc` binaries (`Linux`, `macOS`, `Windows`) ship with published `SHA256SUMS.txt` manifests.
- **Zero-telemetry builds:** All compiler, CLI, LSP, and documentation tooling runs completely offline without outbound network calls.

---

## 5. Vulnerability Disclosure & Supported Versions

Supported release lines, CVE disclosure channels, and response SLAs are published in `SECURITY.md` at the repository root.

- Report suspected vulnerabilities privately via GitHub Security Advisories rather than public issues.
- Automated CI enforces Maven Enforcer dependency convergence, per-module JaCoCo coverage floors, `tools/verify_repo_hygiene.py`, and `tools/verify_cli_doc_examples.py` (`ci.yml`), plus `.github/workflows/security-audit.yml` (blocking `npm audit --omit=dev --audit-level=high` for `editors/vscode` and `editors/mcp-app`, advisory audit for static build-only `docs-site`, and `actions/dependency-review-action@v4` on PRs). Optional OWASP Dependency-Check (`mvn -Psecurity-scan verify`) is available for manual pre-release sweeps.

---

## Related Documentation

- [Architecture Overview](../architecture.md)
- [Portable DMNIR (v1.0)](../dmnir.md)
- [Supported Targets & Compatibility](../architecture/backend-parity-matrix.md)
- [MCP & Workbench Tutorial](../guides/mcp-server-tutorial.md)
