import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class StudioTest(unittest.TestCase):
    def test_real_video_and_upstream_optional_fit(self):
        assets = Path(os.environ["STUDIO_ASSETS"]).resolve()
        source = Path(os.environ["EASYMOCAP_SOURCE"]).resolve()
        script = Path(__file__).resolve().parent.parent / "run_upstream.py"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            command = [sys.executable, str(script), "--source", str(source)]
            subprocess.run(command + ["video", str(assets / "demo.mp4"), str(root / "track"), str(assets)], check=True)
            track = json.loads((root / "track/preview.json").read_text())
            self.assertEqual(track["mode"], "landmarks")
            self.assertGreaterEqual(track["detectedFrames"], 5)
            self.assertEqual(len(track["frames"][0]["joints"]), 25)
            self.assertNotEqual(track["frames"][0]["joints"], track["frames"][-1]["joints"])
            self.assertEqual(len(list((root / "track/keypoints3d").glob("*.json"))), track["detectedFrames"])
            self.assertFalse((root / "track/motion.bvh").exists())
            subprocess.run(command + ["verify-video", str(assets), str(root / "verify.json")], check=True)
            result = json.loads((root / "verify.json").read_text())
            self.assertEqual(result["fit_function"], "easymocap.pipeline.basic.smpl_from_keypoints3d")
            self.assertGreaterEqual(result["fitted_frames"], 5)
            self.assertEqual(result["bvh_frames"], result["fitted_frames"])
