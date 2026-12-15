#!/usr/bin/env bash
set -euo pipefail
out=$(realpath -m "$1")
mkdir -p "$out"
bash build_viewer.sh "$out/viewer"
cp ../app/src/main/assets/pose_landmarker_lite.task "$out/"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
fetch() {
  curl -fLsS --retry 3 "$1" -o "$2"
  printf '%s  %s\n' "$3" "$2" | sha256sum -c
}
printf '%s  %s\n' 59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a "$out/pose_landmarker_lite.task" | sha256sum -c
fetch 'https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/1/pose_landmarker_full.task' "$out/pose_landmarker_full.task" 5134a3aad27a58b93da0088d431f366da362b44e3ccfbe3462b3827a839011b1
fetch 'https://raw.githubusercontent.com/scikit-image/scikit-image/v0.25.2/skimage/data/astronaut.png' "$temp/astronaut.png" 88431cd9653ccd539741b555fb0a46b61558b301d4110412b5bc28b5e3ea6cb5
ffmpeg -nostdin -hide_banner -loglevel error -y -loop 1 -i "$temp/astronaut.png" \
  -vf 'scale=480:480,rotate=0.12*sin(t*3):fillcolor=black,fps=12,format=yuv420p' \
  -an -t 2 -c:v libx264 -movflags +faststart "$out/demo.mp4"
printf '%s\n' 'Demo: animated still photo, not performance footage.' \
  'NASA photograph of Eileen Collins via scikit-image astronaut sample.' \
  'No affiliation with or endorsement by NASA. Source: https://flic.kr/p/r9qvLn' >"$out/DEMO-CREDIT.txt"
