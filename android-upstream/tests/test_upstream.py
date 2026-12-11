"""Verify that the CLI uses the pinned upstream solver, not a Kotlin substitute."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class PortTest(unittest.TestCase):
    def test_upstream_reconstructs_known_points(self):
        script = Path(__file__).resolve().parent.parent / "run_upstream.py"
        source = Path(os.environ["EASYMOCAP_SOURCE"]).resolve()
        os.environ["PYTHONPATH"] = str(Path(__file__).resolve().parent)
        with tempfile.TemporaryDirectory() as directory:
            result = Path(directory) / "evidence.json"
            subprocess.run(
                [sys.executable, "-B", str(script), "--source", str(source),
                 "verify", str(result)], check=True,
            )
            evidence = json.loads(result.read_text())
            self.assertEqual(evidence["revision"], "e6006fd3814d5f8ad45a7ce965beb9bcc90767f2")
            self.assertLess(evidence["max_error_m"], 1e-6)
            self.assertEqual(evidence["hidden_joint_confidence"], 0)
            self.assertEqual(evidence["solver"], "easymocap.mytools.reconstruction")
            self.assertEqual(evidence["torch_device"], "cpu")
            self.assertLess(evidence["optimizer_error"], 1e-6)
            self.assertEqual(evidence["fitted_frames"], 5)
