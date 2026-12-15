# MediumNocap MP

Use [the MediaPipe Studio project](android-upstream/README.md) on this branch. Its APK comes from **MediumNocap Google MediaPipe** in Actions. The separate root Kotlin project and the rest of this page describe the legacy app.

MediumNocap is an offline Android port of EasyMocap’s 24-joint SMPL body model, with single-person capture from the phone’s rear camera or a local video. The app runs pose detection, body fitting, rendering, and export on the phone. It requests camera permission for live capture and has no internet permission.

## Capture motion

1. Install the debug APK on an ARM64 Android device running Android 8.0 or later with OpenGL ES 3.
2. Import a local video on the home tab, or open **Live Capture**, enable the camera, and tap **Record Stick Motion**. Stopping recording opens the viewer.
3. Review the 3D skeleton or export from the viewer. MediaPipe 3D observations are hip-relative and Y-up. Camera motion, global travel, and floor position are outside the scope of the monocular capture. Frames without a detection remain empty.
4. For a body mesh and animation parameters, import a licensed dense SMPL model on the home tab and choose **Fit Captured Motion**. The app validates and copies the model to its private storage for future sessions. The last valid model remains available after a rejected import.

The packaged MediaPipe Pose Landmarker Lite model provides camera and video inference without downloading weights at runtime. **Synthetic Demo** is an explicit preview with generated walking motion. It works without a camera and is labeled as synthetic in the viewer and exports.

## SMPL model file

Body fitting requires a licensed, standard 24-joint SMPL model in a dense NumPy archive (`.npz`). Keep the file available locally when importing. The archive must contain these arrays with standard SMPL joint ordering, in meters.

| Array | Shape |
| --- | --- |
| `v_template` | `[V, 3]` |
| `shapedirs` | `[V, 3, B]` or `[3V, B]`. The first 10 coefficients are used. |
| `posedirs` | `[V, 3, 207]`, `[3V, 207]`, or `[207, 3V]` |
| `J_regressor` | Dense `[24, V]` |
| `weights` | `[V, 24]` |
| `f` | Zero-based triangle indices `[F, 3]` |
| `kintree_table` | Parent and joint ID rows `[2, 24]` |

Import accepts plain numeric float32 or float64 model arrays with integer faces and hierarchy. The upstream Python pickle, sparse object arrays, SMPL-H, and SMPL-X are unsupported. If you only have licensed Python pickle assets, those would need to be prepared as dense arrays before import. The Android app itself requires no conversion environment after you have the dense archive. Licensed SMPL weights are excluded from the APK and repository. The NPZ in the test resources contains artificial arrays for numerical verification.

## Exports

- The ZIP carries EasyMocap-style keypoint and SMPL JSON, stick-figure PNGs, and a `session.json` manifest with timestamps and detection gaps.
- A fitted track with a single body shape and a pose in every frame also includes `motion.bvh`. BVH uses a uniform time grid and the imported model’s joint offsets. The timestamped JSON is available for irregular capture and gaps.
- The H.264 MP4 uses the capture or video sampling timestamps. Video import samples up to 240 images across the clip using Android’s decoder. For short clips the target is 15 samples per second.
- On Android 10 and later, exports save to **Download/EasyMocap** and **Movies/EasyMocap** when MediaStore is available. On earlier versions or when MediaStore fails, they save in the app’s own external files directory. If the device encoder fails, the ZIP can still be saved.

A GLB or OBJ can preview already-fitted motion with approximate skinning. It has no effect on the imported model, fit, or exported SMPL data.

## Port scope

The SMPL forward pass ports shape blending, joint regression, pose blending, hierarchical transforms, and linear blend skinning from the pinned EasyMocap source. The Android body fitter uses a shared limb-length shape objective, global alignment, and per-frame 3D pose optimization using finite differences and L-BFGS. Its input landmarks, optimization schedule, and output can differ from the desktop pipeline.

Bundled configurations and camera rigs are references. The phone workflow supports single-view, single-person capture. The original calibrated multi-camera and mirror capture workflows, desktop pose networks, SMPL-H/X, hands and face fitting, and arbitrary YAML pipelines remain outside this port.

## Build

Use JDK 17 and Android SDK Platform 34 with Build Tools 34.0.0.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. See [implementation status](docs/IMPLEMENTATION_STATUS.md) and [third-party notices](THIRD_PARTY_NOTICES.md).
