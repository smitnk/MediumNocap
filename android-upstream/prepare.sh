#!/usr/bin/env bash
# Fetch only at build time. No runtime network access is needed.
set -euo pipefail
out=$(realpath -m "$1")
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"
export UV_PYTHON_INSTALL_DIR="$out/python"
export UV_CACHE_DIR="$out/uv-cache"
revision=e6006fd3814d5f8ad45a7ce965beb9bcc90767f2
if [[ ! -d "$out/source/.git" ]]; then
  git init "$out/source"
  git -C "$out/source" fetch --depth=1 https://github.com/zju3dv/EasyMocap.git "$revision"
  git -C "$out/source" checkout --detach FETCH_HEAD
fi
test "$(git -C "$out/source" rev-parse HEAD)" = "$revision"
uv python install 3.11.18
uv venv --python 3.11.18 "$out/venv"
py="$out/venv/bin/python"
uv pip install --python "$py" --index-url https://download.pytorch.org/whl/cpu 'torch==2.7.1'
uv pip install --python "$py" \
  'numpy==1.23.5' 'scipy==1.11.4' 'opencv-python-headless==4.10.0.84' \
  'yacs==0.1.8' 'tqdm==4.67.1' 'termcolor==2.5.0' 'tabulate==0.9.0' \
  'joblib==1.4.2' 'pillow==11.2.1' 'ipdb==0.13.13' 'pyyaml==6.0.2' pip setuptools wheel
uv pip install --python "$py" --no-build-isolation 'chumpy==0.70'
"$here/prepare_studio_assets.sh" "$out/studio-assets"
STUDIO_ASSETS="$out/studio-assets" PYTHONPATH="$here/tests" OMP_NUM_THREADS=2 OPENBLAS_NUM_THREADS=2 EASYMOCAP_SOURCE="$out/source" "$py" -m unittest discover -s "$here/tests" -v
"$here/pack_runtime.sh" "$out/source" "$out/venv" "$out/guest.tar.gz" "$out/studio-assets"
