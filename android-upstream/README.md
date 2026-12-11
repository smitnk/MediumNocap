# Upstream EasyMocap for Android (preview)

This APK calls the original [EasyMocap](https://github.com/zju3dv/EasyMocap) `apps/demo/mv1p.py` at commit `e6006fd3814d5f8ad45a7ce965beb9bcc90767f2`. It uses the original camera loading, triangulation, shape fitting, staged pose fitting, and JSON output. The Android launcher wraps an embedded CPython / CPU PyTorch / OpenCV runtime using Android PRoot. It never calls the separate Kotlin fitter or an Internet service. It installs alongside MediumNocap.

## Supported workflow
1. Use an EasyMocap calibrated, synchronized, annotated multi-camera dataset with at least two views of one person. ZIP the `images/<camera>/*.jpg`, `annots/<camera>/*.json`, `intri.yml`, and `extri.yml` together. Use BODY25 and the same frame names across all views.
2. Select that ZIP and your official licensed `SMPL_NEUTRAL.pkl`. Load only trusted licensed pickles: Python pickle can execute code. No licensed body-model weights are included.
3. Run the multi-camera pipeline and save the ZIP. This contains upstream `keypoints3d/`, `smpl/`, and `exp.yml`.

The renderer, camera calibration UI, live mobile detector-to-upstream bridge, single-video upstream detector, multi-person mode, hands/face, mirror pipeline and GPU/NeuralBody modes are not ported in this preview. Keypoint annotations must already exist. Expect a large APK and allow several GB of free space; this includes a real CPU PyTorch install.

## Build and verify
On a Linux host with JDK 17, Android SDK Platform 34 and Build Tools 34.0.0, `uv`, `curl`, `git`, and `dpkg-deb`:
```sh
bash android-upstream/prepare.sh runtime-build
bash android-upstream/build_apk.sh runtime-build/guest.tar.gz UpstreamEasyMocap-x86_64-debug.apk x86_64
bash android-upstream/test_emulator.sh UpstreamEasyMocap-x86_64-debug.apk evidence
```
Build the runtime on a matching Linux aarch64 host for an `arm64-v8a` phone APK. APK assembly can run on Linux x86_64 with the resulting aarch64 tarball and the `arm64-v8a` argument. A successful build does not prove device execution.

**Verify upstream runtime** runs the pinned upstream triangulator and L-BFGS, then runs the original two-view reconstruction and fitting script on a five-frame artificial dataset with generated model arrays. The test does not assert performance or real-person fit quality. `test_emulator.sh` installs the APK, disables network, drives the UI and collects the evidence JSON and logcat. It fails if the expected fitted frames or numeric outputs are absent.

## Source notices
EasyMocap's included license is the upstream Project Registration License at that commit. Keep the notice and review its registration terms before using this build as part of an organization or distributing it. This preview is intended for personal evaluation. The SMPL model has separate terms.

The launcher uses [Termux PRoot 5.1.107.105 source](https://github.com/termux/proot/tree/v5.1.107.105), [Termux build recipe](https://github.com/termux/termux-packages/tree/master/packages/proot), [libandroid-shmem source recipe](https://github.com/termux/termux-packages/tree/master/packages/libandroid-shmem) and [talloc source](https://www.samba.org/ftp/talloc/). The APK build script documents its ELF dependency-name adjustment. Linux libraries and Python packages are open-source dependencies; their respective licenses apply.
