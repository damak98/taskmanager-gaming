#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"

if [ -f "$DIR/local.env" ]; then
  # shellcheck disable=SC1091
  source "$DIR/local.env"
fi

if [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  for candidate in "${ANDROID_HOME:-}" "$HOME/.local/share/apk-maker/sdk" "$HOME/android-sdk"; do
    if [ -n "$candidate" ] && [ -d "$candidate/platforms" ]; then
      ANDROID_SDK_ROOT="$candidate"
      break
    fi
  done
fi

if [ -z "${ANDROID_SDK_ROOT:-}" ] || [ ! -d "$ANDROID_SDK_ROOT" ]; then
  echo "Error: ANDROID_SDK_ROOT not found. Set ANDROID_SDK_ROOT or ANDROID_HOME." >&2
  exit 1
fi

if [ -z "${BUILD_TOOLS:-}" ]; then
  BUILD_TOOLS="$(find "$ANDROID_SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1)"
fi

if [ -z "${BUILD_TOOLS:-}" ] || [ ! -x "$BUILD_TOOLS/aapt2" ]; then
  echo "Error: Android build-tools not found under $ANDROID_SDK_ROOT/build-tools." >&2
  exit 1
fi

ANDROID_JAR="${ANDROID_JAR:-$ANDROID_SDK_ROOT/platforms/android-36/android.jar}"
if [ ! -f "$ANDROID_JAR" ]; then
  ANDROID_JAR="$(find "$ANDROID_SDK_ROOT/platforms" -name android.jar 2>/dev/null | sort -V | tail -n 1)"
fi

if [ -z "$ANDROID_JAR" ] || [ ! -f "$ANDROID_JAR" ]; then
  echo "Error: android.jar not found under $ANDROID_SDK_ROOT/platforms." >&2
  exit 1
fi

KEYSTORE="${KEYSTORE:-$DIR/taskman.keystore}"
KEY_ALIAS="${KEY_ALIAS:-taskman}"
if [ ! -f "$KEYSTORE" ] || [ -z "${KEYSTORE_PASS:-}" ] || [ -z "${KEY_PASS:-}" ]; then
  echo "Error: Missing signing config. Create local.env or export KEYSTORE, KEY_ALIAS, KEYSTORE_PASS, and KEY_PASS." >&2
  exit 1
fi

rm -rf build
mkdir -p build/gen build/classes build/dex

"$BUILD_TOOLS/aapt2" compile --dir res -o build/res.zip
"$BUILD_TOOLS/aapt2" link \
  -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --java build/gen \
  -R build/res.zip \
  --auto-add-overlay \
  --min-sdk-version 26 \
  --target-sdk-version 36 \
  --version-code 7 \
  --version-name 2.1.1

mapfile -t JAVA_FILES < <(find build/gen src -name '*.java' | sort)
javac -source 11 -target 11 -encoding UTF-8 -cp "$ANDROID_JAR" -d build/classes "${JAVA_FILES[@]}"

mapfile -t CLASS_FILES < <(find build/classes -name '*.class' | sort)
"$BUILD_TOOLS/d8" --min-api 26 --lib "$ANDROID_JAR" --output build/dex "${CLASS_FILES[@]}"

python3 - <<'PY'
import zipfile
with zipfile.ZipFile("build/unsigned.apk", "a", compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write("build/dex/classes.dex", "classes.dex")
PY

"$BUILD_TOOLS/zipalign" -f 4 build/unsigned.apk build/aligned.apk
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KEYSTORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out build/taskman.apk \
  build/aligned.apk

"$BUILD_TOOLS/apksigner" verify --verbose build/taskman.apk
ls -lh build/taskman.apk
