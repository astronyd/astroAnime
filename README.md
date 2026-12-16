<p align="center">
  <img src="desktop/public/astroanime-logo.svg" alt="astroAnime logo" width="96" height="96" />
</p>

<h1 align="center">astroAnime</h1>

<p align="center">
  <strong>Privacy-first, cross-platform anime streaming and personal media library application.</strong>
</p>

<p align="center">
  Fedora Linux Desktop &middot; Android Mobile &amp; Tablet &middot; Android TV &amp; Google TV &middot; MIT License
</p>

<p align="center">
  <strong>English</strong> &middot; <a href="README.ru.md">Русский</a>
</p>

---

## Overview

**astroAnime** is an independent, local-first anime player and personal library manager built for daily use across desktop, phone, tablet, and television. It combines online anime discovery, multilingual audio/subtitle playback, and self-hosted/local media libraries with strict offline controls and zero telemetry.

### Platform Compatibility

| Platform | Tech Stack | Package / ID | Supported Targets |
|---|---|---|---|
| **Fedora Linux Desktop** | Rust, Tauri 2, React 19, TypeScript, SQLite (`rusqlite`), dynamic system `libmpv.so.2` | Native `.rpm` (`astro-anime`) | `x86_64` (Wayland / Hyprland & GTK3) |
| **Android Mobile & Tablet** | Kotlin, Jetpack Compose, Material 3, AndroidX Media3 ExoPlayer, Room | Signed `.apk` (`io.github.astronyd.astroanime`) | Android 8.0+ (API 26–35; adaptive phone & tablet layouts) |
| **Android TV & Google TV** | Kotlin, Compose for TV (`LEANBACK_LAUNCHER`), AndroidX Media3 ExoPlayer, Room | Signed `.apk` (`io.github.astronyd.astroanime.tv`) | Android 8.0+ (API 26–35; 100% D-pad remote control) |

---

## Features

- **In-Player Audio & Subtitle Controls:** Switch directly inside the player between Japanese Original (`SUB`), English Dub (`ENG DUB`), Russian Dub (`RU DUB`), embedded audio tracks, and dubbing studios without leaving playback. Configure subtitles (`EN`, `RU`, `JA`, `Auto`, or `Off`) independently with SRT/ASS/SSA/VTT support, styling, sync offset, and desktop dual-subtitle mode.
- **Provider Selection & Strict Source Locking:** Five-tier preference hierarchy (*Active Session > Per-Anime Override > Language Override > Global Settings > Compatible Fallback*) plus **Selected Source Only (Strict Lock)** to restrict playback strictly to your chosen provider and language without silent language substitution or queries to unrelated providers.
- **Quality Selection & Demuxed HLS Support:** Choose `Auto`, `360p`, `480p`, `720p`, `1080p`, `Highest`, or `Data Saver` directly inside the player while preserving separate `#EXT-X-MEDIA` audio groups and playback position.
- **Intro & Outro Skipping:** Independent Opening and Ending controls (`Disabled`, `Show Button`, or `Auto Skip` with configurable countdown, 5-second `Undo Skip`, loop prevention, and post-credit protection), backed by optional AniSkip lookups and provider markers.
- **Local Library, History & JSON Backup/Restore:** Track Watching, Completed, Planning, On Hold, Dropped, Favorites, ratings, notes, watch history, continue watching, and local media folders. Export and restore everything locally via schema-versioned transactional JSON backups (excluding credentials, tokens, signed URLs, and diagnostics).
- **Self-Hosted & Local Media:** Stream from your own Jellyfin server (credentials stored in Linux Secret Service or Android Keystore) or play local video files and authorized direct stream URLs.

---

## Privacy Architecture

- **Zero telemetry, analytics, crash reporting, advertising SDKs, or device fingerprinting.**
- **No mandatory accounts and no developer-operated backend.**
- **Local-first SQLite / Room storage** (`android:allowBackup="false"` on Android).
- **Single-toggle Offline Mode** and per-feature / per-provider network permissions enforced centrally via `PrivacyGate` (Rust) and `PrivacyGate` + `PrivacyNetworkInterceptor` (Android).
- **Default-deny cleartext transport** (`usesCleartextTraffic="false"` on Android), `HTTPS -> HTTP` downgrade blocking, and cross-host credential header stripping.

See [PRIVACY.md](PRIVACY.md) for the complete local storage and external services inventory.

---

## Installation

Full verification and step-by-step installation instructions are in [docs/INSTALLATION.md](docs/INSTALLATION.md).

### Fedora Linux (`x86_64`)
Verify the downloaded RPM against `SHA256SUMS.txt`, then install or upgrade:

```bash
sudo dnf install ./astroAnime-0.1.4-2.fc45.x86_64.rpm
# or upgrade an existing installation (preserves ~/.local/share/io.github.astronyd.astroanime/astroanime.db):
sudo dnf upgrade ./astroAnime-0.1.4-2.fc45.x86_64.rpm
```

### Android Phone & Tablet
Verify `astroAnime-Mobile-0.1.4-release.apk` against `SHA256SUMS.txt` and the official certificate fingerprint in [SECURITY.md](SECURITY.md), then install via file manager or `adb install -r astroAnime-Mobile-0.1.4-release.apk`.

### Android TV & Google TV
Verify `astroAnime-TV-0.1.4-release.apk`, then sideload via ADB (`adb install -r astroAnime-TV-0.1.4-release.apk`) or USB/file manager and launch **astroAnime TV** from the Leanback launcher.

---

## Controls & Navigation

### Desktop Keyboard Shortcuts
| Key | Action |
|---|---|
| `Space` | Play / Pause |
| `F` | Toggle Fullscreen |
| `Left` / `Right` | Seek backward / forward |
| `Up` / `Down` | Volume +5% / -5% (up to 150%) |
| `M` | Toggle Mute |
| `A` | Toggle Audio Language / Track Menu |
| `S` | Toggle Subtitles Menu |
| `Esc` | Close drawer, exit fullscreen, or exit playback |

### Android TV Remote Controls
| Remote Button | Action |
|---|---|
| `Play/Pause` | Toggle Play / Pause |
| `D-Pad Center` / `OK` | Reveal controls / select focused item |
| `D-Pad Left` / `Rewind` | Seek backward 10s (when overlay hidden) |
| `D-Pad Right` / `Fast Forward` | Seek forward 10s (when overlay hidden) |
| `D-Pad Up` / `Down` | Show overlay and navigate player menus |
| `Menu` | Open in-player settings / drawers |
| `Back` | Close drawer, hide overlay, or return to details |

---

## Building from Source

Full prerequisites and signing workflows are documented in [docs/BUILDING.md](docs/BUILDING.md).

### Fedora Desktop
```bash
npm --prefix desktop ci
cargo test --locked --manifest-path desktop/Cargo.toml
npm --prefix desktop run typecheck
npm --prefix desktop run build
./scripts/build-desktop-rpm.sh
./scripts/privacy-audit.sh
```

### Android Mobile, Tablet & TV (No Private Keys Required)
```bash
# Requires JDK 21 (JAVA_HOME) and Android SDK 35 (ANDROID_HOME or android/local.properties)
./scripts/test-android.sh
cd android
./gradlew :mobile:lintDebug :tv:lintDebug \
          :mobile:assembleDebug :tv:assembleDebug \
          :mobile:assembleRelease :tv:assembleRelease --no-daemon
```

---

## Known Limitations & Third-Party Service Disclosures

- **Third-Party External Services:** astroAnime does not host or redistribute media files, bypass DRM/paywalls, or circumvent anti-bot challenges. Optional online metadata (`AniList`, `AniSkip`) and third-party streaming resolvers (`AniZone`, `Zoko`, `AniLiberty`, `AnimeVost`) are independent external services subject to their own terms, regional availability, and applicable laws. Any or all online providers can be disabled in **Settings -> Privacy & Network**. See [docs/PROVIDERS.md](docs/PROVIDERS.md).
- **Android Local HTTP Jellyfin:** Under Android's default-deny `usesCleartextTraffic="false"` policy, Android OS does not support CIDR exemptions in `network_security_config.xml`. Use HTTPS or a local hostname (`*.local`, `*.lan`, `*.home.arpa`, `localhost`) for self-hosted Jellyfin on Android; Desktop Linux supports RFC1918 LAN HTTP directly.
- **Android Lint Warnings (Non-Critical):** `0` lint errors; remaining advisory warnings (`DataExtractionRules`, `PictureInPictureIssue`, TV `QueryPermissionsNeeded`, `DiscouragedApi` landscape lock, icon shapes, minor dependency updates) are non-blocking and documented for future maintenance releases.

---

## Documentation & Community

- [Installation Guide](docs/INSTALLATION.md)
- [Building from Source](docs/BUILDING.md)
- [Architecture Overview](docs/ARCHITECTURE.md)
- [External Services & Providers](docs/PROVIDERS.md)
- [Troubleshooting](docs/TROUBLESHOOTING.md)
- [Privacy Policy](PRIVACY.md)
- [Security Policy & Signature Verification](SECURITY.md)
- [Contributing Guidelines](CONTRIBUTING.md)
- [Code of Conduct](CODE_OF_CONDUCT.md)
- [Changelog](CHANGELOG.md)

---

## License & Acknowledgments

astroAnime is licensed under the **[MIT License](LICENSE)** (`Copyright (c) 2026 Justin`).
Open-source dependency licenses, dynamic system-library relationships (`libmpv.so.2`), and provenance credits (including the read-only `MIT-0` architectural reference `sanilili/desktoprepo1`) are documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [ATTRIBUTIONS.md](ATTRIBUTIONS.md).

---

<p align="center">
  Made with ❤️ by <a href="https://github.com/astronyd">Justin</a>
</p>
