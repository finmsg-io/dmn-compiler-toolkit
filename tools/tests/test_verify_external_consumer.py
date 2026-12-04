from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_external_consumer as consumer


class VerifyExternalConsumerTest(unittest.TestCase):
    def test_generates_standalone_maven_project_without_parent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            consumer.generate_external_maven_project(root, "1.3.0")
            pom = (root / "pom.xml").read_text(encoding="utf-8")
            self.assertNotIn("<parent>", pom)
            self.assertIn("<version>1.3.0</version>", pom)
            self.assertIn("dmn-compiler", pom)
            self.assertIn("dmn-ir-codec", pom)
            self.assertIn("dmn-generator-java", pom)
            self.assertTrue((root / "src" / "main" / "resources" / "pricing.decision").is_file())
            self.assertTrue(
                (root / "src" / "main" / "java" / "com" / "example" / "consumer" / "ExternalConsumerSmokeMain.java").is_file()
            )


if __name__ == "__main__":
    unittest.main()
