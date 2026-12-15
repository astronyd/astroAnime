# Changelog

All notable changes to **astroAnime** are documented in this file.

## [0.1.4] - 2026-12-16

### Security
- Enforced default-deny cleartext traffic (`usesCleartextTraffic="false"` and `<base-config cleartextTrafficPermitted="false">`) on Android Mobile and Android TV with narrowly scoped local hostname exceptions for self-hosted Jellyfin.
- Automatically upgraded AnimeVost MP4 stream URLs (`*.animetop.info`) to HTTPS across Desktop and Android.
- Added bounded redirect validation blocking `HTTPS -> HTTP` downgrades, disallowing credentials over non-local HTTP, and stripping `Authorization`, `X-Emby-*`, `Cookie`, and `token` headers on cross-host redirects.
- Hardened build and release hygiene: portable SDK/JDK discovery in Android scripts, pinned official Gradle `8.11.1` `distributionSha256Sum`, fail-closed interactive TTY signing script with separated `--init-keystore` and official fingerprint continuity checks (`scripts/sign-android-release.sh`), and deterministic path-remapped Fedora RPM packaging (`0.1.4-2.fc45`, zero embedded local build paths).
- Finalized standard MIT License (`LICENSE`), `ATTRIBUTIONS.md`, and complete runtime/system/build dependency notices (`THIRD_PARTY_NOTICES.md`).

### Fixed
- Eliminated sequel and season contamination during episode resolution (such as *Naruto* vs. *Naruto: Shippuuden* and OVA/Special collisions) through shared canonical title/sequel boundary matching, MAL ID checks, release-year tolerances, and episode-count guards.

### Added
- Schema-versioned local JSON Backup & Restore in Android Mobile and Android TV Settings (preserving Favorites, Library, Watch History, Playback Progress, Settings, Per-Anime Overrides, and Language Overrides while excluding credentials, tokens, signed URLs, and diagnostics).

## [0.1.3] - 2026-12-16

### Added
- Desktop Linux feature parity with Android: five-tier preference resolver, canonical audio language normalizer (`ja`/`en`/`ru`), local privacy-safe provider performance ranking, AnimeVost RU DUB integration, Streaming & Playback settings, Strict Source Locking, Language-Specific and Per-Anime overrides, in-player Sources and Episodes drawers, OP/ED skip countdown with 5-second Undo Skip, and Next Episode preload/autoplay.
- Shared `RSA 4096` Android production release signing identity for Mobile/Tablet and Android TV.

### Fixed
- Concurrent bounded provider resolution with request deduplication, per-provider timeouts, and language-isolated caches.
- Preserved separate HLS `#EXT-X-MEDIA` audio groups across quality switches and enforced canonical audio track reconciliation in `libmpv` and Media3 ExoPlayer.

## [0.1.2] - 2026-12-15

### Fixed
- Resolved Android stream-resolution crashes with structured cancellation, safe JSON parsing, and recoverable resolution states.
- Resolved silent English dub playback on demuxed HLS streams.
- Redesigned Android Mobile/Tablet and Android TV player overlays and remote-control focus navigation.

## [0.1.1] - 2026-12-15

### Added
- In-player `SUB | ENG DUB | RU DUB` and embedded audio track switching, EN/RU interface localization, localized anime/episode titles, and in-player quality switching across Desktop, Android Mobile/Tablet, and Android TV.

## [0.1.0] - 2026-12-15

### Added
- Initial cross-platform release for Fedora Linux Desktop, Android Mobile/Tablet, and Android TV / Google TV with strict Offline Mode, PrivacyGate, local SQLite/Room library, and dynamic system `libmpv` playback.
