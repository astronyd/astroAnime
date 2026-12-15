#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/desktop"

if [[ ! -d "$ROOT/desktop/node_modules" ]]; then
  echo "ERROR: desktop/node_modules is missing. Run 'npm --prefix desktop ci' first." >&2
  exit 1
fi

VERSION="$(grep -m1 '"version":' "$ROOT/desktop/package.json" | sed -E 's/.*"version": *"([^"]+)".*/\1/')"
CARGO_VERSION="$(grep -m1 '^version = ' "$ROOT/desktop/Cargo.toml" | sed -E 's/.*"([^"]+)".*/\1/')"
TAURI_VERSION="$(grep -m1 '"version":' "$ROOT/desktop/src-tauri/tauri.conf.json" | sed -E 's/.*"version": *"([^"]+)".*/\1/')"
RPM_RELEASE="$(grep -m1 '"release":' "$ROOT/desktop/src-tauri/tauri.conf.json" | sed -E 's/.*"release": *"([^"]+)".*/\1/')"

if [[ "$VERSION" != "$CARGO_VERSION" || "$VERSION" != "$TAURI_VERSION" ]]; then
  echo "ERROR: Version mismatch: package.json=$VERSION Cargo.toml=$CARGO_VERSION tauri.conf.json=$TAURI_VERSION" >&2
  exit 1
fi

if [[ -z "$RPM_RELEASE" ]]; then
  echo "ERROR: Missing linux.rpm.release in desktop/src-tauri/tauri.conf.json" >&2
  exit 1
fi

# Clean any stale RPMs from previous builds to guarantee deterministic output selection
RPM_BUNDLE_DIR="$ROOT/desktop/target/release/bundle/rpm"
mkdir -p "$RPM_BUNDLE_DIR"
rm -f "$RPM_BUNDLE_DIR"/*.rpm

# Remap local build and Cargo registry paths out of the compiled ELF binary
# while preserving clean diagnostic paths (/home/builder/.cargo/... and /src/...).
CARGO_HOME_DIR="${CARGO_HOME:-$HOME/.cargo}"
REMAP_FLAGS="--remap-path-prefix=${CARGO_HOME_DIR}=/cargo --remap-path-prefix=${ROOT}=/src --remap-path-prefix=${HOME}=/home/builder"
export RUSTFLAGS="${RUSTFLAGS:+${RUSTFLAGS} }${REMAP_FLAGS}"

npm run build
npx tauri build --bundles rpm

mapfile -t RPM_MATCHES < <(find "$RPM_BUNDLE_DIR" -maxdepth 1 -type f -name "*.rpm" | sort)
if [[ "${#RPM_MATCHES[@]}" -ne 1 ]]; then
  echo "ERROR: Expected exactly 1 RPM in $RPM_BUNDLE_DIR, found ${#RPM_MATCHES[@]}: ${RPM_MATCHES[*]:-none}" >&2
  exit 1
fi
RPM_SRC="${RPM_MATCHES[0]}"

RPM_NAME="$(rpm -qp --queryformat '%{NAME}' "$RPM_SRC")"
RPM_VER="$(rpm -qp --queryformat '%{VERSION}' "$RPM_SRC")"
RPM_REL="$(rpm -qp --queryformat '%{RELEASE}' "$RPM_SRC")"
RPM_ARCH="$(rpm -qp --queryformat '%{ARCH}' "$RPM_SRC")"

if [[ "$RPM_NAME" != "astro-anime" || "$RPM_VER" != "$VERSION" || "$RPM_REL" != "$RPM_RELEASE" || "$RPM_ARCH" != "x86_64" ]]; then
  echo "ERROR: RPM NEVRA mismatch: found ${RPM_NAME}-${RPM_VER}-${RPM_REL}.${RPM_ARCH}, expected astro-anime-${VERSION}-${RPM_RELEASE}.x86_64" >&2
  exit 1
fi

if command -v rpm2cpio >/dev/null 2>&1; then
  HOME_HITS="$(rpm2cpio "$RPM_SRC" | grep -aoF "$HOME" | wc -l || true)"
  if [[ "$HOME_HITS" -ne 0 ]]; then
    echo "ERROR: Sanitized RPM payload still contains $HOME_HITS references to $HOME" >&2
    exit 1
  fi
fi

OUT_NAME="astroAnime-${VERSION}-${RPM_RELEASE}.x86_64.rpm"
if [[ -n "${ASTROANIME_RPM_OUT_DIR:-}" ]]; then
  mkdir -p "$ASTROANIME_RPM_OUT_DIR"
  cp -f "$RPM_SRC" "$ASTROANIME_RPM_OUT_DIR/$OUT_NAME"
  echo "Verified sanitized Fedora RPM (${RPM_NAME}-${RPM_VER}-${RPM_REL}.${RPM_ARCH}): $ASTROANIME_RPM_OUT_DIR/$OUT_NAME"
else
  mkdir -p "$ROOT/releases/${VERSION}/linux"
  cp -f "$RPM_SRC" "$ROOT/releases/${VERSION}/linux/$OUT_NAME"
  echo "Verified sanitized Fedora RPM (${RPM_NAME}-${RPM_VER}-${RPM_REL}.${RPM_ARCH}): $ROOT/releases/${VERSION}/linux/$OUT_NAME"
fi
