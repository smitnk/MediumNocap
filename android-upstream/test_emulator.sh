#!/usr/bin/env bash
# Run against a booted Android 34+ x86_64 emulator, no root or network needed.
set -euo pipefail
pkg=com.smitnk.easymocap.upstream
apk=$(realpath "$1")
report=$(realpath -m "$2")
mkdir -p "$report"
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell settings get global airplane_mode_on | tr -d '\r' | grep -x 1
adb shell getprop ro.product.cpu.abi | tr -d '\r' | grep -x x86_64
adb install --no-incremental -r "$apk"
adb shell input keyevent 82
adb logcat -c
adb shell am start -W -n "$pkg/.MainActivity"
adb shell uiautomator dump /sdcard/easymocap.xml
adb pull /sdcard/easymocap.xml "$report/ui.xml"
read -r x y < <(python3 - "$report/ui.xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for e in ET.parse(sys.argv[1]).iter():
    if e.get("text", "").upper() == "VERIFY UPSTREAM RUNTIME":
        x0,y0,x1,y1=map(int,re.findall(r"\d+",e.attrib["bounds"]))
        print((x0+x1)//2,(y0+y1)//2)
        break
else:
    raise SystemExit("Verification button not found")
PY
)
adb shell input tap "$x" "$y"
for _ in $(seq 1 100); do
  adb logcat -d -s UpstreamEasyMocap:I >"$report/logcat.txt"
  if grep -q 'UPSTREAM_VERIFIED' "$report/logcat.txt"; then
    adb shell run-as "$pkg" cat files/work/evidence.json >"$report/evidence.json"
    python3 - "$report/evidence.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
assert d["revision"] == "e6006fd3814d5f8ad45a7ce965beb9bcc90767f2"
assert d["platform"] == "x86_64" and d["torch_device"] == "cpu"
assert d["solver"] == "easymocap.mytools.reconstruction"
assert d["max_error_m"] < 1e-6 and d["hidden_joint_confidence"] == 0
assert d["optimizer_error"] < 1e-6 and d["fitted_frames"] == 5
print(json.dumps(d, indent=2))
PY
    exit
  fi
  if grep -q 'Task failed' "$report/logcat.txt"; then break; fi
  sleep 4
done
cat "$report/logcat.txt"
exit 1
