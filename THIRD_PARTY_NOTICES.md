# Third-party sources and assets

The Android application began with the user-supplied source archive. Its previous comments claiming faithful parity are not verification evidence.

## EasyMocap

Source: https://github.com/zju3dv/EasyMocap
Pinned revision: e6006fd3814d5f8ad45a7ce965beb9bcc90767f2
Copyright Zhejiang University / ZJU3DV contributors. The upstream license is preserved in LICENSE-EasyMocap. Bundled YAML files and geometry assets originate from that project. Consult that license for use and redistribution conditions.

The data-driven SMPL implementation follows easymocap/smplmodel/body_model.py and lbs.py. Numerical test fixtures are generated from artificial numeric arrays and the pinned upstream calculations; they are not learned human-body assets or motion-capture demonstrations.

## MediaPipe

Android Tasks Vision: https://github.com/google-ai-edge/mediapipe (Apache-2.0).
The supplied pose_landmarker_lite.task is byte-identical to Google’s MediaPipe Pose Landmarker Lite float16 download. Its SHA-256 is 59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a. The APK uses this packaged file offline.

Model source: https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/latest/pose_landmarker_lite.task

## SMPL

No learned SMPL, SMPL-H, SMPL-X, MANO or FLAME parameter files are included. Such assets have their own terms and must be supplied by the user. Test models do not replace these assets.
