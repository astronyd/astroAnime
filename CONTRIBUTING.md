# Contributing to astroAnime

Thank you for your interest in contributing to **astroAnime**.

## Core Engineering Rules

All contributions must preserve astroAnime's foundational invariants:

1. **Zero Telemetry & Zero Tracking:** Never introduce analytics, crash reporters, device identifiers, advertising SDKs, external font CDNs, or silent background update/config requests.
2. **Centralized Network Gating:** Every outbound HTTP call must route through `PrivacyGate` (Rust) or `PrivacyGate` + `PrivacyNetworkInterceptor` (Android) and respect Offline Mode and per-provider controls.
3. **Legitimate Access Only:** Never add DRM circumvention, paywall bypasses, hidden anti-bot/Cloudflare challenge solvers, or embedded third-party API secrets.
4. **No Silent Language Substitution:** Never silently substitute Japanese, English, or Russian audio when the user requested a different language.
5. **Preserve Creator Attribution:** Keep the exact signature `Made with ❤️ by Justin` linking to `https://github.com/astronyd` (external browser on click only, never auto-fetched, never overlaid on video).

---

## Development Setup

See [docs/BUILDING.md](docs/BUILDING.md) for full prerequisites.

### Desktop (Fedora Linux)
```bash
npm --prefix desktop ci
cargo test --manifest-path desktop/Cargo.toml
npm --prefix desktop run typecheck
npm --prefix desktop run build
./scripts/privacy-audit.sh
```

### Android (Mobile, Tablet & TV)
Set `JAVA_HOME` (JDK 21) and `ANDROID_HOME` (Android SDK 35), then run:
```bash
./scripts/test-android.sh
cd android && ./gradlew :mobile:lintDebug :tv:lintDebug :mobile:assembleDebug :tv:assembleDebug --no-daemon
```

---

## Branching & Pull Request Expectations

- Create a focused feature or bugfix branch from `main` (e.g., `fix/subtitle-timing` or `docs/building-fedora`).
- Keep pull requests small, self-contained, and well-tested.
- Add deterministic unit or regression tests (using local mock servers or generated fixtures—avoid flaky tests that depend on live external providers in CI).
- Run `cargo fmt --check`, `cargo test`, `npm --prefix desktop run typecheck`, Android unit tests, Android Lint, and `./scripts/privacy-audit.sh` before opening a PR.
- Never commit signing keystores, credentials, local databases, personal paths, or generated binary packages (`.rpm`, `.apk`, `.aab`).

## Code Style

- **Rust:** Standard `rustfmt` formatting, idiomatic error propagation (no silent error suppression), clean module boundaries.
- **TypeScript / React:** Strict TypeScript (`tsc --noEmit`), clean functional components, accessible keyboard/focus behavior.
- **Kotlin / Compose:** Idiomatic Kotlin coroutines & structured concurrency, lifecycle-safe state updates, full D-pad focusability for Android TV screens.

## Adding Dependencies or Providers

- **Dependencies:** Justify every new crate, npm package, or Gradle library; verify compatible open-source licensing and confirm zero telemetry/tracking code.
- **Providers:** Document API provenance, terms, language support, privacy impact, and fallback behavior in `docs/PROVIDERS.md` and `PRIVACY.md`.

## Security Considerations

Do not include passwords, authentication tokens, signed stream URLs, or personal databases in issues, logs, or pull requests. Report security vulnerabilities privately per [SECURITY.md](SECURITY.md).
