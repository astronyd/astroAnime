# astroAnime Architecture

## 1. Core Architectural Principles

1. **Privacy by Construction:** Every outbound HTTP request on Desktop (Rust `PrivacyGate`) and Android (Kotlin `PrivacyGate` + `PrivacyNetworkInterceptor`) passes through centralized enforcement. Offline Mode hard-blocks all network traffic across metadata, streaming providers, skip timestamps, remote artwork, and downloads.
2. **Transport Security:** Default-deny cleartext (`usesCleartextTraffic="false"` on Android; default-deny in Rust `PrivacyGate`), bounded redirect validation (max 5 hops), `HTTPS -> HTTP` downgrade blocking, and cross-host credential header stripping.
3. **Clear Module Boundaries:**
   - **Metadata Layer** (`AniListClient`, `AniSkipClient`) is decoupled from **Streaming Providers**.
   - **Canonical Matching & Preferences** (`TitleMatcher` / `title_match.rs`, `PreferenceResolver` / `preferences.rs`, `AudioLanguageNormalizer`) share consistent rules across Desktop and Android.
   - **Playback Layer** (`astro-mpv` dynamic `libmpv.so.2` on Desktop; `AstroExoController` / Media3 ExoPlayer on Android) accepts normalized playback requests with explicit audio/subtitle preferences, headers, and resume timestamps.
   - **Persistence Layer** (SQLite via `rusqlite` on Desktop; Room SQLite on Android) stores personal library, watch history, progress, settings, per-anime overrides, and local caches, with schema-versioned transactional JSON backup/restore.

---

## 2. Repository Layout

```text
astroAnime/
├── desktop/
│   ├── crates/
│   │   ├── astro-core/      # Models, PrivacyGate, SQLite DB, AniList, AniSkip,
│   │   │                    # TitleMatcher, PreferenceResolver, ProviderPerfTracker,
│   │   │                    # Providers (AniZone, Zoko, AniLiberty, AnimeVost, Jellyfin, Direct),
│   │   │                    # Local media scanner, Downloads, JSON backup/restore
│   │   └── astro-mpv/       # Safe Rust wrapper + dynamic FFI over system libmpv.so.2
│   ├── src-tauri/           # Tauri 2 desktop shell, Linux GtkOverlay+GtkGLArea video surface,
│   │                        # capability-aware hwdec, OS Secret Service keyring, RPM config
│   └── src/                 # React 19 + strict TypeScript + Vite + Tailwind CSS v4 frontend
├── android/
│   ├── core/                # Shared Kotlin models, PrivacyGate, TitleMatcher, PreferenceResolver,
│   │                        # ProviderPerfTracker, LocalDiagnostics, AstroBackupPayload, EN/RU strings
│   ├── database/            # Room database, DAOs, transactional JSON backup/restore & file helpers
│   ├── network/             # OkHttp client, PrivacyNetworkInterceptor, Android Keystore store
│   ├── providers/           # AniList, AniSkip, AniZone, Zoko, AniLiberty, AnimeVost, Jellyfin, coordinator
│   ├── player/              # AndroidX Media3 ExoPlayer controller, track selection, audio health checks
│   ├── designsystem/        # Material 3 dark theme, AstroLogo, CreatorSignature
│   ├── mobile/              # Adaptive Phone & Tablet Compose app (io.github.astronyd.astroanime)
│   └── tv/                  # Dedicated Compose for TV app (io.github.astronyd.astroanime.tv)
├── shared/contracts/        # JSON schemas (backup-v1, sync-v1)
├── scripts/                 # Portable build, test, media-fixture, privacy-audit, local signing scripts
└── docs/                    # Architecture, Building, Providers, Troubleshooting
```

---

## 3. Desktop Video Pipeline (Fedora Linux / Wayland)

- `astro-mpv` dynamically loads system `libmpv.so.2` via `libloading` (requiring only `mpv-libs` at runtime—no bundled FFmpeg/mpv binaries).
- `vo=libmpv` renders through mpv's OpenGL Render API into a `GtkGLArea` layered beneath Tauri's transparent WebKitGTK 4.1 webview inside a `GtkOverlay`.
- **Safe Initialization:** Sets `LC_NUMERIC=C` before `mpv_create`, verifies OpenGL framebuffer completeness and non-zero viewports before rendering, clamps subtitle margin properties cleanly, and avoids probing CUDA/unsupported VAAPI decoders on Mesa/Nouveau systems unless explicitly requested.
- **Audio Reconciliation:** Enforces canonical `desired_audio_lang` on `FileLoaded` and `track-list` events so embedded tracks never default silently to the wrong language.

---

## 4. Android Architecture (Mobile, Tablet & TV)

- **Shared Modules:** `:core`, `:database`, `:network`, `:providers`, `:player`, and `:designsystem` are shared between `:mobile` and `:tv`.
- **Mobile & Tablet (`:mobile`):** Adaptive layouts switching between compact bottom navigation (phones) and persistent navigation rail, multi-column grids, and split-view details (tablets), plus picture-in-picture and orientation-preserving playback.
- **Android TV / Google TV (`:tv`):** Dedicated Leanback interface (`LEANBACK_LAUNCHER`, touchscreen not required) with collapsible D-pad rail, focus scaling/rings, remote-accessible player drawers (Sources, Audio, Subtitles, Quality, Episodes, Speed), and offline QR code generation (`ZXing`) on the About screen.
