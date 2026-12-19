# Codex Plain-MCP Setup & Smoke Workflow (`R16-15`)

Pinned toolkit version: **FinMsg DMN Compiler Toolkit `1.5.2`**
MCP transport: **stdio JSON-RPC 2.0** (`2025-03-26` / `2024-11-05`)
Default filesystem mode: **read-only** (workspace-confined; no writes unless `--allow-write` is explicitly enabled)

> **Non-blocking packaging note:** All workflows below run over plain MCP tools without requiring MCP App UI rendering or a custom host plugin package. If your Codex host supports MCP Apps, `dmn_workbench` is available as an optional visual layer; plain tool responses and repository files remain the primary contract.

## 1. Configure `dmn-lsp --mcp` in Codex

Add a stdio MCP server entry in your Codex MCP configuration (`~/.codex/config.toml` or project MCP config):

```toml
[mcp_servers.dmn-toolkit]
command = "java"
args = [
  "-Xmx256m",
  "-jar",
  "/absolute/path/to/dmn-lsp-1.5.2-server.jar",
  "--mcp",
  "--workspace",
  "/absolute/path/to/your/decision-repo"
]
```

To build the server JAR from source:

```bash
mvn -pl dmn-lsp -am package -DskipTests
```

## 2. Plain-MCP Smoke Workflow (Policy Change Review)

A verified Codex session executes the following 4-step loop on `examples/starter-workspace/`:

1. **Validate model (`dmn_check`):**
   - Call `dmn_check` with `{"path": "examples/starter-workspace/policy-v1.decision"}`.
   - Confirm `ok: true` and `diagnostics: []`.
2. **Evaluate with trace (`dmn_evaluate`):**
   - Call `dmn_evaluate` with `{"path": "examples/starter-workspace/policy-v1.decision", "inputs": {"Amount": 15000, "CustomerTier": "STANDARD"}, "trace": true}`.
   - Inspect `results` (`MANUAL_REVIEW`) and `trace` (`selectedRuleIds: [3]`).
3. **Bounded policy diff (`dmn_diff_policy`):**
   - Call `dmn_diff_policy` with:
     ```json
     {
       "baselinePath": "examples/starter-workspace/policy-v1.decision",
       "candidatePath": "examples/starter-workspace/policy-v2.decision",
       "datasetPath": "examples/starter-workspace/fixtures/cases.fixture.json"
     }
     ```
   - Confirm `fixtureSchema: "fixture/v1"`, `outputChangedCases: 1` (`standard-threshold-change`), `unchangedCases: 2`, and `errorCases: 0`.
4. **Error recovery (`MALFORMED_FIXTURE_OR_USAGE`):**
   - If a fixture record is missing `inputs`, `dmn_diff_policy` returns `isError: true` with `outcome: "MALFORMED_FIXTURE_OR_USAGE"` and `fixtureError: { file, recordIndex, fieldPath }` while keeping the stdio session healthy for subsequent calls.

## 3. Review Guardrail: Model Patch vs. Expectation Update

When using Codex to modify a decision policy:
- **Step A (Model patch):** Propose and review changes to `.decision` source files first, accompanied by `dmn_check` and `dmn_diff_policy` output showing exact case-level deltas.
- **Step B (Reviewed expectation update):** Only after the policy owner approves the output delta, update `expected` values in `fixture/v1` files or inline `test` blocks as a separate, explicitly reviewed edit with a per-case rationale. Never silently overwrite failing expectations in the same unreviewed step as a model edit.

## 4. Automated CI Verification

The complete plain-MCP stdio discovery, check, trace evaluation, `fixture/v1` diff, and malformed-fixture recovery loop is verified in CI by `DmnDevxLspAndCodexSmokeTest.codexPlainMcpSmokeWorkflowCheckEvalDiffAndMalformedFixtureRecovery`.
