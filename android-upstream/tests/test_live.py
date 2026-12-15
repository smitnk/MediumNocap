"""Exercise the same NV21 stream used by Android, including rotation and loss."""
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest
import cv2
import numpy as np

ROOT = Path(__file__).resolve().parents[1]


def packet(bgr):
    h,w = bgr.shape[:2]
    y,u,v = np.split(cv2.cvtColor(bgr,cv2.COLOR_BGR2YUV_I420).ravel(),[w*h,5*w*h//4])
    return y.tobytes()+np.column_stack((v,u)).tobytes()


class CameraTest(unittest.TestCase):
    def test_camera_stream(self):
        assets = Path(os.environ['STUDIO_ASSETS']).resolve()
        stream = cv2.VideoCapture(str(assets/'demo.mp4'))
        ok, person = stream.read()
        stream.release()
        self.assertTrue(ok)
        for angle in (0,90,180,270):
            frame = packet(np.ascontiguousarray(np.rot90(person,angle//90)))
            empty = packet(np.zeros_like(person))
            run = subprocess.run([sys.executable,str(ROOT/'live.py'),str(assets),
                                  '480','480',str(angle)],input=frame+empty+frame,
                                 capture_output=True,timeout=60)
            self.assertEqual(run.returncode,0,run.stderr)
            poses = [json.loads(s[5:]) for s in run.stdout.splitlines() if s.startswith(b'POSE ')]
            self.assertEqual(len(poses),3)
            self.assertEqual(len(poses[0]),25)
            self.assertIsNone(poses[1])
            self.assertGreater(poses[2][1][1],0)

    def test_half_mode_tracks_shoulders_without_legs(self):
        assets=Path(os.environ["STUDIO_ASSETS"]).resolve()
        stream=cv2.VideoCapture(str(assets/'demo.mp4'))
        ok,img=stream.read()
        stream.release()
        self.assertTrue(ok)
        upper=cv2.resize(img[:360],(480,360))
        proc=subprocess.run([sys.executable,str(ROOT/'live.py'),str(assets),'480','360','0','half'],
                            input=packet(upper),capture_output=True,check=True,timeout=60)
        pose=json.loads(proc.stdout.split(b'POSE ')[1])
        self.assertGreater(min(pose[j][3] for j in (2,5)),.3)
        self.assertTrue(all(pose[j][3]==0 for j in range(9,15)))
