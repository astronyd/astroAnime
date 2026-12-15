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

if [[ "$VERSION" != "$CARGO_VERSION" || "$VERSION" != "$TAURI_VERSION" ]]; then
  echo "ERROR: Version mismatch: package.json=$VERSION Cargo.toml=$CARGO_VERSION tauri.conf.json=$TAURI_VERSION" >&2
  exit 1
fi

# Remap local build and Cargo registry paths out of the compiled ELF binary
# while preserving clean diagnostic paths (/cargo/... and /src/...).
CARGO_HOME_DIR="${CARGO_HOME:-$HOME/.cargo}"
REMAP_FLAGS="--remap-path-prefix=${CARGO_HOME_DIR}=/cargo --remap-path-prefix=${ROOT}=/src --remap-path-prefix=${HOME}=/home/builder"
export RUSTFLAGS="${RUSTFLAGS:+${RUSTFLAGS} }${REMAP_FLAGS}"

npm run build
npx tauri build --bundles rpm

RPM_SRC="$(find "$ROOT/desktop/target/release/bundle/rpm" -maxdepth 1 -name "astroAnime-${VERSION}-*.rpm" | head -n 1 || true)"
if [[ -z "$RPM_SRC" ]]; then
  echo "ERROR: Expected RPM astroAnime-${VERSION}-*.rpm was not produced in desktop/target/release/bundle/rpm" >&2
  exit 1
fi

RPM_VER="$(rpm -qp --queryformat '%{VERSION}' "$RPM_SRC")"
RPM_ARCH="$(rpm -qp --queryformat '%{ARCH}' "$RPM_SRC")"
if [[ "$RPM_VER" != "$VERSION" || "$RPM_ARCH" != "x86_64" ]]; then
  echo "ERROR: RPM metadata mismatch: found version=${RPM_VER} arch=${RPM_ARCH}, expected version=${VERSION} arch=x86_64" >&2
  exit 1
fi

if [[ -n "${ASTROANIME_RPM_OUT_DIR:-}" ]]; then
  mkdir -p "$ASTROANIME_RPM_OUT_DIR"
  cp -f "$RPM_SRC" "$ASTROANIME_RPM_OUT_DIR/astroAnime-${VERSION}-x86_64.rpm"
  echo "Verified Fedora RPM (${RPM_VER}, ${RPM_ARCH}): $ASTROANIME_RPM_OUT_DIR/astroAnime-${VERSION}-x86_64.rpm"
else
  mkdir -p "$ROOT/releases/linux" "$ROOT/releases/${VERSION}/linux"
  cp -f "$RPM_SRC" "$ROOT/releases/linux/astroAnime-${VERSION}-x86_64.rpm"
  cp -f "$RPM_SRC" "$ROOT/releases/${VERSION}/linux/astroAnime-${VERSION}-x86_64.rpm"
  echo "Verified Fedora RPM (${RPM_VER}, ${RPM_ARCH}): $ROOT/releases/${VERSION}/linux/astroAnime-${VERSION}-x86_64.rpm"
fi
