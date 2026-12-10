# SDD Ledger — plan: docs/superpowers/plans/2026-12-08-easymocap-android-plan.md

- Architecture: Native Android Kotlin + Jetpack Compose + OpenGL ES 3.0 + MediaPipe faithful port of zju3dv/EasyMocap + 2D/3D Stick Figure feature.
- Factory loop: 20 worker subagents in 4 parallel waves of 5 tasks each, with per-wave Gradle build + JUnit verification gates.
- Status: Initializing baseline Gradle scaffold and warming dependency cache.
