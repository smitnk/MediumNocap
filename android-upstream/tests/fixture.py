"""Build a deterministic two-camera fixture with artificial model arrays only."""
from pathlib import Path
import json
import pickle
import sys

import cv2
import numpy as np
import torch


def build(source, job):
    sys.path.insert(0, str(source))
    from easymocap.mytools.camera_utils import write_intri, write_extri
    from easymocap.smplmodel.body_model import SMPLlayer

    root = job / "two-camera"
    root.mkdir(parents=True)
    reg = source / "data/smplx/J_regressor_body25.npy"
    _, count = np.load(reg).shape
    rng = np.random.default_rng(312)
    parents = [-1, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 9, 9, 12, 13, 14, 16, 17, 18, 19, 20, 21]
    weights = np.zeros((count, 24), np.float32)
    weights[np.arange(count), np.arange(count) % 24] = 1
    fields = {
        "v_template": rng.normal(0, 0.28, (count, 3)).astype(np.float32),
        "shapedirs": rng.normal(0, 0.015, (count, 3, 10)).astype(np.float32),
        "posedirs": np.zeros((count, 3, 207), np.float32),
        "J_regressor": np.eye(24, count, dtype=np.float32),
        "weights": weights,
        "f": np.array([[0, 1, 2]], np.int64),
        "kintree_table": np.array([parents, list(range(24))], np.int64),
    }
    model = job / "synthetic.pkl"
    with model.open("wb") as file:
        pickle.dump(fields, file)
    layer = SMPLlayer(str(model), device=torch.device("cpu"), regressor_path=str(reg))
    params = layer.init_params(nFrames=5)
    params["Th"][:, 2] = 4
    params["Th"][:, 0] = np.linspace(0.04, 0.08, 5)
    xyz = layer(**params, return_verts=False, return_tensor=False)[:, :25]
    K = np.array([[1000.0, 0, 480], [0, 1000, 360], [0, 0, 1]])
    cams = {}
    for camera, shift in (("0", 0), ("1", -0.9)):
        images = root / "images" / camera
        annots = root / "annots" / camera
        images.mkdir(parents=True)
        annots.mkdir(parents=True)
        T = np.array([[shift], [0.0], [0.0]])
        cams[camera] = {"K": K, "dist": np.zeros((1, 5)), "R": np.eye(3),
                        "Rvec": np.zeros((3, 1)), "T": T}
        for i, points in enumerate(xyz):
            projected = (points + T.T) @ K.T
            coords = projected[:, :2] / projected[:, 2:]
            conf = np.ones((25, 1))
            cv2.imwrite(str(images / f"{i:06d}.jpg"), np.zeros((720, 960, 3), np.uint8))
            (annots / f"{i:06d}.json").write_text(json.dumps([{
                "id": 0, "keypoints": np.concatenate((coords, conf), axis=1).tolist(),
                "bbox": [100, 40, 800, 680, 1]
            }]))
    write_intri(str(root / "intri.yml"), cams)
    write_extri(str(root / "extri.yml"), cams)
    return root, model


if __name__ == "__main__":
    print(build(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()))
