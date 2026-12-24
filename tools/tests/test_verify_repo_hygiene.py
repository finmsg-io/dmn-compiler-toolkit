from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from verify_repo_hygiene import check_hygiene  # noqa: E402


class VerifyRepoHygieneTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        (self.root / "pom.xml").write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0"><version>1.7.0</version></project>',
            encoding="utf-8",
        )
        (self.root / "SECURITY.md").write_text(
            "| Version | Supported | Notes |\n| --- | --- | --- |\n| 1.7.x | :white_check_mark: | Active |\n",
            encoding="utf-8",
        )
        (self.root / "docs-site").mkdir()
        (self.root / "docs-site/package.json").write_text('{"version": "1.7.0"}', encoding="utf-8")

    def test_clean_repo_passes_including_allowed_wasm_zips(self):
        files = [
            "README.md",
            "docs/assets/wasm/multifile-payment-routing-dmn.zip",
            "examples/wasm-browser-playground/wasm/multifile-payment-routing-decision.zip",
        ]
        self.assertEqual([], check_hygiene(self.root, files))

    def test_flags_forbidden_binaries_and_obsolete_files(self):
        files = [
            "prompts/report.pdf",
            "editors/vscode/ext.vsix",
            "zips/mod.zip",
            "docs/tck-dashboard.html",
            "mkdocs.yml",
        ]
        errors = check_hygiene(self.root, files)
        self.assertEqual(5, len(errors))

    def test_flags_stale_security_and_docs_site_versions(self):
        (self.root / "SECURITY.md").write_text(
            "| 1.2.x | :white_check_mark: | Stale |\n", encoding="utf-8"
        )
        (self.root / "docs-site/package.json").write_text('{"version": "1.6.0"}', encoding="utf-8")
        errors = check_hygiene(self.root, ["README.md"])
        self.assertEqual(2, len(errors))
        self.assertTrue(any("SECURITY.md" in e for e in errors))
        self.assertTrue(any("docs-site/package.json" in e for e in errors))


if __name__ == "__main__":
    unittest.main()
