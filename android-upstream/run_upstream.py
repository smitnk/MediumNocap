"""Android entry points. Computation is from the pinned EasyMocap checkout."""
import argparse
import inspect
import json
import os
from pathlib import Path
import runpy
import sys
import tempfile

REVISION = "e6006fd3814d5f8ad45a7ce965beb9bcc90767f2"


def verify(output, source):
    import numpy as np
    import torch
    from easymocap.mytools.reconstruction import simple_recon_person
    from easymocap.pyfitting.lbfgs import LBFGS

    for func in (simple_recon_person, LBFGS):
        if not Path(inspect.getfile(func)).resolve().is_relative_to(source):
            raise RuntimeError("Wrong EasyMocap module loaded")
    points = np.array([[0.25, 0.5, 4], [1.2, -0.25, 5], [0.1, 0.7, 3]])
    cameras = np.stack((np.eye(3, 4), np.eye(3, 4)))
    cameras[1, 0, 3] = -1
    xy = np.einsum("vij,kj->vki", cameras, np.c_[points, np.ones(3)])
    measurements = np.concatenate([xy[..., :2] / xy[..., 2:], np.ones_like(xy[..., 2:])], axis=-1)
    measurements[1, 2, 2] = 0
    reconstruction, _ = simple_recon_person(measurements, cameras)
    error = float(np.max(np.abs(reconstruction[:2, :3] - points[:2])))
    hidden = float(reconstruction[2, 3])

    target = torch.tensor([2.5, -0.75], dtype=torch.float64, device="cpu")
    estimate = torch.nn.Parameter(torch.tensor([0.5, 0.5], dtype=torch.float64))
    optim = LBFGS([estimate], max_iter=15, line_search_fn="strong_wolfe")

    def closure():
        optim.zero_grad()
        loss = (estimate - target).square().sum()
        loss.backward()
        return loss

    optim.step(closure)
    opt_error = float((estimate.detach() - target).abs().max())
    if not error < 1e-6 or hidden != 0 or not opt_error < 1e-6:
        raise RuntimeError(f"Upstream verification failed: {error}, {hidden}, {opt_error}")
    evidence = {"revision": REVISION, "max_error_m": error, "hidden_joint_confidence": hidden,
                "solver": simple_recon_person.__module__, "torch_device": estimate.device.type,
                "optimizer_error": opt_error, "platform": os.uname().machine,
                "python": sys.version.split()[0]}
    from fixture import build
    with tempfile.TemporaryDirectory(prefix="easymocap-test-") as tmp:
        job = Path(tmp)
        dataset, model = build(source, job)
        fit = job / "results"
        multiview(dataset, model, fit, source)
        frames = sorted((fit / "smpl").glob("*.json"))
        keypoints = sorted((fit / "keypoints3d").glob("*.json"))
        if len(frames) != 5 or len(keypoints) != 5:
            raise RuntimeError("Expected five triangulated and fitted upstream frames")
        for frame in frames:
            data = json.loads(frame.read_text())[0]
            for k, size in (("poses", 72), ("shapes", 10), ("Rh", 3), ("Th", 3)):
                param = np.asarray(data[k])
                if param.size != size or not np.all(np.isfinite(param)):
                    raise RuntimeError(f"Unexpected upstream output: {k}, {param.shape}")
        evidence["fitted_frames"] = len(frames)
        evidence["fixture"] = "synthetic two-view; no real SMPL weights"
    output.write_text(json.dumps(evidence, indent=2) + "\n")
    print(json.dumps(evidence), flush=True)


def multiview(dataset, model, output, source):
    import shutil
    # Only load a trusted official SMPL pickle; pickle is executable input.
    # A symlink lives in the private bundled source tree, never inside dataset input.
    model_dir = source / "data/smplx/smpl"
    model_dir.mkdir(parents=True, exist_ok=True)
    model_target = model_dir / "SMPL_NEUTRAL.pkl"
    if model_target.exists():
        raise FileExistsError("Refusing to replace a pre-existing upstream SMPL model")
    shutil.copyfile(model, model_target)
    script = source / "apps/demo/mv1p.py"
    sys.argv = [str(script), str(dataset), "--out", str(output), "--skel",
                "--body", "body25", "--model", "smpl", "--gender", "neutral"]
    # Python 3.11 compatibility for upstream SMPL assets containing chumpy objects.
    if not hasattr(inspect, "getargspec"):
        from collections import namedtuple
        arg_spec = namedtuple("ArgSpec", "args varargs keywords defaults")

        def getargspec(fn):
            args = inspect.getfullargspec(fn)
            return arg_spec(args.args, args.varargs, args.varkw, args.defaults)
        inspect.getargspec = getargspec
    try:
        runpy.run_path(str(script), run_name="__main__")
        if not any((output / "smpl").glob("*.json")):
            raise RuntimeError("EasyMocap returned no fitted SMPL frames")
    finally:
        model_target.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, required=True)
    sub = parser.add_subparsers(dest="mode", required=True)
    sub.add_parser("verify").add_argument("output", type=Path)
    fit = sub.add_parser("multiview")
    for key in ("dataset", "model", "output"):
        fit.add_argument(key, type=Path)
    video = sub.add_parser("video")
    video.add_argument("video", type=Path)
    video.add_argument("output", type=Path)
    video.add_argument("assets", type=Path)
    video.add_argument("--model", type=Path)
    video.add_argument("--demo", action="store_true")
    verify_video = sub.add_parser("verify-video")
    verify_video.add_argument("assets", type=Path)
    verify_video.add_argument("output", type=Path)
    args = parser.parse_args()
    source = args.source.resolve(strict=True)
    for key in ("dataset", "model", "output", "video", "assets"):
        if getattr(args, key, None) is not None:
            setattr(args, key, getattr(args, key).absolute())
    sys.path.insert(0, str(source))
    os.chdir(source)
    os.environ.setdefault("OMP_NUM_THREADS", "2")
    os.environ.setdefault("OPENBLAS_NUM_THREADS", "2")
    os.environ["CUDA_VISIBLE_DEVICES"] = ""
    if args.mode == "verify":
        verify(args.output, source)
    elif args.mode == "multiview":
        multiview(args.dataset, args.model, args.output, source)
    elif args.mode == "video":
        from studio import process
        process(args.video, args.output, args.assets, source, args.model, args.demo)
    elif args.mode == "verify-video":
        from studio import verify_video
        verify_video(args.assets, args.output, source)


if __name__ == "__main__":
    main()
