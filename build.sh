#!/usr/bin/env bash
set -euo pipefail

PROJ="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"

# Pick highest available android.jar (prefer 36 or 37)
if [ -f "$SDK/platforms/android-36/android.jar" ]; then
  ANDROID_JAR="$SDK/platforms/android-36/android.jar"
else
  ANDROID_JAR="$(find "$SDK/platforms" -maxdepth 2 -name 'android.jar' 2>/dev/null | sort -V | tail -n 1 || true)"
fi
[ -f "${ANDROID_JAR:-}" ] || { echo "ERROR: android.jar not found under $SDK/platforms" >&2; exit 1; }

# Pick highest available build-tools dir containing lib/d8.jar (portable across Linux/Termux/macOS)
if [ -n "${ANDROID_BUILD_TOOLS:-}" ]; then
  BT="$ANDROID_BUILD_TOOLS"
else
  D8_PATH="$(find "$SDK/build-tools" -maxdepth 3 -name 'd8.jar' 2>/dev/null | sort -V | tail -n 1 || true)"
  BT="${D8_PATH:+$(dirname "$(dirname "$D8_PATH")")}"
fi
if [ -z "${BT:-}" ] || [ ! -f "$BT/lib/d8.jar" ]; then
  BT="$(ls -d "$SDK/build-tools"/* 2>/dev/null | sort -V | tail -n 1 || true)"
fi
[ -n "${BT:-}" ] && [ -f "$BT/lib/d8.jar" ] || { echo "ERROR: d8.jar not found under $SDK/build-tools" >&2; exit 1; }

# On Termux ARM64 prefer native $PREFIX/bin/aapt2; on Linux x86_64 CI use SDK build-tools aapt2
if command -v aapt2 >/dev/null 2>&1; then
  AAPT2="$(command -v aapt2)"
elif [ -x "$BT/aapt2" ]; then
  AAPT2="$BT/aapt2"
else
  echo "ERROR: aapt2 not found" >&2
  exit 1
fi

VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$PROJ/AndroidManifest.xml" | head -n 1 || true)"
VERSION_NAME="${VERSION_NAME:-dev}"

BUILD="$PROJ/build"
GEN="$BUILD/gen"
OBJ="$BUILD/obj"
DEX="$BUILD/dex"
RES_ZIP="$BUILD/res.zip"
UNALIGNED="$BUILD/ltpo165-unsigned.apk"
ALIGNED="$BUILD/ltpo165-aligned.apk"
OUT_APK="$BUILD/LTPO165-v${VERSION_NAME}.apk"

# Signing keystore lookup order (keeps local CLI agents & CI producing identically signed APKs):
#   1. Explicit env var LTPO165_KEYSTORE
#   2. Persistent local keystore ~/.ltpo165/ltpo165.keystore
#   3. Project-local debug.keystore (auto-generated if absent)
if [ -n "${LTPO165_KEYSTORE:-}" ]; then
  KEYSTORE="$LTPO165_KEYSTORE"
elif [ -f "$HOME/.ltpo165/ltpo165.keystore" ]; then
  KEYSTORE="$HOME/.ltpo165/ltpo165.keystore"
else
  KEYSTORE="$PROJ/debug.keystore"
fi
KS_PASS="${LTPO165_KEYSTORE_PASS:-android}"
KEY_PASS="${LTPO165_KEY_PASS:-$KS_PASS}"
KEY_ALIAS="${LTPO165_KEY_ALIAS:-ltpo165}"

rm -rf "$BUILD"
mkdir -p "$GEN" "$OBJ" "$DEX"

echo "[1/5] Compiling resources with aapt2 ($AAPT2)..."
"$AAPT2" compile --dir "$PROJ/res" -o "$RES_ZIP"
"$AAPT2" link \
  -I "$ANDROID_JAR" \
  --manifest "$PROJ/AndroidManifest.xml" \
  --java "$GEN" \
  -o "$UNALIGNED" \
  "$RES_ZIP"

D8_MODE="--release"
if [ "${1:-}" = "--debug" ]; then
  D8_MODE="--debug"
fi

echo "[2/5] Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "$PROJ/src" "$GEN" -name '*.java')
javac --release 11 -Xlint:all,-deprecation,-serial,-overrides -cp "$ANDROID_JAR" -d "$OBJ" "${JAVA_FILES[@]}"

echo "[3/5] Running D8 ($D8_MODE)..."
mapfile -t CLASS_FILES < <(find "$OBJ" -name '*.class')
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  "$D8_MODE" \
  --min-api 29 \
  --lib "$ANDROID_JAR" \
  --output "$DEX" \
  "${CLASS_FILES[@]}"

shopt -s nullglob
DEX_FILES=("$DEX"/classes*.dex)
shopt -u nullglob
[ "${#DEX_FILES[@]}" -gt 0 ] || { echo "ERROR: no classes*.dex found in $DEX" >&2; exit 1; }

echo "[4/5] Packaging & 4-byte aligning APK (${#DEX_FILES[@]} dex)..."
python3 - "$UNALIGNED" "$ALIGNED" "${DEX_FILES[@]}" << 'PY'
import os, sys, zipfile

src_apk, dst_apk, dex_paths = sys.argv[1], sys.argv[2], sys.argv[3:]

def dex_sort_key(path):
    name = os.path.basename(path)
    return (0 if name == "classes.dex" else 1, len(name), name)

def write_aligned(zout, zinfo, data, align=4):
    if zinfo.compress_type == zipfile.ZIP_STORED and align > 1:
        zinfo.extra = b""
        cur = zout.fp.tell()
        hdr_len = 30 + len(zinfo.filename.encode("utf-8"))
        rem = (cur + hdr_len) % align
        if rem != 0:
            zinfo.extra = b"\x00" * (align - rem)
    zout.writestr(zinfo, data)

with zipfile.ZipFile(src_apk, "r") as zin, zipfile.ZipFile(dst_apk, "w") as zout:
    for item in zin.infolist():
        data = zin.read(item.filename)
        zi = zipfile.ZipInfo(item.filename, date_time=item.date_time)
        if item.filename == "resources.arsc":
            zi.compress_type = zipfile.ZIP_STORED
            write_aligned(zout, zi, data, align=4)
        else:
            zi.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(zi, data)
    for dex_path in sorted(dex_paths, key=dex_sort_key):
        with open(dex_path, "rb") as f:
            dex_data = f.read()
        zi = zipfile.ZipInfo(os.path.basename(dex_path))
        zi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(zi, dex_data)
PY

echo "[5/5] Signing APK with $KEYSTORE (alias=$KEY_ALIAS)..."
export KS_PASS KEY_PASS
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass:env KS_PASS -keypass:env KEY_PASS \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=LTPO165,OU=Dev,O=Local,L=Phone,ST=NA,C=IN" >/dev/null 2>&1
fi
java -jar "$BT/lib/apksigner.jar" sign \
  --ks "$KEYSTORE" \
  --ks-pass env:KS_PASS \
  --key-pass env:KEY_PASS \
  --ks-key-alias "$KEY_ALIAS" \
  --out "$OUT_APK" \
  "$ALIGNED"

java -jar "$BT/lib/apksigner.jar" verify --verbose "$OUT_APK" | grep -E "Verifies|Verified using"
ls -lh "$OUT_APK"
