# Third-Party Notices & Open-Source Acknowledgments

astroAnime is an independent project by [Justin](https://github.com/astronyd). It uses and acknowledges the following open-source software, tools, and optional external services.

> **Note:** Final root license selection for astroAnime is pending review prior to initial public tag release.

---

## Architectural Reference

- **Anilili Desktop** (`https://github.com/sanilili/desktoprepo1`, audited revision `e1c84dbbe9ddcd78a68d3431a9f97f8603eeafcd`)
  - License: **MIT No Attribution (MIT-0)**, Copyright 2026 `sanilili`
  - Usage: Audited as a technical reference for Fedora dynamic `libmpv.so.2` loading (`libloading`) and GTK3 `GtkOverlay` + `GtkGLArea` compositing beneath WebKitGTK 4.1 on Wayland. astroAnime is implemented independently with original branding, UI, and Android modules.

---

## Desktop Runtime & Build Dependencies

- **Tauri 2** (`tauri`, `@tauri-apps/api`, `@tauri-apps/plugin-dialog`, `@tauri-apps/plugin-opener`) — MIT / Apache-2.0 (`https://tauri.app`)
- **React & React DOM** (`19.1.x`) — MIT (`https://react.dev`)
- **Vite** (`6.x`) — MIT (`https://vite.dev`)
- **Tailwind CSS** (`4.x`) — MIT (`https://tailwindcss.com`)
- **Lucide Icons** (`lucide-react`) — ISC (`https://lucide.dev`) — Locally bundled vector icons
- **TypeScript** (`5.8.x`) — Apache-2.0 (`https://www.typescriptlang.org`)
- **libmpv** (System dynamic library `/usr/lib64/libmpv.so.2`, dynamically loaded at runtime via `libloading`; not bundled in the RPM) — LGPL-2.1-or-later / GPL-2.0-or-later depending on system build (`https://mpv.io`)
- **SQLite / rusqlite** (`rusqlite` with `bundled` SQLite) — Public Domain (SQLite) / MIT (`rusqlite`)
- **Rust Ecosystem Crates:** `tokio`, `serde`, `serde_json`, `reqwest`, `chrono`, `thiserror`, `tracing`, `tracing-subscriber`, `uuid`, `keyring`, `libloading`, `base64`, `url`, `gtk` (`gtk-rs`), `webkit2gtk`, `gdk`, `glib`, `libc`, `tempfile` — MIT / Apache-2.0 (see `desktop/Cargo.lock` for exact versions)

---

## Android Dependencies

- **Kotlin, Kotlinx Coroutines, Kotlinx Serialization** — Apache-2.0 (`https://kotlinlang.org`)
- **AndroidX Jetpack Compose, Material 3, Compose for TV (`androidx.tv:tv-material`)** — Apache-2.0 (`https://developer.android.com/jetpack`)
- **AndroidX Media3 (`media3-exoplayer`, `media3-exoplayer-hls`, `media3-exoplayer-dash`, `media3-ui`, `media3-datasource-okhttp`, `media3-session`)** — Apache-2.0 (`https://developer.android.com/media/media3`)
- **AndroidX Room, Core KTX, Activity Compose, Lifecycle, Security Crypto (`EncryptedSharedPreferences`)** — Apache-2.0
- **OkHttp** (`4.12.0`) — Apache-2.0 (`https://square.github.io/okhttp/`)
- **Coil** (`2.7.0`) — Apache-2.0 (`https://coil-kt.github.io/coil/`)
- **ZXing Core** (`3.5.3`) — Apache-2.0 (`https://github.com/zxing/zxing`) — Used offline on Android TV About screen to render a local QR code
- **Gradle Wrapper** (`8.11.1`, `gradle-wrapper.jar` verified against official SHA-256 `2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046`) — Apache-2.0 (`https://gradle.org`)

---

## Optional External Services

astroAnime does not redistribute third-party media or operate any streaming server. All online integrations are optional, user-initiated, and governed by each service's independent terms and policies:

- **AniList GraphQL API** (`https://graphql.anilist.co`) — Anime metadata catalogue
- **AniSkip API v2** (`https://api.aniskip.com`) — Community intro/ending skip timestamps
- **AniLiberty API v1** (`https://aniliberty.top/api/v1`) — Russian-dubbed anime metadata and HLS streams
- **AnimeVost API v1** (`https://api.animevost.org/v1`) — Russian-dubbed anime catalogue and HTTPS MP4 streams
- **AniZone** (`https://anizone.to`) and **Zoko** (`https://zokoanime.video`) — Optional third-party stream resolvers (see `docs/PROVIDERS.md`)
- **Jellyfin** (`https://jellyfin.org`, GPL-2.0 server) — User self-hosted media server integration
- **Internet Archive** (`https://archive.org`) — Optional public-domain / Creative Commons archive
