#!/usr/bin/env bash
# Run against a booted Android 34+ x86_64 emulator, no network needed.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
apk=$(realpath "$1")
report=$(realpath -m "$2")
mkdir -p "$report"
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell settings get global airplane_mode_on | tr -d '\r' | grep -x 1 | tee "$report/airplane-mode.txt"
adb shell getprop ro.product.cpu.abi | tr -d '\r' | grep -x x86_64
adb install --no-incremental -r "$apk"
adb shell input keyevent 82
adb logcat -c
python3 "$here/tests/android_studio_e2e.py" "$report"
