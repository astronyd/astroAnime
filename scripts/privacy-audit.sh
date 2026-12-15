#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FAIL=0

FORBIDDEN_PATTERNS=(
  "firebaseinstallations.googleapis.com"
  "firebaseremoteconfig.googleapis.com"
  "google-analytics.com"
  "app-measurement.com"
  "crashlytics"
  "sentry.io"
  "mixpanel.com"
  "amplitude.com"
  "appsflyer.com"
  "doubleclick.net"
  "googlesyndication.com"
  "fonts.googleapis.com"
  "fonts.gstatic.com"
  "AD_ID"
  "AdvertisingIdClient"
)

echo "=== astroAnime Source Privacy Scan ==="
for pat in "${FORBIDDEN_PATTERNS[@]}"; do
  if grep -rn --exclude-dir=node_modules --exclude-dir=target --exclude-dir=build --exclude-dir=.gradle --exclude-dir=.git --exclude="*.md" --exclude="privacy-audit.sh" "$pat" "$ROOT/desktop" "$ROOT/android" 2>/dev/null; then
    echo "FAIL: Forbidden privacy/telemetry pattern found in source: $pat"
    FAIL=1
  fi
done

echo "=== Creator Signature Verification ==="
if ! grep -q "Justin" "$ROOT/desktop/src/components/CreatorSignature.tsx"; then
  echo "FAIL: Desktop creator signature missing"
  FAIL=1
fi
if ! grep -q "https://github.com/astronyd" "$ROOT/desktop/src/components/CreatorSignature.tsx"; then
  echo "FAIL: Desktop GitHub link missing"
  FAIL=1
fi
if ! grep -q "Made with ❤️ by Justin" "$ROOT/android/core/src/main/kotlin/io/github/astronyd/astroanime/core/Models.kt"; then
  echo "FAIL: Android exact creator signature missing"
  FAIL=1
fi
for target in \
  "$ROOT/android/designsystem/src/main/kotlin/io/github/astronyd/astroanime/designsystem/AstroDesignSystem.kt" \
  "$ROOT/android/tv/src/main/kotlin/io/github/astronyd/astroanime/tv/TvApp.kt"
do
  if ! grep -q "CreatorBranding.CREATOR_NAME" "$target"; then
    echo "FAIL: CreatorBranding signature reference missing in $target"
    FAIL=1
  fi
done

echo "=== Compiled Binary Scan (if present) ==="
BIN="$ROOT/desktop/target/release/astroanime-desktop"
if [[ -f "$BIN" ]]; then
  for pat in "firebaseinstallations" "google-analytics" "crashlytics" "sentry.io" "mixpanel" "fonts.googleapis"; do
    if strings "$BIN" | grep -qi "$pat"; then
      echo "FAIL: Forbidden string '$pat' found in compiled binary $BIN"
      FAIL=1
    fi
  done
  echo "Scanned desktop binary: $BIN (clean)"
fi

if [[ "$FAIL" -ne 0 ]]; then
  echo "PRIVACY AUDIT FAILED"
  exit 1
fi
echo "PRIVACY AUDIT PASSED (0 violations)"
