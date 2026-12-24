import unittest

from tools import verify_cli_doc_examples as mod


SAMPLE_JAVA = """
        int code = switch (cmd) {
            case "check" -> runCheck();
            case "diff" -> runDiff();
            case "loadgen" -> runLoadgen();
            case "compile" -> runCompile();
            default -> 1;
        };
"""


class VerifyCliDocExamplesTest(unittest.TestCase):
    def test_valid_docs_pass(self) -> None:
        doc = """
| Command | Purpose |
| --- | --- |
| `check` | Parse |
| `diff` | Diff |
| `loadgen` | Load |
| `compile` | Compile |

```bash
dmnc loadgen model.decision --target jsonl --distribution boundary --rows 100
dmnc diff v1.decision v2.decision --dataset cases.jsonl
dmnc compile model.decision --target duckdb --out out.sql
```
"""
        self.assertEqual(mod.validate_cli_docs(SAMPLE_JAVA, doc), [])

    def test_catches_invalid_loadgen_and_diff_flags(self) -> None:
        doc = """
| Command | Purpose |
| --- | --- |
| `check` | Parse |
| `diff` | Diff |
| `loadgen` | Load |
| `compile` | Compile |

```bash
dmnc loadgen model.decision --target duckdb --profile boundary
dmnc diff --baseline v1.decision --candidate v2.decision --cases cases.jsonl
```
"""
        errors = mod.validate_cli_docs(SAMPLE_JAVA, doc)
        self.assertTrue(any("--profile" in e for e in errors))
        self.assertTrue(any("--target `duckdb`" in e for e in errors))
        self.assertTrue(any("--baseline" in e for e in errors))

    def test_catches_missing_implemented_command(self) -> None:
        doc = """
| Command | Purpose |
| --- | --- |
| `check` | Parse |

```bash
dmnc check model.decision
```
"""
        errors = mod.validate_cli_docs(SAMPLE_JAVA, doc)
        self.assertTrue(any("missing from docs/reference/cli-commands.md" in e for e in errors))


if __name__ == "__main__":
    unittest.main()
