# Attributions & Provenance

**astroAnime** is created and maintained by [Justin](https://github.com/astronyd) and released under the [MIT License](LICENSE) (`Copyright (c) 2026 Justin`), subject to applicable third-party component licenses documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

## Architectural Reference

- **Anilili Desktop** (`https://github.com/sanilili/desktoprepo1`)
  - Audited upstream commit: `e1c84dbbe9ddcd78a68d3431a9f97f8603eeafcd`
  - Upstream license: **MIT No Attribution (`MIT-0`)**, Copyright 2026 `sanilili`
  - Relationship: Audited read-only as a technical reference for Fedora dynamic `libmpv.so.2` loading (`libloading`) and GTK3 `GtkOverlay` + `GtkGLArea` compositing beneath WebKitGTK 4.1 on Wayland. astroAnime's source code, branding, UI, privacy architecture, provider engine, and Android Mobile/TV applications are independently implemented. Although `MIT-0` requires no attribution, voluntary credit is retained here in good faith.

---

## Visual Assets, Icons & Fonts

- **Application Logo, Launcher Icons & Android TV Banner:** Original astronomical/orbital vector and raster assets authored for astroAnime (`desktop/public/astroanime-logo.svg`, `desktop/src-tauri/icons/*`, `android/*/src/main/res/mipmap-*/*`, `android/tv/src/main/res/drawable-*/tv_banner.png`, generated via `scripts/generate-icons.py`). Copyright (c) 2026 Justin (MIT License).
- **UI Icons:**
  - Desktop: **Lucide Icons** (`lucide-react`, ISC License), bundled locally.
  - Android: **Material Icons** (`androidx.compose.material:material-icons-extended`, Apache-2.0 License), bundled locally.
- **Typography:** Uses operating-system native font stacks (no third-party font files redistributed and zero external font CDNs).
- **External Cover & Banner Artwork:** Anime posters and banners displayed in the UI are loaded dynamically at runtime from external metadata services (such as AniList) when Remote Artwork is enabled, and remain the property of their respective copyright holders. astroAnime does **not** bundle or redistribute anime media or promotional artwork.

---

## Optional External Metadata & Community Services

- **AniList** (`https://anilist.co`) — Anime discovery, search, and metadata GraphQL API (free non-commercial usage).
- **AniSkip** (`https://aniskip.com`) — Community-contributed intro/outro skip timestamps.
- **Jellyfin** (`https://jellyfin.org`) — Optional integration with user self-hosted Jellyfin media servers (GPL-2.0 server software, not bundled).
- **AniLibria / AniLiberty** (`https://aniliberty.top`) — Community Russian-language anime catalogue/dubbing metadata where enabled by the user.

---

Made with ❤️ by [Justin](https://github.com/astronyd)
