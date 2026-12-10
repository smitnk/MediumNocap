# Offline EasyMocap Android Implementation Plan

> For agentic workers: use superpowers:subagent-driven-development; user explicitly requested lower-cost delegated workers.

**Goal:** Replace synthetic capture and procedural SMPL substitutes with real offline inference and data-driven SMPL calculations, then build and validate an Android APK.
**Architecture:** Kotlin/Android UI and MediaPipe detector already present. Port upstream SMPL shape/pose blending, joint regression and LBS to Kotlin, load genuine user-provided body-model arrays locally, retain upstream-compatible data formats. No server or Termux dependency. Unsupported original pipelines must be stated rather than simulated.
**Tech Stack:** Kotlin 1.9.24, AGP 8.4.2, SDK 34, JDK 17, MediaPipe Tasks.
**Spec:** User decision 2026-12-10: actual EasyMocap port, fully offline Android; existing 2026-12-08 spec is target, not evidence of completion.

## Global Constraints
- Fully offline processing; no PC or server required to run.
- No synthetic output or procedural substitute in real capture/fitting.
- Real SMPL assets are not included in the supplied ZIP; never invent model weights or claim parity without evidence.
- Preserve camera/video import, skeleton visualization, export; keep experimental paths clearly marked.
- Work on feat/offline-easymocap-port; do not merge into main.

## Review Focus
Missing or malformed models must show a recoverable error. Capture misses must remain misses. Rotation and dimensions must agree between image and overlay. Export timing must preserve source time. Model imports and inference must not race or leak resources.

### Task 1: Real body-model runtime
- [ ] Inspect upstream body_model.py/lbs.py and current SMPL API.
- [ ] Implement validated local dense NPZ loading and exact shape blending, pose blending, joint regression, hierarchy, skinning, Rh/Th semantics in core/smpl.
- [ ] Replace procedural fitting path with required loaded model. Keep custom-character visualization explicitly separate where feasible.
- [ ] Test known transforms, nonzero shape/pose, invalid arrays and upstream numerical fixtures.

### Task 2: Capture and integration
- [ ] Remove automatic fake capture and silent fallback; preserve demo only as explicitly labeled demo if retained.
- [ ] Import/persist authentic model with Android document picker; show model readiness and block model-dependent fitting when absent.
- [ ] Fix live rotation, overlay dimensions, recording provenance and missed detections; protect model lifetime.
- [ ] Connect fitted model to renderer/export and test guard behavior.

### Task 3: Build, evidence and delivery
- [ ] Add Gradle wrapper and reproducible CI; run JVM tests and assemble debug APK.
- [ ] Preserve upstream licensing/provenance; document supported versus unported pipelines and model installation.
- [ ] Independent code review, fix important findings, repeat affected checks.
- [ ] Push reviewed branch and provide build artifact where available; report any unavailable device verification accurately.

## Rulings
User has twice requested implementation and selected fidelity/offline scope; proceed without another generic approval round. Missing genuine model weights block actual model-based capture verification, not implementation of the loader and runtime. Do not call this complete EasyMocap parity while unsupported modules remain.
