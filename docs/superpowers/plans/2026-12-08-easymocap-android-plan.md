# EasyMocap Android Port + Stick Figure — 20-Worker Factory Implementation Plan

> **For agentic workers:** Executed via Superpowers Subagent-Driven Development (20 worker subagents across 4 parallel waves of 5 workers + per-wave verification gates).

**Goal:** Faithfully port `zju3dv/EasyMocap` to Android (`com.smitnk.easymocap`) with an integrated 2D/3D Stick Figure renderer & exporter, passing unit tests and building a verified debug APK.

**Spec:** `docs/superpowers/specs/2026-12-08-easymocap-android-design.md`

## Wave 1 — Core Math, Config, Topologies, Cameras & Triangulation (Workers 1–5)
- [ ] **Task 1 (Worker 1):** `core/math/` — `MatrixOps.kt`, `Rodrigues.kt`, `SvdSolver.kt` + `MathOpsTest.kt`
- [ ] **Task 2 (Worker 2):** `core/config/` — `EasyMocapConfig.kt`, `ConfigLoader.kt` + `ConfigLoaderTest.kt`
- [ ] **Task 3 (Worker 3):** `core/dataset/` — `SkeletonConfig.kt`, `KeypointTypes.kt` + `SkeletonConfigTest.kt`
- [ ] **Task 4 (Worker 4):** `core/camera/` — `CameraParams.kt`, `CameraUtils.kt` + `CameraUtilsTest.kt`
- [ ] **Task 5 (Worker 5):** `core/triangulation/` — `Triangulator.kt`, `IterativeTriangulator.kt` + `TriangulatorTest.kt`

## Wave 2 — Multi-View Matching, SMPL LBS, Fitting Optimizer, Pipeline & Estimator (Workers 6–10)
- [ ] **Task 6 (Worker 6):** `core/matching/` — `AffinityMatrix.kt`, `MultiViewMatcher.kt` + `MultiViewMatcherTest.kt`
- [ ] **Task 7 (Worker 7):** `core/smpl/` — `BodyParams.kt`, `LbsKinematics.kt`, `SmplBodyModel.kt` + `SmplBodyModelTest.kt`
- [ ] **Task 8 (Worker 8):** `core/fitting/` — `LossFactory.kt`, `SmplOptimizer.kt` + `SmplOptimizerTest.kt`
- [ ] **Task 9 (Worker 9):** `core/pipeline/` — `BaseStage.kt`, `MocapPipeline.kt`, `DemoRunners.kt` + `MocapPipelineTest.kt`
- [ ] **Task 10 (Worker 10):** `core/estimator/` — `PoseEstimator.kt`, `MediaPipePoseWrapper.kt` + `PoseEstimatorTest.kt`

## Wave 3 — SkelModel, Stick Figure Engine (NEW), OpenGL ES 3D, Video/IO & Socket (Workers 11–15)
- [ ] **Task 11 (Worker 11):** `core/visualize/` — `SkelModel.kt`, `MeshGeometry.kt` + `SkelModelTest.kt`
- [ ] **Task 12 (Worker 12):** `core/stickfigure/` — `StickFigureStyle.kt`, `StickFigureRenderer2D.kt`, `StickFigureBuilder3D.kt` + `StickFigureTest.kt`
- [ ] **Task 13 (Worker 13):** `render/` — `OrbitCamera.kt`, `ShaderProgram.kt`, `GlViewportRenderer.kt` + `OrbitCameraTest.kt`
- [ ] **Task 14 (Worker 14):** `core/io/` — `MocapFileWriter.kt`, `VideoFrameExtractor.kt`, `VideoStickFigureExporter.kt` + `MocapFileWriterTest.kt`
- [ ] **Task 15 (Worker 15):** `core/socket/` — `MocapSocketProtocol.kt`, `MocapSocketClient.kt`, `MocapSocketServer.kt` + `MocapSocketTest.kt`

## Wave 4 — Android Compose UI, ViewModel, Navigation & Integration Verification (Workers 16–20)
- [ ] **Task 16 (Worker 16):** `ui/state/` — `MocapUiState.kt`, `MocapViewModel.kt` + `MocapViewModelTest.kt`
- [ ] **Task 17 (Worker 17):** `ui/screens/` — `HomePipelineScreen.kt`, `ConfigInspectorDialog.kt`
- [ ] **Task 18 (Worker 18):** `ui/screens/` — `LiveCaptureScreen.kt`, `StickFigureControlsSheet.kt`
- [ ] **Task 19 (Worker 19):** `ui/screens/` — `Viewer3DScreen.kt`, `CalibrationScreen.kt`
- [ ] **Task 20 (Worker 20):** `ui/theme/Theme.kt`, `EasyMocapApp.kt`, `MainActivity.kt`, `AppIntegrationTest.kt`
