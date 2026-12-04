import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_tck_ratchet as ratchet


def _sample_accounting(backend: str = "optimized-generated-sparksql-hybrid", diagnostic: str = "NATIVE") -> dict:
    return {
        "revision": "ce9dbb4fd378cd5e07f38282dd32ad253b22d940",
        "backends": [backend],
        "inventory": {"directories": 2, "testXmlFiles": 2, "dmnFiles": 2, "decodedCases": 2},
        "statusCounts": {"PASSED": 2, "FAILED": 0},
        "outcomes": [
            {
                "entryId": "compliance-level-2/0001-input-data-string/0001-input-data-string-test-01.xml",
                "caseId": "001",
                "backend": backend,
                "status": "PASSED",
                "diagnostic": diagnostic,
            },
            {
                "entryId": "compliance-level-3/0001-filter/0001-filter-test-01.xml",
                "caseId": "002",
                "backend": backend,
                "status": "PASSED",
                "diagnostic": diagnostic,
            },
        ],
    }


class VerifyTckRatchetTest(unittest.TestCase):
    def test_committed_3437_baseline_and_spark_ledger_pass(self) -> None:
        if not ratchet.DEFAULT_BASELINE.is_file():
            self.skipTest("Baseline not yet generated")
        rc = ratchet.main([])
        self.assertEqual(rc, 0)

    def test_detects_regression_missing_case_and_spark_fallback(self) -> None:
        acc = _sample_accounting()
        baseline = ratchet.build_baseline_from_accounting(acc)
        self.assertEqual(ratchet.verify_accounting_json(baseline, acc), [])

        # Regression: PASSED -> FAILED
        reg = copy.deepcopy(acc)
        reg["outcomes"][0]["status"] = "FAILED"
        reg["statusCounts"] = {"PASSED": 1, "FAILED": 1}
        errs = ratchet.verify_accounting_json(baseline, reg)
        self.assertTrue(any("non-PASSED" in e for e in errs))

        # Shrunk denominator / missing case
        shrunk = copy.deepcopy(acc)
        shrunk["outcomes"] = shrunk["outcomes"][:1]
        shrunk["inventory"]["decodedCases"] = 1
        shrunk["statusCounts"] = {"PASSED": 1}
        errs = ratchet.verify_accounting_json(baseline, shrunk)
        self.assertTrue(any("Denominator drift" in e for e in errs))
        self.assertTrue(any("Missing 1 baseline" in e for e in errs))

        # Spark fallback regression
        fb = copy.deepcopy(acc)
        fb["outcomes"][1]["diagnostic"] = "FALLBACK"
        errs = ratchet.verify_accounting_json(baseline, fb)
        self.assertTrue(any("non-NATIVE" in e for e in errs))

    def test_rust_tsv_verification(self) -> None:
        acc = _sample_accounting(backend="optimized-interpreter", diagnostic="")
        baseline = ratchet.build_baseline_from_accounting(acc)
        with tempfile.TemporaryDirectory() as tmp:
            tsv = Path(tmp) / "rust-tck-accounting.tsv"
            tsv.write_text(
                "entryId\tcaseId\tstatus\n"
                "compliance-level-2/0001-input-data-string/0001-input-data-string-test-01.xml\t001\tPASSED\n"
                "compliance-level-3/0001-filter/0001-filter-test-01.xml\t002\tPASSED\n",
                encoding="utf-8",
            )
            self.assertEqual(ratchet.verify_rust_tsv(baseline, tsv), [])

            tsv.write_text(
                "entryId\tcaseId\tstatus\n"
                "compliance-level-2/0001-input-data-string/0001-input-data-string-test-01.xml\t001\tFAILED\n"
                "compliance-level-3/0001-filter/0001-filter-test-01.xml\t002\tPASSED\n",
                encoding="utf-8",
            )
            errs = ratchet.verify_rust_tsv(baseline, tsv)
            self.assertTrue(any("non-PASSED" in e for e in errs))


if __name__ == "__main__":
    unittest.main()
