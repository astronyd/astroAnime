<p align="center">
  <img src="desktop/public/astroanime-logo.svg" alt="astroAnime logo" width="96" height="96" />
</p>

<h1 align="center">astroAnime</h1>

<p align="center">
  <strong>Privacy-first, cross-platform anime streaming and personal media library application.</strong>
</p>

<p align="center">
  Fedora Linux Desktop &middot; Android Mobile &amp; Tablet &middot; Android TV &amp; Google TV
</p>

---

## Overview

**astroAnime** is an independent, local-first anime player and personal library manager built for daily use across desktop, phone, tablet, and television. It combines online anime discovery and multilingual playback with a local media library, strict offline controls, and zero telemetry.

### Supported Platforms

| Platform | Stack | Packaging | Target Architectures |
|---|---|---|---|
| **Fedora Linux Desktop** | Rust, Tauri 2, React 19, TypeScript, SQLite (`rusqlite`), dynamic system `libmpv.so.2` | Native `.rpm` | `x86_64` (Wayland / Hyprland & GTK3) |
| **Android Mobile & Tablet** | Kotlin, Jetpack Compose, Material 3, AndroidX Media3 ExoPlayer, Room | Signed `.apk` (`io.github.astronyd.astroanime`) | ARM64 / ARMv7 / x86_64 (Android 8.0+ / API 26–35) |
| **Android TV & Google TV** | Kotlin, Compose for TV (`LEANBACK_LAUNCHER`), AndroidX Media3 ExoPlayer, Room | Signed `.apk` (`io.github.astronyd.astroanime.tv`) | ARM64 / ARMv7 / x86_64 (Android 8.0+ / API 26–35) |

---

## Key Features

- **Multilingual Playback:** Seamless in-player switching between Japanese Original (`SUB`), English Dub (`ENG DUB`), and Russian Dub (`RU DUB`), plus embedded audio tracks and dubbing studio selection where supported.
- **Independent Audio & Subtitles:** Configure audio and subtitle tracks independently (`EN`, `RU`, `JA`, `Auto`, or `Off`), with SRT/ASS/SSA/VTT support, styling controls, timing offset, and dual-subtitle desktop mode.
- **In-Player Controls:** Switch streaming sources, audio languages, subtitles, video quality (`360p`–`1080p`/`Auto`), episodes, playback speed, and aspect ratio without leaving playback.
- **Streaming & Playback Preferences:** Five-tier preference resolution (Active Session > Per-Anime Override > Language Override > Global Settings > Compatible Fallback), **Strict Preferred Source Locking**, configurable OP/ED intro & ending skipping (with 5-second Undo Skip and post-credit protection), Next Episode preloading, and autoplay countdown.
- **Personal Local Library:** Track Watching, Completed, Planning, On Hold, Dropped, Favorites, ratings, notes, continue watching, watch history, and local media folders.
- **Local JSON Backup & Restore:** Schema-versioned transactional JSON export and import across Desktop, Android Mobile/Tablet, and Android TV—excluding credentials, tokens, signed stream URLs, and diagnostics.
- **Self-Hosted & Local Media:** Connect your own Jellyfin server (credentials stored in Linux Secret Service or Android Keystore) or play local video files and authorized stream URLs.

---

## Privacy Principles

- **Zero telemetry, analytics, crash reporting, ads, or device fingerprinting.**
- **No mandatory accounts and no developer-operated backend.**
- **All personal library data, watch history, and settings stay local on your device.**
- **Single-toggle Offline Mode** hard-blocks all outbound network traffic across metadata, streaming providers, artwork, skip timestamps, and downloads.
- **Default-deny cleartext transport** with HTTPS enforcement on public hosts and redirect downgrade protection.

See [PRIVACY.md](PRIVACY.md) for the complete inventory of local storage and optional external services.

---

## System Requirements

### Fedora Linux Desktop
- Fedora Linux (`x86_64`) with Wayland (Hyprland / GNOME) or X11
- System libraries: `mpv-libs` (`libmpv.so.2`), `gtk3`, `webkit2gtk4.1`, `libglvnd-egl`, `dbus-libs`
- Build dependencies: Rust (Edition 2024 toolchain), Node.js 20+ & `npm`, `rpmbuild`, `ffmpeg` (optional, for regenerating local test fixtures)

### Android Mobile, Tablet & TV
- Runtime: Android 8.0+ (API 26–35)
- Build dependencies: JDK 21, Android SDK (`compileSdk 35`, `build-tools 35.0.0`)

---

## Installation

### Fedora Linux (RPM)
Download the Fedora `x86_64` RPM package (and verify its SHA-256 digest against the release `SHA256SUMS.txt` file), then install or upgrade:

```bash
sudo dnf install ./astroAnime-<version>-x86_64.rpm
```

Upgrading an existing RPM preserves your local database at `~/.local/share/io.github.astronyd.astroanime/astroanime.db`.

### Android Mobile, Tablet & Android TV
Download the corresponding APK (`astroAnime-Mobile-<version>-release.apk` or `astroAnime-TV-<version>-release.apk`), verify its SHA-256 digest and signing certificate fingerprint (see [SECURITY.md](SECURITY.md)), and install on your device.

---

## Building from Source

Full build prerequisites, troubleshooting, and clean-environment instructions are documented in [docs/BUILDING.md](docs/BUILDING.md).

### Desktop (Fedora Linux)

```bash
# 1. Install frontend dependencies from lockfile
npm --prefix desktop ci

# 2. Run Rust unit, privacy, and playback tests
cargo test --manifest-path desktop/Cargo.toml

# 3. Typecheck and build the React frontend
npm --prefix desktop run typecheck
npm --prefix desktop run build

# 4. Build a native Fedora x86_64 RPM (with reproducible build-path remapping)
./scripts/build-desktop-rpm.sh

# 5. Run the source and binary privacy audit
./scripts/privacy-audit.sh
```

### Android (Mobile, Tablet & TV)

Ensure `JAVA_HOME` (JDK 21) and `ANDROID_HOME` (or `android/local.properties`) point to your local installations. No private signing keys are required to build debug or unsigned release variants.

```bash
# Run Android JVM unit tests
./scripts/test-android.sh

# Run lint and assemble Mobile & TV debug and unsigned release APKs
cd android
./gradlew :mobile:lintDebug :tv:lintDebug \
          :mobile:assembleDebug :tv:assembleDebug \
          :mobile:assembleRelease :tv:assembleRelease --no-daemon
```

---

## Controls & Shortcuts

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
| `Esc` | Close active drawer, exit fullscreen, or exit player |

### Android TV Remote Controls
| Remote Key | Action |
|---|---|
| `Play/Pause` | Toggle Play / Pause |
| `D-Pad Center` / `OK` | Show controls / Select focused control |
| `D-Pad Left` / `Rewind` | Seek backward 10s (when overlay hidden) |
| `D-Pad Right` / `Fast Forward` | Seek forward 10s (when overlay hidden) |
| `D-Pad Up` / `Down` | Reveal playback controls and navigate drawers |
| `Menu` | Open in-player settings / menus |
| `Back` | Close drawer, hide controls, or return to details |

---

## Playback Preferences & Strict Source Locking

Under **Settings -> Streaming & Playback**, you can configure global defaults (`Preferred Audio`, `Preferred Subtitles`, `Preferred Source`, `Source Behavior`, `Preferred Quality`, `Preferred Dubbing Studio`, `Language Fallback Policy`, OP/ED skip behavior, and autoplay countdown), per-language source overrides, and per-anime overrides.

Setting **Source Behavior** to **Selected Source Only (Strict Lock)** restricts playback exclusively to your chosen provider and language—preventing queries to unrelated providers and never silently switching languages.

---

## Backup & Restore

- **Desktop:** Use **Settings -> Library Backup** to export or import a local JSON backup file.
- **Android Mobile & Tablet:** Open **Settings -> Local Backup & Restore (JSON)** and use **Export Backup (JSON)** / **Import Backup (JSON)** via Android's document picker.
- **Android TV:** Open **Settings -> Local Backup & Restore (JSON)** using the D-pad remote (**Export Backup (JSON)**, **Quick Save Downloads**, and **Import Backup (JSON)**).

Backups include Favorites, Library status/ratings/notes, Watch History, Playback Progress, App Settings, Per-Anime Overrides, and Language Overrides. Credentials, authentication tokens, signed media URLs, and diagnostics are always excluded.

---

## Known Limitations

- **Android Cleartext LAN IP Restriction:** Under strict default-deny `usesCleartextTraffic="false"`, Android OS does not permit CIDR-wide cleartext exemptions in `network_security_config.xml`. Self-hosted Jellyfin on Android requires HTTPS or a local hostname (`*.local`, `*.lan`, `*.home.arpa`, `localhost`). Desktop Linux permits RFC1918 LAN Jellyfin HTTP directly via `PrivacyGate`.
- **External Provider Availability:** Third-party streaming providers are independent external services whose availability, catalogue coverage, and resolution options vary by region and over time.
- **Licensing Finalization Pending:** Root repository license selection and final third-party provider licensing review are scheduled prior to public tag publication. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

## Documentation

- [Building from Source](docs/BUILDING.md)
- [Architecture Overview](docs/ARCHITECTURE.md)
- [External Services & Providers](docs/PROVIDERS.md)
- [Troubleshooting](docs/TROUBLESHOOTING.md)
- [Privacy Policy & Network Inventory](PRIVACY.md)
- [Security Policy](SECURITY.md)
- [Contributing Guidelines](CONTRIBUTING.md)
- [Code of Conduct](CODE_OF_CONDUCT.md)
- [Changelog](CHANGELOG.md)
- [Third-Party Notices](THIRD_PARTY_NOTICES.md)

---

<p align="center">
  Made with ❤️ by <a href="https://github.com/astronyd">Justin</a>
</p>
