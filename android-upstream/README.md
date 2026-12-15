# MediumNocap Studio · upstream EasyMocap offline on Android

The Studio APK installs alongside the earlier preview. One person, one phone camera or video, no PC, no cloud and no Internet permission.

## Live camera

Tap **Live camera** on the home screen and allow Camera access. The first launch extracts the bundled runtime. Set the phone where your whole body is visible. **Mallow** starts selected. Choose **Sky Pilot** or **Elf** to change characters, **Rotate** to orbit the model, or **Flip camera** to switch between available cameras. Turn the phone sideways for side-by-side views. **Stop camera** returns to your previous clip. Camera access stops when the activity pauses.

The character rests when no person is detected. The camera preview can run faster than pose estimation. Studio requests a fresh NV21 frame after each inference, rotates it into display orientation, and reuses the offline OpenCV Zoo detectors and BODY25 conversion. Front camera and rig views are mirrored together. Select **Full view** for head-to-feet tracking. Tap that button to switch to **Half view** for head-to-waist framing. Half mode uses the shoulder line, retries partial detections with extra image padding and ignores the legs.

When tracking starts, tap **Record**, then **Stop**. Recording stops automatically after 60 seconds or on leaving the camera. The latest take replaces the previous one in app-private storage. Only joint coordinates and timestamps are recorded. Use **Export MP4** to save the selected character at 640 × 640, 15 fps in H.264. Keep the app open while it renders. The output is silent and excludes camera footage. The live path uses the pose detector without SMPL fitting. The export frame rate is independent of detector throughput. A take recorded in Half view has no leg tracking.

## Use it

1. Open **MediumNocap Studio**. Tap **Run demo** to try the complete landmarks workflow without finding any files. The demo is a short animated still photo, not a motion-capture performance.
2. For your own capture, tap **Import MP4**, choose a local video, and tap **Process offline**. Use a well-lit H.264 MP4 with one person and their whole body in view. This version processes the first 20 seconds and samples at up to 12 FPS. First launch extracts the bundled CPU runtime. Allow several GB of free storage.
3. In **Preview**, choose **Skeleton**, **Mallow**, **Sky Pilot** or **Elf**. Tap **Play**, drag the timeline, or drag horizontally on the preview to rotate. The three character views use the bundled GLBs and Three.js in Android System WebView with WebGL. Switch back to Skeleton if WebGL is unavailable. **Export motion ZIP** saves the result into the location you choose.
4. To export BVH or fitted SMPL parameters, choose **Add SMPL model** first, then select your trusted official licensed `SMPL_NEUTRAL.pkl` and process the video. Never open arbitrary pickle files. A licensed model is not included.

**Without a model:** the app tracks MediaPipe landmarks on CPU and exports hip-relative BODY25 positions and timestamps. These are not SMPL fits. When the detector's crop conflicts with the visible shoulder, head, and hand positions, Studio reruns pose inference on a rotated crop. If a crop fails outright, it can retry on the same frame using the last valid crop or a rotated image. Retries do not copy poses from other frames. Unobserved frames are identified and not filled with fake observations. Hidden or cropped limbs and depth can still be wrong.

**With a model:** the adapter passes the observations to the original `easymocap.pipeline.basic.smpl_from_keypoints3d` at `e6006fd3814d5f8ad45a7ce965beb9bcc90767f2`. The app previews fitted BODY25 joints and exports upstream SMPL JSON, BVH (centimeters, Y up), and the original observations. Predicted fitted joints are not labeled as directly observed.

This is not the desktop detector stack or a port of the whole toolbox. One camera does not give trustworthy global travel, floor position, or exact hidden geometry. The character preview maps BODY25 directions onto the three supplied rigs. Joints with missing endpoints retain their local rest rotations. Feet and hands follow their parent limbs. Live takes can be rendered as MP4. The ZIP contains motion data and does not contain the GLBs. Hands and face fitting, multi-person tracking, and an on-device camera-calibration workflow are not included. The original calibrated multi-camera path remains under **Advanced tools** for an annotated dataset ZIP and licensed SMPL model.

## Build and verify

On Linux with Node.js 20+, npm, JDK 17, Android SDK 34 + Build Tools 34.0.0, `uv`, `ffmpeg`, `curl`, `git`, and `dpkg-deb`:
```sh
bash android-upstream/prepare.sh runtime-build
bash android-upstream/build_apk.sh runtime-build/guest.tar.gz MediumNocap-Studio-x86_64-debug.apk x86_64
bash android-upstream/test_emulator.sh MediumNocap-Studio-x86_64-debug.apk evidence
```

Prepare the ARM64 runtime on a Linux aarch64 host; assemble using the `arm64-v8a` option. GitHub Actions assembles both. The x86_64 emulator run turns on airplane mode, drives the app's batch process, imports an MP4 with the Android file picker, checks inverted torso orientation using an upside-down copy of the public demo, loads all three character rigs, exercises playback and rotation, plays a skeleton preview, saves the ZIP through the Android picker, and calls the upstream fitting path with artificial model arrays. It does not validate motion quality with licensed weights or ARM64 phone performance. Debug APKs are signed with temporary keys unless a local `MOCAP_DEBUG_KEYSTORE` is supplied.

## Sources and licenses

- Original [EasyMocap](https://github.com/zju3dv/EasyMocap) license is included in the bundled runtime; review its project registration terms for organizational use. This APK is a personal evaluation build. SMPL weights have their own terms.
- The [OpenCV Zoo](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models) MediaPipe detector and pose ONNX models are pinned by commit and checksum, with their Apache licenses in the runtime.
- Demo attribution: NASA photograph of Eileen Collins ([scikit-image astronaut sample](https://scikit-image.org/docs/0.25.x/api/skimage.data.html#skimage.data.astronaut)); no affiliation or endorsement. Animation is created at build time from the photo.
- Android userspace uses [Termux PRoot source](https://github.com/termux/proot/tree/v5.1.107.105), [Termux PRoot recipe](https://github.com/termux/termux-packages/tree/master/packages/proot), [libandroid-shmem recipe](https://github.com/termux/termux-packages/tree/master/packages/libandroid-shmem), and [talloc](https://www.samba.org/ftp/talloc/). The APK build script documents its ELF dependency-name adjustment. Linux/Python dependencies retain their respective licenses.


## Viewer regression

Run `bash build_viewer.sh /tmp/preview` then `python tests/preview_browser.py /tmp/preview path/to/preview.json` with Playwright and Chromium installed. Use `CHROMIUM` for a custom executable. The test loads both characters, checks a missing detection, renders the supplied track and switches back to the first character. Use the 120-frame gymnastics capture for the frame comparisons. Build-time npm dependencies are locked. The viewer bundles Three.js r160 (MIT license included in APK assets) and reads only local assets. The source MP4 stays outside the repository.

## Mallow regression tests

The CC0 [ActionForge walk](https://actionforge.app/assets/animation-library/animations/walk_loop.glb) by Quaternius is sampled as hip-relative BODY25 test data in tests/walk.json. Rebuild with `node tests/actionforge.mjs walk_loop.glb > tests/walk.json` after installing the viewer dependencies. The same script accepts [idle](https://actionforge.app/assets/animation-library/animations/idle_loop.glb). The fixture is used only by tests. Run `python tests/mallow_browser.py /tmp/preview tests/walk.json` with Playwright, NumPy and OpenCV. The emulator drives the real camera separately from exporting the seeded take because its synthetic camera has no human. The upstream test uses synthetic SMPL arrays and checks finite output and BVH length, not physical accuracy.

### Studio 0.6.1

Live capture and imported videos share a timestamped pose filter. The animation view holds briefly missing joints relative to their parents and blends rotations. Live recordings preserve the filtered joints. Existing takes are filtered when exported. The imported source, raw observations and SMPL fit stay unchanged. On sustained tracking loss the live character holds the last pose until a person returns. Check the tracking indicator before recording.

To save a character video, stop recording and choose **Export MP4**, or import a clip, select a character and choose **Export character MP4**. On Android 10 and later, look in **Movies/MediumNocap**. The encoder closes the staged video, checks its track, counts samples and decodes a frame. Studio verifies the bytes copied to a pending MediaStore entry before publication. If MediaStore is unavailable or on older phones, choose a save location after rendering. Keep Studio open until it confirms the save. The last live take stays available for re-export until a new take replaces it.
