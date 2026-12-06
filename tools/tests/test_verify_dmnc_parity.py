"""Unit tests for tools/verify_dmnc_parity.py."""

from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent.parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import verify_dmnc_parity  # noqa: E402


class VerifyDmncParityTest(unittest.TestCase):
    def test_zero_jdk_env_strips_java_home_and_jdk_paths(self) -> None:
        orig_java_home = os.environ.get("JAVA_HOME")
        orig_path = os.environ.get("PATH", "")
        try:
            os.environ["JAVA_HOME"] = "/opt/graalvm-jdk-25"
            os.environ["PATH"] = os.pathsep.join(["/usr/bin", "/opt/zulu-jdk-25/bin", "/usr/local/bin"])
            cleaned = verify_dmnc_parity.zero_jdk_env()
            self.assertNotIn("JAVA_HOME", cleaned)
            self.assertNotIn("zulu-jdk-25", cleaned["PATH"])
            self.assertIn("/usr/bin", cleaned["PATH"])
        finally:
            if orig_java_home is None:
                os.environ.pop("JAVA_HOME", None)
            else:
                os.environ["JAVA_HOME"] = orig_java_home
            os.environ["PATH"] = orig_path

    def test_default_example_exists(self) -> None:
        self.assertTrue(verify_dmnc_parity.DEFAULT_EXAMPLE.is_file())


if __name__ == "__main__":
    unittest.main()
