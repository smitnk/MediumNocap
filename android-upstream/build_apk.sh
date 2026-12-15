#!/usr/bin/env bash
# Generates a debug-only APK for the same ABI as the prepared Linux userspace.
set -euo pipefail
guest=$(realpath "$1")
out=$(realpath -m "$2")
cd "$(dirname "$0")"
abi="$3"
case "$abi" in
  x86_64) termux_abi=x86_64;;
  arm64-v8a) termux_abi=aarch64;;
  *) echo "unsupported ABI: $abi" >&2; exit 2;;
esac
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}
bt="$sdk/build-tools/34.0.0"
jar="$sdk/platforms/android-34/android.jar"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work"/{native,classes,apk/assets,apk/lib/"$abi"} "$(dirname "$out")"
base=https://packages.termux.dev/apt/termux-main
curl -fLsS --retry 2 "$base/dists/stable/main/binary-$termux_abi/Packages.gz" | gzip -dc >"$work/index"
fetch() {
  local path="$1" sha
  sha=$(awk -v p="$path" 'BEGIN{RS="";FS="\n"} {f=0;s="";for(i=1;i<=NF;i++){if($i=="Filename: "p)f=1;if($i~/^SHA256:/)s=substr($i,9)}if(f){print s;exit}}' "$work/index")
  test "${#sha}" -eq 64
  curl -fLsS --retry 2 "$base/$path" -o "$work/package.deb"
  printf '%s  %s\n' "$sha" "$work/package.deb" | sha256sum -c
  dpkg-deb -x "$work/package.deb" "$work/native"
}
fetch "pool/main/p/proot/proot_5.1.107.105_$termux_abi.deb"
fetch "pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_$termux_abi.deb"
fetch "pool/main/libt/libtalloc/libtalloc_2.5.0_$termux_abi.deb"
usr="$work/native/data/data/com.termux/files/usr"
jni="$work/apk/lib/$abi"
cp "$usr/libexec/proot/loader" "$jni/libmocap_loader.so"
cp -L "$usr/lib/libtalloc.so.2" "$jni/libtalloc.so"
cp "$usr/lib/libandroid-shmem.so" "$jni/libandroid-shmem.so"
python3 - "$usr/bin/proot" "$jni/libmocap_proot.so" <<'PY'
# Android APK extraction recognizes lib*.so filenames, not *.so.2.
# Replace the ELF dependency string with a shorter string, preserving offsets.
from pathlib import Path
import sys
src, dst = map(Path, sys.argv[1:])
data = src.read_bytes()
old = b"libtalloc.so.2\0"
assert data.count(old) == 1
dst.write_bytes(data.replace(old, b"libtalloc.so\0\0\0"))
PY
readelf -d "$jni/libmocap_proot.so" | grep -F '[libtalloc.so]'
"$bt/aapt2" compile --dir android/res -o "$work/icons.zip"
"$bt/aapt2" link -o "$work/base.apk" --manifest android/AndroidManifest.xml -I "$jar" "$work/icons.zip"
javac --release 8 -classpath "$jar" -d "$work/classes" android/*.java
# Java 8 source compatibility; app targets Android API 34.
(cd "$work/classes"; jar cf "$work/classes.jar" .)
"$bt/d8" --lib "$jar" --min-api 26 --output "$work/apk" "$work/classes.jar"
cp "$guest" "$work/apk/assets/guest.tar.gz"
cp live.py "$work/apk/assets/live.py"
bash build_viewer.sh "$work/apk/assets/viewer"
(cd "$work/apk"; zip -q -0 -r "$work/base.apk" classes.dex assets lib)
"$bt/zipalign" -f -p 4 "$work/base.apk" "$work/aligned.apk"
key=${MOCAP_DEBUG_KEYSTORE:-"$work/debug.keystore"}
if [[ ! -f "$key" ]]; then
  keytool -genkeypair -keystore "$key" -storepass android -keypass android \
    -alias androiddebugkey -dname 'CN=EasyMocap local testing' -keyalg RSA \
    -keysize 2048 -validity 3650 >/dev/null
fi
"$bt/apksigner" sign --ks "$key" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$out" "$work/aligned.apk"
"$bt/apksigner" verify --verbose "$out"
