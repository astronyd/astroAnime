## Summary

Describe what this pull request changes and why.

## Platforms Affected

- [ ] Fedora Linux Desktop (`desktop/`)
- [ ] Android Mobile & Tablet (`android/mobile`, shared Android modules)
- [ ] Android TV / Google TV (`android/tv`, shared Android modules)
- [ ] Documentation / Scripts / CI

## Verification Checklist

- [ ] Zero telemetry, analytics, ads, tracking IDs, or external font CDNs introduced
- [ ] All outbound HTTP calls route through `PrivacyGate` / `PrivacyNetworkInterceptor` and respect Offline Mode
- [ ] No passwords, tokens, keystores, personal paths, or private data included
- [ ] Desktop checks passed (`cargo fmt --check`, `cargo test`, `npm --prefix desktop run typecheck`, `npm --prefix desktop run build`)
- [ ] Android checks passed (`./scripts/test-android.sh`, `:mobile:lintDebug`, `:tv:lintDebug`)
- [ ] Privacy audit passed (`./scripts/privacy-audit.sh`)
