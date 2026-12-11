#!/usr/bin/env bash
# Build-time fetch only. Models and sample are bundled in both APK architectures.
set -euo pipefail
out=$(realpath -m "$1")
mkdir -p "$out"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
rev=48b10fa505aeb51fbd127fc60a5c660040e823b7
zoo=https://raw.githubusercontent.com/opencv/opencv_zoo/$rev/models
weights=https://media.githubusercontent.com/media/opencv/opencv_zoo/$rev/models
person=person_detection_mediapipe
pose=pose_estimation_mediapipe
fetch() {
  curl -fLsS --retry 3 "$1" -o "$2"
  if [[ $# == 3 ]]; then printf '%s  %s\n' "$3" "$2" | sha256sum -c; fi
}
fetch "$zoo/$person/mp_persondet.py" "$out/mp_persondet.py" e530a8ebc3c218376d5dd1c13aa8ed39a850fac4dbcd6928144746b33477b9c7
fetch "$zoo/$pose/mp_pose.py" "$out/mp_pose.py" 7e1953d1fb848c64fd3b44277e615e273e7fb2f325f7633eb9c1e32948d45e67
fetch "$weights/$person/${person}_2023mar.onnx" "$out/${person}_2023mar.onnx" 47fd5599d6fa17608f03e0eb0ae230baa6e597d7e8a2c8199fe00abea55a701f
fetch "$weights/$pose/${pose}_2023mar.onnx" "$out/${pose}_2023mar.onnx" 9d89c599319a18fb7d2e28451a883476164543182bafca5f09eb2cf767ed2f3f
fetch "$zoo/$person/LICENSE" "$out/LICENSE-person"
fetch "$zoo/$pose/LICENSE" "$out/LICENSE-pose"
fetch 'https://raw.githubusercontent.com/scikit-image/scikit-image/v0.25.2/skimage/data/astronaut.png' "$temp/astronaut.png" 88431cd9653ccd539741b555fb0a46b61558b301d4110412b5bc28b5e3ea6cb5
ffmpeg -nostdin -hide_banner -loglevel error -y -loop 1 -i "$temp/astronaut.png" \
  -vf 'scale=480:480,rotate=0.12*sin(t*3):fillcolor=black,fps=12,format=yuv420p' \
  -an -t 2 -c:v libx264 -movflags +faststart "$out/demo.mp4"
printf '%s\n' 'Demo: animated still photo, not performance footage.' \
  'NASA photograph of Eileen Collins via scikit-image astronaut sample.' \
  'No affiliation with or endorsement by NASA. Source: https://flic.kr/p/r9qvLn' >"$out/DEMO-CREDIT.txt"
