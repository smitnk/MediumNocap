# MediumNocap MP

Studio 0.8.0 uses Google MediaPipe Tasks Vision 0.10.32 directly on Android. The APK bundles both models, all three characters, and a sample clip. It needs Android 8 or newer, Android System WebView with WebGL, and camera permission only for live use. It installs separately from the previous Studio package and cannot read its private recordings.

## Capture

- **Live camera** uses Pose Landmarker Lite. Pick Mallow, Sky Pilot or Elf. Tap **Full view** to switch to head-to-waist framing. The front camera and the character preview mirror together. Use **Record** and **Stop** for up to 60 seconds of joint data. Export the latest take with **Export MP4**.
- **Import MP4** and **Process offline** use Pose Landmarker Full on up to 20 seconds at 12 samples per second. Use **Run demo** for a two-second animated NASA photo. Select a character to export a silent 640 × 640 H.264 video at 15 fps, or export the raw motion ZIP.
- Measurements are hip-relative in metres with Y up. The tracker follows one person. Hidden limbs, fast turns and occlusion can still cause errors. The character preview and video use a filtered copy of the joints. The ZIP preserves raw BODY25 observations, confidence, gaps and timestamps. MediaPipe has no separate little toes.
- This build excludes Python, EasyMocap, optional SMPL fitting, BVH and calibrated multi-camera processing. The previous implementation remains on [the Studio branch](https://github.com/smitnk/MediumNocap/tree/feat/studio-character-preview). Legacy scripts in this directory are excluded from the Gradle build.

## Build and test

From the repository root with JDK 17, Android SDK 34, Node 22, curl and FFmpeg installed, run `./gradlew -p android-upstream assembleDebug -Pabi=arm64-v8a`. Build-time downloads include the checksum-verified Full model and public demo image. Lite comes from the repository. No model download runs on the phone.

Use `-Pabi=x86_64` for an API 34 emulator and run `bash android-upstream/test_emulator.sh path/to.apk evidence` with both emulated cameras enabled. This turns networking off on the test emulator. The test runs real detection for the demo and inverted video import, checks camera frame processing and character switching, and decodes MP4 exports. A known walk drives the live export check because the emulator cameras display test patterns.

## Mallow rig

The Mallow debug APK uses a separate application ID ending in `.mallow` so older debug installations remain usable. The rig has 23 joints. The face is rigidly attached to the head, the shoulders share spine rotation, and the ankles use confident BODY25 heel-to-toe vectors. Thumb and toe pivots are available in Blender. The app does not infer finger gestures or facial expressions.

To regenerate the character from this directory, use Blender 4.3 with `blender -b -t 6 --python-exit-code 1 -P rig/mallow.py -- /tmp/mallow`. The editable model and skinned GLB are written together. Validate with `python3 tests/mallow_rig.py /tmp/mallow/Mallow.glb` before replacing `viewer/models/Mallow.glb`.
