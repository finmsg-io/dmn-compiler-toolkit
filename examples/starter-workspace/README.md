# Minimal Decision Starter Workspace (v1.6.0)

Pinned toolchain version: **FinMsg DMN Compiler Toolkit `1.6.0`** (default packaging target: `DMNIR v1.0`).

This minimal workspace demonstrates the flagship policy-change loop:
1. Validate and test a baseline `.decision` policy (`policy-v1.decision`).
2. Evaluate a single case with rule-hit tracing (`eval --trace`).
3. Compare a threshold change (`policy-v2.decision`) against a versioned `fixture/v1` suite (`fixtures/cases.fixture.json`).
4. Compile a portable `.dmnir` artifact.

## One-command local / CI verification

```bash
# 1. Check and run inline tests on v1 and v2
dmnc check examples/starter-workspace/policy-v1.decision --strict
dmnc test  examples/starter-workspace/policy-v1.decision
dmnc check examples/starter-workspace/policy-v2.decision --strict
dmnc test  examples/starter-workspace/policy-v2.decision

# 2. Evaluate a case with rule-hit trace
dmnc eval examples/starter-workspace/policy-v1.decision \
  --input '{"Amount":15000,"CustomerTier":"STANDARD"}' --trace --format json

# 3. Bounded policy replay diff using fixture/v1
dmnc diff examples/starter-workspace/policy-v1.decision \
  examples/starter-workspace/policy-v2.decision \
  --dataset examples/starter-workspace/fixtures/cases.fixture.json \
  --format json

# 4. Compile portable DMNIR v1.0 artifact
dmnc compile examples/starter-workspace/policy-v2.decision \
  --out target/starter-policy-v2.dmnir --format json
```

CI verifies this workspace end-to-end in `StarterWorkspaceEndToEndTest`.
