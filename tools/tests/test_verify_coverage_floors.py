"""Unit tests for tools/verify_coverage_floors.py."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent.parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import verify_coverage_floors  # noqa: E402


class VerifyCoverageFloorsTest(unittest.TestCase):
    def _write_jacoco(self, root: Path, module: str, missed: int, covered: int) -> None:
        xml_dir = root / module / "target" / "site" / "jacoco"
        xml_dir.mkdir(parents=True, exist_ok=True)
        (xml_dir / "jacoco.xml").write_text(
            f'<report name="{module}">'
            f'<counter type="LINE" missed="{missed}" covered="{covered}"/>'
            f'<counter type="BRANCH" missed="10" covered="10"/>'
            f"</report>\n",
            encoding="utf-8",
        )

    def test_passes_when_all_modules_meet_floors(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self._write_jacoco(root, "mod-a", missed=20, covered=80)  # 80.0%
            cfg = {
                "modules": [
                    {"module": "mod-gen", "minLinePercent": None, "reason": "generated"},
                    {"module": "mod-a", "minLinePercent": 75.0},
                ]
            }
            ok, results = verify_coverage_floors.verify_floors(root, cfg)
            self.assertTrue(ok)
            self.assertEqual(results[0]["status"], "SKIPPED")
            self.assertEqual(results[1]["status"], "PASS")
            self.assertEqual(results[1]["actualLinePercent"], 80.0)

    def test_fails_when_module_drops_below_floor(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self._write_jacoco(root, "mod-a", missed=40, covered=60)  # 60.0%
            cfg = {"modules": [{"module": "mod-a", "minLinePercent": 65.0}]}
            ok, results = verify_coverage_floors.verify_floors(root, cfg)
            self.assertFalse(ok)
            self.assertEqual(results[0]["status"], "FAIL")

    def test_fails_when_jacoco_xml_missing_unless_allowed(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cfg = {"modules": [{"module": "mod-missing", "minLinePercent": 50.0}]}
            ok_strict, res_strict = verify_coverage_floors.verify_floors(root, cfg, allow_missing=False)
            self.assertFalse(ok_strict)
            self.assertEqual(res_strict[0]["status"], "MISSING")

            ok_relaxed, res_relaxed = verify_coverage_floors.verify_floors(root, cfg, allow_missing=True)
            self.assertTrue(ok_relaxed)
            self.assertEqual(res_relaxed[0]["status"], "MISSING_ALLOWED")

    def test_checked_in_floors_json_is_valid(self) -> None:
        data = json.loads(verify_coverage_floors.DEFAULT_FLOORS_PATH.read_text(encoding="utf-8"))
        self.assertGreaterEqual(len(data["modules"]), 16)


if __name__ == "__main__":
    unittest.main()
