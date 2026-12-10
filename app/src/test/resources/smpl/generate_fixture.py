"""Generate synthetic SMPL arrays and reference results with upstream EasyMocap.

Usage: python generate_fixture.py /path/to/EasyMocap
Requires NumPy and CPU PyTorch. The fixture does not contain licensed SMPL assets.
Upstream commit: e6006fd3814d5f8ad45a7ce965beb9bcc90767f2
"""

import argparse
import importlib
import json
from pathlib import Path
import pickle
import subprocess
import sys
from tempfile import TemporaryDirectory
from types import ModuleType

import numpy as np
import torch

REVISION = "e6006fd3814d5f8ad45a7ce965beb9bcc90767f2"
PARENTS = np.array(
    [-1, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 9, 9, 12, 13, 14, 16, 17, 18, 19, 20, 21],
    dtype=np.int64,
)


def module_path(checkout):
    revision = subprocess.check_output(["git", "-C", str(checkout), "rev-parse", "HEAD"], text=True).strip()
    if revision != REVISION:
        raise RuntimeError(f"Expected EasyMocap checkout {REVISION}, got {revision}")
    package = ModuleType("smpl_fixture_upstream")
    package.__path__ = [str(checkout / "easymocap" / "smplmodel")]
    sys.modules[package.__name__] = package
    return package.__name__


def model_arrays():
    vertex_count = 9
    coordinates = np.arange(vertex_count * 3, dtype=np.float64)
    template = (0.35 * np.sin(0.67 * coordinates) + 0.013 * coordinates).reshape(vertex_count, 3)
    shapedirs = 0.02 * np.sin(0.29 * np.arange(vertex_count * 3 * 12)).reshape(vertex_count, 3, 12)
    posedirs = 0.015 * np.cos(0.33 * np.arange(vertex_count * 3 * 207)).reshape(vertex_count, 3, 207)
    joint_regressor = np.zeros((24, vertex_count))
    for joint, row in enumerate(joint_regressor):
        row[joint % vertex_count] = 0.65
        row[(joint * 2 + 1) % vertex_count] += 0.35
    weights = np.zeros((vertex_count, 24), dtype=np.float32)
    for vertex, row in enumerate(weights):
        indices = (np.arange(6) * 4 + vertex) % 24
        row[indices] = np.arange(1, 7) / 21
    return {
        "v_template": template.astype("<f8"),
        "shapedirs": np.asfortranarray(shapedirs, dtype="<f8"),
        "posedirs": posedirs.astype(">f4"),
        "J_regressor": np.asfortranarray(joint_regressor, dtype="<f4"),
        "weights": weights,
        "f": np.array([[0, 1, 2], [2, 3, 4], [4, 5, 6], [6, 7, 8]], dtype=">i4"),
        "kintree_table": np.vstack((PARENTS, np.arange(24))).astype("<u4"),
    }


def reference(model, lbs, arrays):
    poses = np.array([[0.43, -0.28, 0.19] + [0.2 * np.sin(i * 0.41) for i in range(69)]], dtype=np.float32)
    shapes = np.array([[0.2, -0.8, 0.4, 1.1, -0.15, 0.3, 0.5, -0.75, 0.2, 0.95]], dtype=np.float32)
    rh = np.array([[-0.31, 0.87, -0.40]], dtype=np.float32)
    th = np.array([[1.25, -0.73, 2.40]], dtype=np.float32)
    inputs = {"poses": poses, "shapes": shapes, "Rh": rh, "Th": th}
    with torch.no_grad():
        vertices = model(**inputs, return_tensor=False)[0]
        joints = model(**inputs, return_verts=False, return_tensor=False)[0]
        # Upstream LBS exposes model-space rest-relative matrices. Add back the rest
        # joints and apply Rh/Th to recover world-space joint frames for the Kotlin API.
        rest_vertices = model.v_template + lbs.blend_shapes(torch.from_numpy(shapes), model.shapedirs)
        rest_joints = lbs.vertices2joints(model.J_regressor, rest_vertices)
        matrices = lbs.batch_rodrigues(torch.from_numpy(poses).reshape(-1, 3)).reshape(1, 24, 3, 3)
        _, skinning = lbs.batch_rigid_transform(matrices, rest_joints, model.parents)
        chain = skinning[0].clone()
        chain[:, :3, 3] += (chain[:, :3, :3] @ rest_joints[0, :, :, None]).squeeze(-1)
        world = lbs.transform_mat(lbs.batch_rodrigues(torch.from_numpy(rh)), torch.from_numpy(th)[..., None])
        transforms = (world @ chain).numpy()
        neutral_joints = model(np.zeros_like(poses), np.zeros_like(shapes), return_verts=False, return_tensor=False)[0]
    return {
        "poses": poses.tolist()[0],
        "shapes": shapes.tolist()[0],
        "rh": rh.tolist()[0],
        "th": th.tolist()[0],
        "vertices": vertices.reshape(-1).tolist(),
        "joints": joints.tolist(),
        "transforms": transforms.reshape(-1, 16).tolist(),
        "neutral_joints": neutral_joints.tolist(),
        "faces": arrays["f"].reshape(-1).tolist(),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path)
    args = parser.parse_args()
    package = module_path(args.checkout)
    body_model = importlib.import_module(package + ".body_model")
    lbs = importlib.import_module(package + ".lbs")
    arrays = model_arrays()
    with TemporaryDirectory() as directory:
        path = Path(directory) / "synthetic_smpl.pkl"
        with path.open("wb") as stream:
            pickle.dump(arrays, stream)
        model = body_model.SMPLlayer(path, use_joints=False, device="cpu")
        result = reference(model, lbs, arrays)
    output = Path(__file__).parent
    np.savez_compressed(output / "synthetic_smpl.npz", **arrays)
    (output / "easymocap_reference.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
