# Third-Party Notices & Open-Source Licenses

astroAnime (`Copyright (c) 2026 Justin`, [MIT License](LICENSE)) incorporates or interacts with the open-source components listed below. Dependencies are separated by how they are actually distributed: **runtime bundled**, **dynamically linked system libraries**, **build/development-only**, and **test-only**.

> **Note:** Cargo workspace metadata (`desktop/Cargo.lock`) resolves `514` external crate entries across all targets and build scripts (including Windows/macOS conditional crates and build-time proc-macros). Not all entries in `Cargo.lock` are compiled into the Linux `x86_64` RPM binary.

---

## 1. Desktop Linux — Runtime Bundled Dependencies

### Rust Crates (Compiled into `astroanime-desktop`)
- **Tauri 2** (`tauri 2.13.1`, `tauri-plugin-dialog 2.9.0`, `tauri-plugin-opener 2.7.3`) — `Apache-2.0 OR MIT` (`https://tauri.app`)
- **Tokio** (`tokio 1.54.2`, `futures-util 0.3.34`) — `MIT` / `MIT OR Apache-2.0`
- **Reqwest & Hyper** (`reqwest 0.13.5`) — `MIT OR Apache-2.0`
- **Rusqlite & Bundled SQLite** (`rusqlite 0.40.2`, `libsqlite3-sys 0.38.2`) — `MIT` (`rusqlite`) + `Public Domain` (SQLite)
- **Serde & Serde JSON** (`serde 1.0.230`, `serde_json 1.0.157`) — `MIT OR Apache-2.0`
- **GTK3 Bindings** (`gtk 0.19.0`, `gdk`, `glib`) — `MIT` (`https://gtk-rs.org`)
- **Libloading** (`libloading 0.8.9`) — `ISC`
- **Keyring / Secret Service** (`keyring 3.6.3`, `zbus 5.19.0`) — `MIT OR Apache-2.0`
- **Utilities:** `chrono 0.4.46`, `regex 1.13.2`, `url 2.5.9`, `uuid 1.29.3`, `sha2 0.10.9`, `base64 0.23.1`, `hex 0.4.3`, `dirs 6.0.0`, `thiserror 2.0.21`, `tracing 0.1.45`, `tracing-subscriber 0.3.24`, `walkdir 2.5.1`, `libc 0.2.191` — Permissive (`MIT`, `Apache-2.0`, `Unlicense/MIT`)
- **Transitive Weak-Copyleft Crates (`MPL-2.0`):** `cssparser 0.38.0`, `cssparser-macros 0.7.1`, `dtoa-short 0.3.5`, `option-ext 0.2.0`, `selectors 0.41.0` (pulled in unmodified via `tauri` / `dirs`; source available via `https://crates.io`; combined unmodified under MPL-2.0 Larger Work terms).
- **Zero GPL or AGPL Rust crates** are present in `desktop/Cargo.lock`.

### Frontend Libraries (Bundled into Desktop Web Assets)
- **React & React DOM** (`19.3.1`) — `MIT` (`https://react.dev`)
- **Tauri JS Bindings** (`@tauri-apps/api 2.13.0`, `@tauri-apps/plugin-dialog 2.9.0`, `@tauri-apps/plugin-opener 2.7.3`) — `Apache-2.0 OR MIT`
- **Lucide React Icons** (`0.511.0`) — `ISC` (`https://lucide.dev`)

---

## 2. Desktop Linux — Dynamically Linked System Libraries (NOT Bundled)

The Fedora RPM declares standard OS package dependencies (`Requires`) and does **not** bundle these shared libraries:
- **`mpv-libs` (`/usr/lib64/libmpv.so.2`)** — Dynamically loaded at runtime via `dlopen`/`libloading`. `libmpv` is licensed under `LGPL-2.1-or-later` or `GPL-2.0-or-later` depending on the distribution's build configuration. astroAnime's `MIT` license is compatible with both `LGPL-2.1+` and `GPL-2.0+`.
- **GTK3 (`gtk3`), WebKitGTK (`webkit2gtk4.1`), EGL (`libglvnd-egl`), D-Bus (`dbus-libs`)** — System libraries provided by Fedora Linux (`LGPL-2.1` / `BSD` / `MIT`).

---

## 3. Android Mobile, Tablet & TV — Runtime Bundled Dependencies

All runtime Android dependencies are licensed under **Apache License 2.0 (`Apache-2.0`)**:
- **Kotlin Standard Library, Coroutines (`1.9.0`), Serialization (`1.7.3`)** — JetBrains (`Apache-2.0`)
- **AndroidX Jetpack Compose (`BOM 2025.01.00`), Material 3, Material Icons Extended** — Google (`Apache-2.0`)
- **AndroidX Compose for TV (`androidx.tv:tv-material 1.0.0`)** — Google (`Apache-2.0`)
- **AndroidX Media3 (`1.5.1`: ExoPlayer, HLS, DASH, OkHttp DataSource, UI, MediaSession)** — Google (`Apache-2.0`)
- **AndroidX Room (`2.6.1`), Core KTX (`1.15.0`), Activity Compose (`1.10.0`), Lifecycle (`2.8.7`), Security Crypto (`1.1.0-alpha06`)** — Google (`Apache-2.0`)
- **OkHttp (`4.12.0`)** — Square (`Apache-2.0`)
- **Coil (`2.7.0`)** — Coil Contributors (`Apache-2.0`)
- **ZXing Core (`3.5.3`)** — ZXing Authors (`Apache-2.0`, offline QR rendering on Android TV About screen)

---

## 4. Build-Time & Test-Only Dependencies (Not Shipped in Application Binaries)

- **Build Toolchains:** Rust/Cargo, Tauri CLI (`2.13.1`, `Apache-2.0 OR MIT`), Vite (`6.4.6`, `MIT`), TypeScript (`5.9.3`, `Apache-2.0`), Tailwind CSS (`4.3.5`, `MIT`, uses build-time `lightningcss 1.33.0` under `MPL-2.0`), Android Gradle Plugin (`8.7.3`, `Apache-2.0`), KSP (`2.0.21-1.0.27`, `Apache-2.0`), Gradle Wrapper (`8.11.1`, `Apache-2.0`, `gradle-wrapper.jar` SHA-256 `2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046`).
- **Test-Only Dependencies:** `junit:junit 4.13.2` (`EPL-1.0`, `testImplementation` only), Rust `tempfile 3.27.0` (`MIT OR Apache-2.0`), optional local `ffmpeg` CLI (`scripts/generate-test-media.sh`, not bundled or linked).

---

## 5. Architectural Reference

- **Anilili Desktop (`sanilili/desktoprepo1`, commit `e1c84dbbe9ddcd78a68d3431a9f97f8603eeafcd`)** — `MIT No Attribution (MIT-0)`, Copyright 2026 `sanilili`. See [ATTRIBUTIONS.md](ATTRIBUTIONS.md).
