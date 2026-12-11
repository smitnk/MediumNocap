#!/usr/bin/env bash
# Linux x86_64 build hosts produce x86_64; Linux aarch64 builds arm64-v8a.
# Arguments: pinned upstream checkout, prepared Python 3.11 virtualenv, output tar.gz, packaged Studio assets.
set -euo pipefail
source_dir=$(realpath "$1")
venv=$(realpath "$2")
archive=$(realpath -m "$3")
assets=$(realpath "$4")
here=$(cd "$(dirname "$0")" && pwd)
revision=e6006fd3814d5f8ad45a7ce965beb9bcc90767f2
test "$(git -C "$source_dir" rev-parse HEAD)" = "$revision"
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
mkdir -p "$root"/{dev,proc,sys,tmp,work,opt/python,opt/easymocap,etc,bin}
pybase=$("$venv/bin/python" -c 'import sys; print(sys.base_prefix)')
site=$("$venv/bin/python" -c 'import sysconfig; print(sysconfig.get_path("purelib"))')
cp -a "$pybase"/{bin,lib} "$root/opt/python/"
cp -a "$site"/. "$root/opt/python/lib/python3.11/site-packages/"
find "$root/opt/python" -type d -name __pycache__ -prune -exec rm -rf {} +
# Collect host glibc / system libs. Wheel-private libraries are copied above.
while IFS= read -r -d '' f; do
  while IFS= read -r dependency; do
    case "$dependency" in
      "$root/"*|"$venv/"*|"$pybase/"*) continue ;;
    esac
    mkdir -p "$root$(dirname "$dependency")"
    cp -L -- "$dependency" "$root$dependency"
  done < <(ldd "$f" 2>/dev/null | awk '/=> \/|^[[:space:]]*\/.*ld-linux/{for(i=1;i<=NF;i++)if($i ~ /^\//){print $i;break}}')
done < <(find "$root/opt/python" -type f \( -name '*.so' -o -name '*.so.*' -o -name python3.11 \) -print0)
git -C "$source_dir" archive "$revision" LICENSE easymocap myeasymocap apps config data | tar -x -C "$root/opt/easymocap"
cp "$here/run_upstream.py" "$here/studio.py" "$here/tests/fixture.py" "$root/opt/"
mkdir -p "$root/opt/studio-assets"
cp "$assets"/*.onnx "$assets"/*.py "$assets/demo.mp4" "$assets"/LICENSE-* "$assets/DEMO-CREDIT.txt" "$root/opt/studio-assets/"

printf 'root:x:0:0:root:/tmp:/bin/sh\n' >"$root/etc/passwd"
printf 'root:x:0:\n' >"$root/etc/group"
mkdir -p "$(dirname "$archive")"
tar -C "$root" -cf - . | gzip -1 >"$archive"
