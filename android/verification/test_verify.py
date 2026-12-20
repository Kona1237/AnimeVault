"""Integration regression: a deliberately malformed event must fail the public command."""
import json
from pathlib import Path
import subprocess
import sys
import unittest


class NegativeAcceptance(unittest.TestCase):
    def test_bad_field_fails_cli(self):
        run = subprocess.run([sys.executable, "-B", str(Path(__file__).with_name("verify.py")), "--force-failure"],
                             capture_output=True, text=True, timeout=600)
        self.assertEqual(run.returncode, 1)
        report = json.loads(run.stdout)
        self.assertEqual(report["status"], "FAIL")
        self.assertEqual([c["name"] for c in report["checks"] if c["status"] == "FAIL"], ["jsonl_coverage"])
        self.assertEqual(report["checks"][-1]["details"]["exit"], 1)


if __name__ == "__main__":
    unittest.main()
