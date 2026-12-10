# Offline port implementation status

The source is based on the supplied Android project. The data-driven SMPL implementation and synthetic numerical fixture reference EasyMocap revision `e6006fd3814d5f8ad45a7ce965beb9bcc90767f2`.

| Area | Implementation |
| --- | --- |
| Capture | Offline MediaPipe Lite inference on rear camera frames and sampled local videos. Camera viewport, crop, and rotation share the preview coordinate system. Pose misses remain empty. |
| Body model | Validated local dense NPZ import and atomic replacement. Native Kotlin computes model geometry and joint transforms with the imported arrays. |
| Fitting | Body-only 3D fitting with track-wide shape, staged global and local optimization, and no runtime procedural body substitute. |
| Rendering | Captured 3D skeleton, fitted SMPL mesh, and a separately labeled approximate custom-character preview. |
| Export | Timestamped PNG/JSON session, H.264 MP4 on supported encoders, and fixed-rate BVH for a complete fitted track. |
| Scope still open | Genuine-weight validation on Android hardware, encoder and camera device testing, direct SMPL pickle import, and original multi-view, hand/face, or YAML-driven desktop pipelines. |

The JVM tests exercise malformed model input, forward geometry against pinned upstream calculations, fitting, missed detections, motion I/O, and captured MediaPipe landmark fixtures. Fixture arrays are generated test inputs. They do not establish real-person fit quality. A physical Android device and licensed dense SMPL archive were unavailable in the workspace.

The Android Gradle wrapper build passed all 102 JVM tests and assembled a signed ARM64 debug APK using SDK 34. The build can be reproduced with `./gradlew :app:testDebugUnitTest :app:assembleDebug`.
