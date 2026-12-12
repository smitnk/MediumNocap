#!/usr/bin/env bash
set -euo pipefail
out=$(realpath -m "$1")
cd "$(dirname "$0")/viewer"
mkdir -p "$out"
npm ci --ignore-scripts --no-audit --no-fund
node_modules/.bin/esbuild viewer.js --bundle --minify --target=chrome80 --outfile="$out/viewer.js"
cp index.html models/*.glb "$out/"
cp node_modules/three/LICENSE "$out/three-license.txt"
