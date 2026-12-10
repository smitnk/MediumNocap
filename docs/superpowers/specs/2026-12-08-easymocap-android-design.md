# EasyMocap Android Port + Stick Figure Design Spec

**Date:** 2026-12-08  
**Source Repo:** `zju3dv/EasyMocap` (v0.2.1, commit `e6006fd3814d5f8ad45a7ce965beb9bcc90767f2`)  
**Target Package:** `com.smitnk.easymocap` (Android API 26–34, `arm64-v8a` / `x86_64`)

## 1. Intent & Goals
Faithfully port `zju3dv/EasyMocap` as-is to Android — preserving its exact YAML-driven configuration system, skeleton topologies (`CONFIG`), camera calibration & mirror geometry, DLT/iterative triangulation, multi-view affinity matching, SMPL/LBS kinematic body model, multi-stage optimization losses, `emc` pipeline runner, `SkelModel` 3D skeleton mesh builder, I/O formats, and TCP streaming socket — and add **one requested feature**: a dedicated **Stick Figure** 2D & 3D renderer and exporter integrated natively into EasyMocap's visualization and capture pipeline.

## 2. Global Constraints
- Package name: `com.smitnk.easymocap`
- Kotlin 1.9.24, JDK 17, Android Gradle Plugin 8.4.2, Compile/Target SDK 34, Min SDK 26.
- Zero external Python runtime dependency on device; all EasyMocap algorithms ported faithfully to Kotlin/JVM + Android MediaPipe + Android MediaCodec/MediaMuxer + OpenGL ES 3.0.
- Original EasyMocap YAML configs (`config/`) and mesh assets (`sphere_vertices_20.txt`, `sphere_faces_20.txt`, `cylinder_vertices_20.txt`, `cylinder_faces_20.txt`) bundled verbatim under `app/src/main/assets/easymocap/`.
- Every core module must have JUnit 4 unit tests passing with `./gradlew testDebugUnitTest`.
- Final APK must assemble cleanly with `./gradlew assembleDebug` and include `.github/workflows/android-build.yml` for GitHub Actions CI.

## 3. Architecture (20 Modular Components / 20 Factory Workers)
- **Wave 1 (Foundations):** `core.math`, `core.config`, `core.dataset`, `core.camera`, `core.triangulation`
- **Wave 2 (Mocap Engine):** `core.matching`, `core.smpl`, `core.fitting`, `core.pipeline`, `core.estimator`
- **Wave 3 (Visualization, Stick Figure & I/O):** `core.visualize` (`SkelModel`), `core.stickfigure` (NEW Stick Figure 2D/3D engine), `render` (OpenGL ES 3.0), `core.io` (Video/JSON/OBJ/BVH/MP4), `core.socket`
- **Wave 4 (Android App & CI):** `ui.state`, `ui.screens` (Home/EMC Pipeline, Live Capture + Stick Figure, 3D Viewer + Calibration), `MainActivity` + Integration Tests + GitHub Actions CI.
