from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_api_and_wire_compat as compat


class VerifyApiAndWireCompatTest(unittest.TestCase):
    def test_repo_proto_wire_and_golden_vectors_pass(self) -> None:
        rc = compat.main(["--proto-only"])
        self.assertEqual(rc, 0)

    def test_detects_proto_tag_removal_and_type_change(self) -> None:
        v0 = """
        syntax = "proto3";
        message Foo {
          string id = 1;
          int32 count = 2;
        }
        enum Kind {
          KIND_UNSPECIFIED = 0;
          KIND_A = 1;
        }
        """
        v1_ok = v0 + "\n// additive\n"
        self.assertEqual(compat.verify_proto_wire_compatibility(v0, v1_ok), [])

        v1_bad = """
        syntax = "proto3";
        message Foo {
          bytes id = 1;
        }
        enum Kind {
          KIND_UNSPECIFIED = 0;
        }
        """
        errs = compat.verify_proto_wire_compatibility(v0, v1_bad)
        self.assertTrue(any("wire type changed" in e for e in errs))
        self.assertTrue(any("field tag removed" in e for e in errs))
        self.assertTrue(any("enum value removed" in e for e in errs))

    def test_detects_java_api_removal_but_allows_additions(self) -> None:
        base = {"dmn-compiler": {"public final class Foo": ["public void a();", "public void b();"]}}
        curr_add = {
            "dmn-compiler": {
                "public final class Foo": ["public void a();", "public void b();", "public void c();"],
                "public final class Bar": ["public void x();"],
            }
        }
        errs, additions = compat.compare_api_snapshots(base, curr_add)
        self.assertEqual(errs, [])
        self.assertEqual(additions, 2)

        curr_break = {"dmn-compiler": {"public final class Foo": ["public void a();"]}}
        errs, _ = compat.compare_api_snapshots(base, curr_break)
        self.assertTrue(any("Removed public member" in e for e in errs))


if __name__ == "__main__":
    unittest.main()
