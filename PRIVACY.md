# astroAnime Privacy Policy & Network Transparency

**Privacy is an architectural invariant of astroAnime.** This document accurately describes what data stays on your device, what network controls exist in code, and every optional external service astroAnime can contact when you use online features.

---

## 1. What astroAnime Does Not Do

Verified in source code and automated privacy regression tests (`scripts/privacy-audit.sh`, Rust `privacy::tests`, Android `CorePrivacyAndFallbackTest`):

- **No telemetry or analytics:** Zero usage statistics, viewing-duration pings, session analytics, Firebase, Google Analytics, Mixpanel, Amplitude, or Crashlytics/Sentry SDKs.
- **No tracking identifiers:** Never reads or hashes machine IDs, hardware serial numbers, MAC addresses, Android Advertising IDs (`AD_ID`), or persistent installation UUIDs.
- **No advertising SDKs or remote configuration services.**
- **No mandatory accounts and no developer-operated backend.**
- **No automatic application update checks or automatic provider downloads.**
- **No external font or icon CDNs:** Fonts and UI icons are bundled locally.
- **No background disk scanning:** Local files are only accessed inside directories or document URIs you explicitly select.

---

## 2. Local Data Storage

All user data is stored locally on your device:

| Data Category | Desktop Linux | Android Mobile / Tablet / TV |
|---|---|---|
| Library, Favorites, Ratings, Notes, Watch History, Playback Progress, Search History, Metadata Cache, Preferences | Local SQLite (`~/.local/share/io.github.astronyd.astroanime/astroanime.db`) | Local Room SQLite (`astroanime.db`; `android:allowBackup="false"` disables cloud backup) |
| Optional Jellyfin Credentials / Access Token | OS Secret Service (`keyring` crate) | Android Keystore (`EncryptedSharedPreferences`, AES-256-GCM) |
| Local JSON Backup / Restore | User-chosen JSON file | User-chosen SAF document URI or local `Download/astroAnime/` JSON file (credentials, tokens, signed stream URLs, and diagnostics excluded) |
| Local Diagnostics | Bounded in-memory log with automatic redaction | Bounded in-memory `LocalDiagnostics` ring buffer with automatic redaction (`Authorization`, `X-Emby-Token`, `Cookie`, `api_key`, `token` query params) |
| Provider Performance Statistics | In-memory / local rolling latency & failure counts (`provider_stats.rs`, resettable in Settings, never transmitted) | In-memory rolling latency & failure counts (`ProviderPerfTracker`, resettable in Settings, never transmitted) |

You can clear caches, watch history, search history, or wipe all local data directly inside **Settings -> Privacy & Network**.

---

## 3. Network Controls & Transport Security

Every outbound HTTP request on both Desktop (`PrivacyGate` in Rust) and Android (`PrivacyGate` + `PrivacyNetworkInterceptor` in OkHttp/Media3) passes through centralized enforcement:

- **Offline Mode:** Single toggle hard-blocks all outbound requests across metadata, streaming providers, skip timestamps, remote artwork, and downloads.
- **Per-Feature Permissions:** Independently toggle Online Metadata, Online Streaming, Skip Timestamps, Remote Artwork, and Downloads.
- **Per-Provider Controls & Strict Source Locking:** Enable/disable individual providers or lock playback to a single provider (`Selected Source Only`) so unrelated providers are never contacted during playback resolution.
- **Optional Next-Episode Preloading:** Controlled via Settings (`Preload Next Episode` and `Wi-Fi Only` on Android) and disabled when Offline Mode is active.
- **Default-Deny Cleartext & Redirect Hardening:**
  - Public `http://` requests are blocked by default (`usesCleartextTraffic="false"` and `<base-config cleartextTrafficPermitted="false">` on Android; default-deny in Rust `PrivacyGate`).
  - `HTTPS -> HTTP` redirect downgrades are blocked (bounded max 5 redirect hops).
  - Sensitive headers (`Authorization`, `X-Emby-Token`, `X-Emby-Authorization`, `Cookie`, `token`) are stripped on cross-host redirects and refused over non-local HTTP.
  - **Local HTTP Limitation:** Self-hosted Jellyfin over plain HTTP is permitted only on local/private hosts (`localhost`, `127.0.0.1`, `::1`, `.local`, `.lan`, `.home.arpa`, and RFC1918 LAN IPs on Desktop; Android OS restricts cleartext XML exemptions to named local hosts rather than CIDR ranges). Traffic sent over unencrypted LAN HTTP is readable on your local network; use HTTPS whenever possible.

---

## 4. Complete External Services Inventory

When Offline Mode is **off** and you actively use online features, astroAnime contacts only the services relevant to your action. **External services are independent third parties governed by their own privacy policies and server logs—astroAnime cannot control what a third-party server logs once contacted.**

| Service / Host | When Contacted | Why Contacted | Data Transmitted | Optional? | How to Disable |
|---|---|---|---|---|---|
| **AniList** (`https://graphql.anilist.co`, artwork `https://s4.anilist.co`) | Browsing Home/Discover, searching titles, loading anime details | Fetch anime metadata, localized titles, episode counts, and cover/banner artwork | Standard HTTP headers (`astroAnime/<version>`), search query, AniList media IDs, your IP address | Yes | Enable Offline Mode or disable **Online Metadata** / **Remote Artwork** in Settings |
| **AniSkip** (`https://api.aniskip.com`) | Starting playback of an episode with a MAL ID while OP or ED skip mode is enabled | Look up community-contributed opening/ending skip timestamps | MAL ID, episode number, episode length (optional), your IP address | Yes | Disable **Skip Timestamps** or set Opening & Ending skip modes to **Disabled** |
| **AniZone** (`https://anizone.to` + resolved HLS/subtitle CDNs) | Opening episode details or playing SUB/ENG DUB when AniZone is enabled and not excluded by Strict Source Lock | Resolve episode list, HLS master playlists, and subtitle files | Anime title query, episode slug/number, your IP address | Yes | Disable `anizone` provider or lock another provider in Settings |
| **Zoko** (`https://zokoanime.video` + resolved HLS/subtitle CDNs) | Opening episode details or playing SUB/ENG DUB when Zoko is enabled and not excluded by Strict Source Lock | Resolve MAL-mapped streams, HLS playlists, and VTT subtitles | MAL ID, episode number, `Referer: https://zokoanime.video/`, your IP address | Yes | Disable `zoko` provider or lock another provider in Settings |
| **AniLiberty** (`https://aniliberty.top` + resolved HLS/artwork CDNs) | Opening episode details or playing RU DUB when AniLiberty is enabled and not excluded by Strict Source Lock | Resolve Russian-dubbed releases, episode metadata, and HLS streams | Anime title query, release ID, your IP address | Yes | Disable `aniliberty` provider or lock another provider in Settings |
| **AnimeVost** (`https://api.animevost.org` + HTTPS media host `https://video.animetop.info`) | Opening episode details or playing RU DUB when AnimeVost is enabled and not excluded by Strict Source Lock | Search Russian-dubbed catalogue, fetch playlist, verify MP4 reachability (`HEAD`), and stream MP4 over HTTPS | Anime title query, release ID, your IP address | Yes | Disable `animevost` provider or lock another provider in Settings |
| **Jellyfin** (User-configured server URL) | Only when you configure and query your own Jellyfin server | Authenticate (if enabled), browse your library, and stream your personal media | Your server API requests and Jellyfin access token (sent exclusively to your configured server) | Yes | Do not configure a Jellyfin URL or disable `jellyfin` provider |
| **Direct Stream URLs** (User-supplied URL) | Only when you explicitly paste and play a direct media URL | Play an authorized HLS/DASH/MP4 stream | Request to the exact URL you entered | Yes | Do not use Direct URL playback |
| **Internet Archive** (`https://archive.org`) | Only if explicitly opened/referenced by user media or permitted artwork CSP (`img-src` on Desktop) | Public-domain / Creative Commons media access | Request to `archive.org` when explicitly used | Yes | Not queried automatically during standard discovery or streaming |
| **GitHub Profile Link** (`https://github.com/astronyd`) | Only when you explicitly click **Justin** in the UI or scan the local offline QR code on Android TV | Open the creator's GitHub profile in your external browser | Handled entirely by your system browser; never fetched automatically by astroAnime | Yes | Never contacted unless clicked |

---

## 5. Honest Scope Statement

- astroAnime protects your privacy on the client side by eliminating telemetry, ads, trackers, background pings, and cloud sync.
- Whenever you choose to stream video or fetch metadata from any external server, your network IP address and the requested title/media URL are inherently visible to that server and your ISP/network operator. If you require zero external network exposure, enable **Offline Mode** and use **Local Media**.
