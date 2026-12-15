#!/usr/bin/env bash
set -euo pipefail

# Local interactive Android release signing helper.
# Never reads passwords from CLI flags or environment variables; keytool and
# apksigner prompt interactively directly on the terminal.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

resolve_android_sdk() {
  if [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}" ]]; then
    echo "$ANDROID_HOME"
    return
  fi
  if [[ -n "${ANDROID_SDK_ROOT:-}" && -d "${ANDROID_SDK_ROOT}" ]]; then
    echo "$ANDROID_SDK_ROOT"
    return
  fi
  local local_props="$ROOT/android/local.properties"
  if [[ -f "$local_props" ]]; then
    local prop_dir
    prop_dir="$(grep -E '^sdk\.dir=' "$local_props" | head -n 1 | cut -d'=' -f2- | sed 's/\\:/:/g; s/\\\\/\\/g' || true)"
    if [[ -n "$prop_dir" && -d "$prop_dir" ]]; then
      echo "$prop_dir"
      return
    fi
  fi
  for candidate in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" "/opt/android-sdk"; do
    if [[ -d "$candidate" ]]; then
      echo "$candidate"
      return
    fi
  done
  return 1
}

find_build_tools() {
  local sdk_dir="$1"
  local candidate
  for candidate in "$sdk_dir/build-tools/35.0.0" $(ls -1dr "$sdk_dir"/build-tools/* 2>/dev/null || true); do
    if [[ -x "$candidate/apksigner" && -x "$candidate/zipalign" ]]; then
      echo "$candidate"
      return
    fi
  done
  return 1
}

VERSION="$(grep -m1 'versionName = ' "$ROOT/android/mobile/build.gradle.kts" | sed -E 's/.*"([^"]+)".*/\1/')"
KEYSTORE_FILE="${ASTROANIME_KEYSTORE:-$HOME/.local/share/astroanime-signing/release.p12}"
KEY_ALIAS="${ASTROANIME_KEY_ALIAS:-astroanime-release}"
OUT_DIR=""

usage() {
  cat <<EOF
Usage: $(basename "$0") [--keystore PATH] [--alias NAME] [--version VER] [--out-dir DIR]

Signs unsigned Mobile and TV release APKs using direct interactive TTY prompts
from keytool/apksigner (no password environment variables or command-line flags).
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --keystore) KEYSTORE_FILE="$2"; shift 2 ;;
    --alias) KEY_ALIAS="$2"; shift 2 ;;
    --version) VERSION="$2"; shift 2 ;;
    --out-dir) OUT_DIR="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "ERROR: Unknown argument: $1" >&2; usage; exit 1 ;;
  esac
done

if ! SDK_DIR="$(resolve_android_sdk)"; then
  echo "ERROR: Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT." >&2
  exit 1
fi

if ! BUILD_TOOLS_DIR="$(find_build_tools "$SDK_DIR")"; then
  echo "ERROR: Android SDK build-tools with apksigner and zipalign not found under $SDK_DIR/build-tools." >&2
  exit 1
fi

MOBILE_UNSIGNED="$ROOT/android/mobile/build/outputs/apk/release/mobile-release-unsigned.apk"
TV_UNSIGNED="$ROOT/android/tv/build/outputs/apk/release/tv-release-unsigned.apk"
OUT_DIR="${OUT_DIR:-$ROOT/releases/${VERSION}/android}"
MOBILE_OUT="$OUT_DIR/astroAnime-Mobile-${VERSION}-release.apk"
TV_OUT="$OUT_DIR/astroAnime-TV-${VERSION}-release.apk"

cleanup() {
  rm -f "${OUT_DIR}"/*.aligned.apk "${MOBILE_OUT}.idsig" "${TV_OUT}.idsig" 2>/dev/null || true
}
trap cleanup EXIT

if [[ ! -f "$MOBILE_UNSIGNED" || ! -f "$TV_UNSIGNED" ]]; then
  echo "ERROR: Unsigned release APKs not found. Run ./gradlew :mobile:assembleRelease :tv:assembleRelease first." >&2
  exit 1
fi

KEYSTORE_DIR="$(dirname "$KEYSTORE_FILE")"
mkdir -p -m 700 "$KEYSTORE_DIR"
mkdir -p "$OUT_DIR"

echo "================================================================"
echo " astroAnime Local Android Release Signing"
echo " Keystore path : $KEYSTORE_FILE"
echo " Key alias     : $KEY_ALIAS"
echo " Version       : $VERSION"
echo "================================================================"
echo

if [[ ! -f "$KEYSTORE_FILE" ]]; then
  echo "Keystore not found at $KEYSTORE_FILE."
  echo "keytool will prompt you interactively for a new keystore password."
  keytool -genkeypair \
    -v \
    -keystore "$KEYSTORE_FILE" \
    -storetype PKCS12 \
    -alias "$KEY_ALIAS" \
    -keyalg RSA \
    -keysize 4096 \
    -sigalg SHA256withRSA \
    -validity 10000 \
    -dname "CN=astroAnime Release"
  chmod 600 "$KEYSTORE_FILE"
  echo "Created new PKCS12 keystore (chmod 600)."
fi

"$BUILD_TOOLS_DIR/zipalign" -p -f 4 "$MOBILE_UNSIGNED" "$OUT_DIR/mobile.aligned.apk"
"$BUILD_TOOLS_DIR/zipalign" -p -f 4 "$TV_UNSIGNED" "$OUT_DIR/tv.aligned.apk"

echo
echo "Signing Mobile APK (apksigner will prompt directly on the terminal)..."
"$BUILD_TOOLS_DIR/apksigner" sign \
  --ks "$KEYSTORE_FILE" \
  --ks-key-alias "$KEY_ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$MOBILE_OUT" \
  "$OUT_DIR/mobile.aligned.apk"

echo
echo "Signing TV APK (apksigner will prompt directly on the terminal)..."
"$BUILD_TOOLS_DIR/apksigner" sign \
  --ks "$KEYSTORE_FILE" \
  --ks-key-alias "$KEY_ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$TV_OUT" \
  "$OUT_DIR/tv.aligned.apk"

echo
echo "=== Public Certificate Fingerprints ==="
"$BUILD_TOOLS_DIR/apksigner" verify --print-certs "$MOBILE_OUT"
echo "---"
"$BUILD_TOOLS_DIR/apksigner" verify --print-certs "$TV_OUT"
echo
echo "Done! Signed release APKs written to:"
echo "  $MOBILE_OUT"
echo "  $TV_OUT"
