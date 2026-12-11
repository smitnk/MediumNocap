# Run upstream EasyMocap on Android

The previous media capture app is retained as a separate mode. The Upstream EasyMocap screen runs pinned upstream Python via CPython, CPU PyTorch and OpenCV in an app-private Linux userspace, with no runtime network or server. Do not silently fall back to the old Kotlin optimizer.

1. Add a CLI acceptance case for the pinned upstream calibrated multi-view triangulator with known 3D points. Require exact 3D reconstruction, visibility handling, and verified upstream symbol provenance.
2. Vendor the upstream sources reproducibly at build time. Route calibrated dataset ZIP plus user-supplied licensed SMPL model into original `apps/demo/mv1p.py`. Preserve input layout and export original output files.
3. Prepare a dual-architecture runtime from a Linux build host and supply the Android PRoot executable and loader through native library packaging. Add an app UI that imports inputs through Android's file picker and exports the result through it.
4. Verify the APK from the Android entry point in an x86_64 emulator, with offline checks and an actual upstream computation. Treat calibrated footage, licensed model and ARM64 phone performance separately from emulator evidence.
