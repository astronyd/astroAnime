#!/usr/bin/env bash
set -euo pipefail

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

if [[ -n "${JAVA_HOME:-}" ]]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

if ! command -v java >/dev/null 2>&1; then
  echo "ERROR: JDK 21+ is required. Set JAVA_HOME or add java to PATH." >&2
  exit 1
fi

if SDK_DIR="$(resolve_android_sdk)"; then
  export ANDROID_HOME="$SDK_DIR"
  export ANDROID_SDK_ROOT="$SDK_DIR"
  export PATH="$ANDROID_HOME/platform-tools:$PATH"
else
  echo "ERROR: Android SDK not found. Set ANDROID_HOME (or ANDROID_SDK_ROOT) or configure android/local.properties." >&2
  exit 1
fi

cd "$ROOT/android"
./gradlew :core:test :providers:testDebugUnitTest --no-daemon --info
