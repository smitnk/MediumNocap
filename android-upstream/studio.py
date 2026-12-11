"""Offline MP4 adapter. Pose observations come from MediaPipe; fitting stays upstream."""
from pathlib import Path
import inspect
import json
import math
import sys
import tempfile
from types import SimpleNamespace

import cv2
import numpy as np

MAX_SECONDS = 20
MAX_FPS = 12
MODEL_REV = "48b10fa505aeb51fbd127fc60a5c660040e823b7"
ENGINE = "easymocap.pipeline.basic.smpl_from_keypoints3d"
SMPL_NAMES = ("Pelvis", "LeftHip", "RightHip", "Spine1", "LeftKnee", "RightKnee", "Spine2",
              "LeftAnkle", "RightAnkle", "Spine3", "LeftFoot", "RightFoot", "Neck",
              "LeftCollar", "RightCollar", "Head", "LeftShoulder", "RightShoulder",
              "LeftElbow", "RightElbow", "LeftWrist", "RightWrist", "LeftHand", "RightHand")
# OpenPose BODY25. Mediapipe has no independent little toe.
BODY25_MAP = (0, (11, 12), 12, 14, 16, 11, 13, 15, (23, 24),
              24, 26, 28, 23, 25, 27, 5, 2, 8, 7, 31, None, 29, 32, None, 30)


def progress(message):
    print("STUDIO_PROGRESS " + message, flush=True)


def save_json(path, data):
    path.write_text(json.dumps(data, allow_nan=False, separators=(",", ":")) + "\n", encoding="utf-8")


def body25(world, screen):
    xyz = np.asarray(world[:33], dtype=np.float64) * [1, -1, -1]
    xyz -= (xyz[23] + xyz[24]) / 2
    conf = np.min(screen[:33, 3:5], axis=1)
    points = np.zeros((25, 4), dtype=np.float64)
    for index, source in enumerate(BODY25_MAP):
        if source is not None:
            ids = np.atleast_1d(source)
            score = float(np.min(conf[ids]))
            if score >= .30:
                points[index] = [*np.mean(xyz[ids], axis=0), score]
    if not np.isfinite(points).all():
        raise ValueError("Pose model returned non-finite data")
    return points


def infer_pose(pose, frame, roi):
    # Zoo preprocessing mutates a view of the input ROI. Keep reusable ROIs immutable.
    anchor = np.asarray(roi)
    if not np.isfinite(anchor).all() or np.linalg.norm(anchor[4:6] - anchor[6:8]) < 8:
        return None
    result = pose.infer(frame, anchor.copy())
    if result is not None:
        points = body25(result[2], result[1])
        if np.count_nonzero(points[:15, 3]) >= 5:
            return result
    return None


def recover_inversion(pose, frame, roi, baseline):
    # If an inverted performer is truncated at the image edge, the detector can
    # treat their hands as feet. Retry with a rotated crop anchored on the upper body.
    q = baseline[1]
    if np.min(q[[0, 11, 12, 15, 16, 23, 24], 4]) < .5:
        return None
    shoulder = q[[11, 12], :2].mean(axis=0)
    hands = q[[15, 16], :2].mean(axis=0)
    hips = q[[23, 24], :2].mean(axis=0)
    width = np.linalg.norm(q[11, :2] - q[12, :2])
    reach = np.linalg.norm(hands - shoulder)
    if width < 12 or reach < .9 * width:
        return None
    axis = (hands - shoulder) / reach
    if (axis[1] < .6 or ((q[0, :2] - shoulder) @ axis) < .09 * width
            or ((hips - shoulder) @ axis) < -.12 * width):
        return None
    best = None
    for shift, zoom in ((.9, 1.35), (1.25, 1.35), (1.6, 1.15), (.9, 1.15)):
        alternate = roi.copy()
        center = shoulder - axis * width * shift
        alternate[4:8] = np.r_[center, center + axis * (reach + shift * width) * zoom]
        candidate = infer_pose(pose, frame, alternate)
        if candidate is None:
            continue
        pts = candidate[1]
        new_shoulders = pts[[11, 12], :2].mean(axis=0)
        new_hips = pts[[23, 24], :2].mean(axis=0)
        new_hands = pts[[15, 16], :2].mean(axis=0)
        core = np.min(pts[[11, 12, 23, 24], 3:5])
        if ((new_shoulders - new_hips) @ axis < .45 * width or core < .45
                or candidate[2][[11, 12], 1].mean() - candidate[2][[23, 24], 1].mean() < .14):
            continue
        error = (np.linalg.norm(new_shoulders - shoulder)
                 + .7 * np.linalg.norm(new_hands - hands)
                 + np.linalg.norm(pts[0, :2] - q[0, :2])) / width
        if error > 1.0:
            continue
        score = error - .15 * core
        if best is None or score < best[0]:
            best = (score, candidate, alternate)
    return None if best is None else best[1:]


def detect_frame(detector, pose, frame, last_roi):
    rows = detector.infer(frame)
    roi = rows[0] if len(rows) else None
    result = infer_pose(pose, frame, roi) if roi is not None else None
    if result is None and last_roi is not None:
        result = infer_pose(pose, frame, last_roi)
        if result is not None:
            roi = last_roi
    if result is None:
        # Try a rotated image when the person detector did not give a usable crop.
        # Reverse the transformation for screen coordinates, world XY and the ROI.
        rotated = cv2.rotate(frame, cv2.ROTATE_180)
        rows = detector.infer(rotated)
        if len(rows):
            result = infer_pose(pose, rotated, rows[0])
            if result is not None:
                h, w = frame.shape[:2]
                result[1][:, :2] = [w - 1, h - 1] - result[1][:, :2]
                result[2][:, :2] *= -1
                roi = rows[0].copy()
                roi[4:8] = np.tile([w - 1, h - 1], 2) - roi[4:8]
    if result is not None:
        recovered = recover_inversion(pose, frame, roi, result)
        if recovered is not None:
            result, roi = recovered
    return result, roi


def track_video(video, assets):
    sys.path.insert(0, str(assets))
    from mp_persondet import MPPersonDet
    from mp_pose import MPPose

    cv2.setNumThreads(2)
    detector = MPPersonDet(str(assets / "person_detection_mediapipe_2023mar.onnx"), scoreThreshold=.4)
    pose = MPPose(str(assets / "pose_estimation_mediapipe_2023mar.onnx"), confThreshold=.45)
    stream = cv2.VideoCapture(str(video))
    if not stream.isOpened():
        raise ValueError("Could not open this MP4. Try an H.264 video.")
    data = []
    times = []
    last_roi = None
    try:
        fps = float(stream.get(cv2.CAP_PROP_FPS))
        if not math.isfinite(fps) or not 1 <= fps <= 240:
            raise ValueError("The MP4 has an unsupported frame rate")
        # Uniform input selection avoids changing the motion speed in playback/BVH.
        step = max(1, math.ceil(fps / MAX_FPS))
        output_fps = fps / step
        frame_count = max(0, int(stream.get(cv2.CAP_PROP_FRAME_COUNT)))
        if max(stream.get(cv2.CAP_PROP_FRAME_WIDTH),stream.get(cv2.CAP_PROP_FRAME_HEIGHT)) > 7680:
            raise ValueError("Video is too large to decode safely; use a 1080p clip")
        reached_end = False
        end = min(round(MAX_SECONDS * fps), frame_count) if frame_count else round(MAX_SECONDS * fps)
        for index in range(end):
            if not stream.grab():
                reached_end = True
                break
            if index % step:
                continue
            ok, frame = stream.retrieve()
            pts = None
            if ok and frame is not None:
                h, w = frame.shape[:2]
                if max(w, h) > 640:
                    scale = 640 / max(w, h)
                    frame = cv2.resize(frame, (round(w * scale), round(h * scale)), interpolation=cv2.INTER_AREA)
                result, roi = detect_frame(detector, pose, frame, last_roi)
                if result is not None:
                    pts = body25(result[2], result[1])
                    last_roi = roi
                else:
                    last_roi = None
            data.append(pts)
            times.append(round(1000 * index / fps))
            if len(times) == 1 or len(times) % 12 == 0:
                progress(f"Tracking pose · {len(times)} sampled frames")
    finally:
        stream.release()
    if not any(p is not None for p in data):
        raise ValueError("No clear person found. Use a bright clip with one person visible.")
    return data, times, output_fps, bool(frame_count > end or (not frame_count and not reached_end))


def upstream_fit(model, data, source):
    import torch
    from easymocap.dataset import CONFIG
    from easymocap.pipeline import smpl_from_keypoints3d
    from easymocap.smplmodel.body_model import SMPLlayer

    if smpl_from_keypoints3d.__module__ + "." + smpl_from_keypoints3d.__name__ != ENGINE or not Path(inspect.getfile(smpl_from_keypoints3d)).resolve().is_relative_to(source):
        raise RuntimeError("Not running the pinned upstream EasyMocap fitter")
    if not hasattr(inspect, "getargspec"):
        from collections import namedtuple
        spec = namedtuple("ArgSpec", "args varargs keywords defaults")

        def getargspec(fn):
            a = inspect.getfullargspec(fn)
            return spec(a.args, a.varargs, a.varkw, a.defaults)
        inspect.getargspec = getargspec
    if sum(p is not None for p in data) < 3:
        raise ValueError("SMPL fit needs at least three detected frames")
    observations = np.stack([p if p is not None else np.zeros((25, 4)) for p in data]).astype(np.float32)
    torch.set_num_threads(2)
    layer = SMPLlayer(str(model), device=torch.device("cpu"),
                      regressor_path=str(source / "data/smplx/J_regressor_body25.npy"))
    params = smpl_from_keypoints3d(layer, observations, CONFIG["body25"],
                                  SimpleNamespace(model="smpl", verbose=False, robust3d=False, opts={}))
    if any(not np.isfinite(params[name]).all() for name in ("poses", "Rh", "Th", "shapes")):
        raise ValueError("Upstream fit did not converge on this clip")
    with torch.no_grad():
        fitted = layer(**params, return_verts=False, return_tensor=False)
        shaped = layer.v_template + torch.einsum("s,vcs->vc", torch.tensor(params["shapes"][0], dtype=torch.float32),
                                                 layer.shapedirs)
        rest = (layer.J_regressor @ shaped).cpu().numpy()
    if not np.isfinite(fitted).all():
        raise ValueError("Upstream fit produced invalid joints")
    return layer, params, fitted, rest


def write_bvh(path, layer, params, rest, fps):
    # SMPL axis-angle poses give local rotations; Rh/Th are the additional upstream world transform.
    from scipy.spatial.transform import Rotation

    parents = layer.parents.detach().cpu().numpy()
    children = {k: np.where(parents == k)[0].tolist() for k in range(24)}
    lines, order = ["HIERARCHY"], []
    offsets = rest.copy()
    offsets[0] = 0
    offsets[1:] -= rest[parents[1:]]
    # BVH convention: centimeters, Y up, Z/X/Y intrinsic channel rotation.
    def joint(i, depth):
        indent = "  " * depth
        order.append(i)
        lines.append(f"{indent}{'ROOT' if i == 0 else 'JOINT'} {SMPL_NAMES[i]}")
        lines.append(indent + "{")
        lines.append(indent + "  OFFSET " + " ".join(f"{v*100:.6f}" for v in offsets[i]))
        lines.append(indent + ("  CHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation"
                               if i == 0 else "  CHANNELS 3 Zrotation Xrotation Yrotation"))
        for c in children[i]:
            joint(c, depth + 1)
        if not children[i]:
            # The terminal marker is display-only; it has no animation channel.
            end = offsets[i] * .25
            lines.extend([indent + "  End Site", indent + "  {",
                          indent + "    OFFSET " + " ".join(f"{v*100:.6f}" for v in end), indent + "  }"])
        lines.append(indent + "}")
    joint(0, 0)
    num = len(params["poses"])
    lines.extend(["MOTION", f"Frames: {num}", f"Frame Time: {1/fps:.8f}"])
    local = Rotation.from_rotvec(params["poses"].reshape(-1, 3)).as_matrix().reshape(num, 24, 3, 3)
    world = Rotation.from_rotvec(params["Rh"])
    local[:, 0] = world.as_matrix() @ local[:, 0]
    translation = (world.apply(np.broadcast_to(rest[0], (num, 3))) + params["Th"]) * 100
    euler = Rotation.from_matrix(local[:, order].reshape(-1, 3, 3)).as_euler("ZXY", degrees=True).reshape(num, 24, 3)
    for i in range(num):
        row = np.r_[translation[i], euler[i].ravel()]
        lines.append(" ".join(f"{v:.6f}" for v in row))
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return num


def process(video, output, assets, source, model=None, demo=False):
    output.mkdir(parents=True, exist_ok=True)
    data, times, fps, truncated = track_video(video, assets)
    detected = sum(p is not None for p in data)
    raw_dir = output / "keypoints3d"
    raw_dir.mkdir()
    for i, points in enumerate(data):
        if points is not None:
            save_json(raw_dir / f"{i:06}.json", [{"id": 0, "keypoints3d": points.tolist()}])
    fits = None
    bvh = 0
    if model is not None:
        from easymocap.mytools.file_utils import write_smpl
        from easymocap.smplmodel import select_nf
        progress("Fitting the body with original EasyMocap")
        layer, params, fits, rest = upstream_fit(model, data, source)
        (output / "smpl").mkdir()
        for i in range(len(data)):
            write_smpl(str(output / "smpl" / f"{i:06}.json"), [{"id": 0, **select_nf(params, i)}])
        bvh = write_bvh(output / "motion.bvh", layer, params, rest, fps)
    frames = []
    for i, pts in enumerate(data):
        if fits is not None:
            # Fitted joints have inferred positions. The observed flag still identifies data gaps.
            preview = np.c_[fits[i], np.ones(25)].tolist()
        else:
            preview = pts.tolist() if pts is not None else None
        frames.append({"ms": times[i], "observed": pts is not None, "joints": preview})
    evidence = {
        "mode": "smpl" if model is not None else "landmarks", "demo": demo,
        "fps": fps, "detectedFrames": detected, "totalFrames": len(frames), "limitedTo20Seconds": truncated,
        "fit_function": ENGINE if model is not None else None, "fitted_frames": len(data) if model is not None else 0,
        "bvh_frames": bvh, "track_source": "MediaPipe via OpenCV Zoo " + MODEL_REV,
        "coordinate_system": "Y up, hip-relative; no global travel from one camera",
    }
    save_json(output / "session.json", {**evidence, "frameTimesMs": times})
    save_json(output / "preview.json", {**evidence, "frames": frames})
    print(json.dumps(evidence), flush=True)
    return evidence


def verify_video(assets, output, source):
    from fixture import build
    with tempfile.TemporaryDirectory(prefix="video-fixture-") as directory:
        root = Path(directory)
        _, model = build(source, root / "fixture")
        result = process(assets / "demo.mp4", root / "outputs", assets, source, model, demo=True)
        if result["fitted_frames"] < 5 or result["bvh_frames"] != result["fitted_frames"]:
            raise RuntimeError("Incomplete video fitting")
        if not list((root / "outputs/smpl").glob("*.json")):
            raise RuntimeError("No upstream SMPL files")
        bvh = (root / "outputs/motion.bvh").read_text().split("MOTION\n")[1].splitlines()
        if len(bvh) - 2 != result["bvh_frames"] or len(bvh[2].split()) != 75:
            raise RuntimeError("BVH channels do not match the motion data")
        save_json(output, {**result, "fixture_model": "synthetic model arrays, not real SMPL weights"})
