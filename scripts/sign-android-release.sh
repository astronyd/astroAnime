#!/usr/bin/env bash
set -euo pipefail

# Local interactive Android release signing helper.
# - Never auto-generates a keystore during release signing.
# - Separates first-time key creation (--init-keystore) from release signing.
# - Never reads passwords from CLI flags or environment variables; keytool and
#   apksigner prompt interactively directly on the terminal.
# - Signs inside an isolated temporary directory and verifies certificate
#   continuity before publishing outputs to --out-dir.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OFFICIAL_CERT_SHA256="9c93a3008c3d5805e2043f9c885a548a13b1a02a5ba796507a54540689d100cf"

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

MODE="sign"
KEYSTORE_FILE="${ASTROANIME_KEYSTORE:-}"
KEY_ALIAS="${ASTROANIME_KEY_ALIAS:-}"
VERSION="$(grep -m1 'versionName = ' "$ROOT/android/mobile/build.gradle.kts" | sed -E 's/.*"([^"]+)".*/\1/')"
OUT_DIR=""
EXPECTED_SHA256=""
CONTRIBUTOR_SELF_SIGN=0
DNAME="CN=astroAnime Contributor Build"

usage() {
  cat <<EOF
Usage:
  Official release signing (maintainer):
    $(basename "$0") --keystore PATH --alias NAME --official [--version VER] [--out-dir DIR]

  Custom expected-fingerprint release signing:
    $(basename "$0") --keystore PATH --alias NAME --expected-sha256 HEX [--version VER] [--out-dir DIR]

  Contributor self-signed build (non-official):
    $(basename "$0") --keystore PATH --alias NAME --contributor-self-sign [--version VER] [--out-dir DIR]

  First-time keystore initialization (separate explicit step):
    $(basename "$0") --init-keystore --keystore PATH --alias NAME [--dname "CN=..."]

Security guarantees:
  - Fails safely if --keystore or --alias is missing or the keystore file does not exist.
  - Never auto-generates a signing key during release signing.
  - Prompts interactively via keytool/apksigner TTY (zero password env vars or CLI flags).
  - Stages aligned/signed files in a private mktemp directory and verifies certificate
    fingerprints before writing outputs to --out-dir.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --init-keystore) MODE="init"; shift ;;
    --keystore) KEYSTORE_FILE="$2"; shift 2 ;;
    --alias) KEY_ALIAS="$2"; shift 2 ;;
    --version) VERSION="$2"; shift 2 ;;
    --out-dir) OUT_DIR="$2"; shift 2 ;;
    --official) EXPECTED_SHA256="$OFFICIAL_CERT_SHA256"; shift ;;
    --expected-sha256) EXPECTED_SHA256="$(echo "$2" | tr '[:upper:]' '[:lower:]' | tr -d ':')"; shift 2 ;;
    --contributor-self-sign) CONTRIBUTOR_SELF_SIGN=1; shift ;;
    --dname) DNAME="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "ERROR: Unknown argument: $1" >&2; usage; exit 1 ;;
  esac
done

if [[ -z "$KEYSTORE_FILE" || -z "$KEY_ALIAS" ]]; then
  echo "ERROR: Both --keystore PATH and --alias NAME (or ASTROANIME_KEYSTORE and ASTROANIME_KEY_ALIAS) are required." >&2
  usage >&2
  exit 1
fi

if [[ "$MODE" == "init" ]]; then
  if [[ -e "$KEYSTORE_FILE" ]]; then
    echo "ERROR: Refusing to overwrite existing keystore at $KEYSTORE_FILE." >&2
    exit 1
  fi
  if ! command -v keytool >/dev/null 2>&1; then
    echo "ERROR: keytool (JDK 21) not found on PATH." >&2
    exit 1
  fi
  mkdir -p -m 700 "$(dirname "$KEYSTORE_FILE")"
  echo "Initializing new PKCS12 keystore at $KEYSTORE_FILE (keytool will prompt interactively)."
  keytool -genkeypair \
    -v \
    -keystore "$KEYSTORE_FILE" \
    -storetype PKCS12 \
    -alias "$KEY_ALIAS" \
    -keyalg RSA \
    -keysize 4096 \
    -sigalg SHA256withRSA \
    -validity 10000 \
    -dname "$DNAME"
  chmod 600 "$KEYSTORE_FILE"
  echo "Created new PKCS12 keystore (chmod 600). Back it up offline securely."
  exit 0
fi

# Release signing mode: NEVER auto-create a keystore
if [[ ! -f "$KEYSTORE_FILE" ]]; then
  echo "ERROR: Keystore not found at: $KEYSTORE_FILE" >&2
  echo "Refusing to auto-generate a signing key during release signing." >&2
  echo "To create a brand-new contributor keystore, run explicitly with --init-keystore." >&2
  exit 1
fi

if [[ -z "$EXPECTED_SHA256" && "$CONTRIBUTOR_SELF_SIGN" -ne 1 ]]; then
  echo "ERROR: Specify --official, --expected-sha256 <HEX>, or --contributor-self-sign." >&2
  exit 1
fi

if [[ -n "$EXPECTED_SHA256" && ! "$EXPECTED_SHA256" =~ ^[0-9a-f]{64}$ ]]; then
  echo "ERROR: --expected-sha256 must be a 64-character hex SHA-256 digest." >&2
  exit 1
fi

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
if [[ ! -f "$MOBILE_UNSIGNED" || ! -f "$TV_UNSIGNED" ]]; then
  echo "ERROR: Unsigned release APKs not found. Run ./gradlew :mobile:assembleRelease :tv:assembleRelease first." >&2
  exit 1
fi

OUT_DIR="${OUT_DIR:-$ROOT/releases/${VERSION}/android}"
mkdir -p "$OUT_DIR"

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/astroanime-sign.XXXXXX")"
chmod 700 "$TMP_DIR"
cleanup() {
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

"$BUILD_TOOLS_DIR/zipalign" -p -f 4 "$MOBILE_UNSIGNED" "$TMP_DIR/mobile.aligned.apk"
"$BUILD_TOOLS_DIR/zipalign" -p -f 4 "$TV_UNSIGNED" "$TMP_DIR/tv.aligned.apk"

MOBILE_TMP="$TMP_DIR/astroAnime-Mobile-${VERSION}-release.apk"
TV_TMP="$TMP_DIR/astroAnime-TV-${VERSION}-release.apk"

echo "Signing Mobile APK (apksigner will prompt directly on the terminal)..."
"$BUILD_TOOLS_DIR/apksigner" sign \
  --ks "$KEYSTORE_FILE" \
  --ks-key-alias "$KEY_ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$MOBILE_TMP" \
  "$TMP_DIR/mobile.aligned.apk"

echo "Signing TV APK (apksigner will prompt directly on the terminal)..."
"$BUILD_TOOLS_DIR/apksigner" sign \
  --ks "$KEYSTORE_FILE" \
  --ks-key-alias "$KEY_ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$TV_TMP" \
  "$TMP_DIR/tv.aligned.apk"

extract_cert_sha256() {
  "$BUILD_TOOLS_DIR/apksigner" verify --print-certs "$1" \
    | grep -m1 "Signer #1 certificate SHA-256 digest:" \
    | awk '{print tolower($NF)}'
}

MOBILE_SHA="$(extract_cert_sha256 "$MOBILE_TMP")"
TV_SHA="$(extract_cert_sha256 "$TV_TMP")"

if [[ -z "$MOBILE_SHA" || -z "$TV_SHA" ]]; then
  echo "ERROR: Failed to extract verified signer certificate SHA-256 digest." >&2
  exit 1
fi

if [[ "$MOBILE_SHA" != "$TV_SHA" ]]; then
  echo "ERROR: Mobile ($MOBILE_SHA) and TV ($TV_SHA) signing certificates do not match. Aborting." >&2
  exit 1
fi

if [[ -n "$EXPECTED_SHA256" && "$MOBILE_SHA" != "$EXPECTED_SHA256" ]]; then
  echo "ERROR: Signing certificate fingerprint mismatch!" >&2
  echo "  Expected: $EXPECTED_SHA256" >&2
  echo "  Actual:   $MOBILE_SHA" >&2
  echo "Aborting without modifying $OUT_DIR." >&2
  exit 1
fi

if [[ "$CONTRIBUTOR_SELF_SIGN" -eq 1 ]]; then
  MOBILE_FINAL="$OUT_DIR/astroAnime-Mobile-${VERSION}-selfsigned.apk"
  TV_FINAL="$OUT_DIR/astroAnime-TV-${VERSION}-selfsigned.apk"
else
  MOBILE_FINAL="$OUT_DIR/astroAnime-Mobile-${VERSION}-release.apk"
  TV_FINAL="$OUT_DIR/astroAnime-TV-${VERSION}-release.apk"
fi

"$BUILD_TOOLS_DIR/zipalign" -c 4 "$MOBILE_TMP"
"$BUILD_TOOLS_DIR/zipalign" -c 4 "$TV_TMP"
mv -f "$MOBILE_TMP" "$MOBILE_FINAL"
mv -f "$TV_TMP" "$TV_FINAL"

echo
echo "Verified and published signed APKs (cert SHA-256: $MOBILE_SHA):"
echo "  $MOBILE_FINAL"
echo "  $TV_FINAL"
