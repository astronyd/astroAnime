# External Services & Provider Architecture

astroAnime decouples catalogue metadata from video playback and supports local media files, self-hosted Jellyfin servers, direct URLs, and optional online integrations. Every outbound request routes through `PrivacyGate` and is completely blocked when **Offline Mode** is enabled.

---

## 1. Separation of Concerns

When evaluating astroAnime's integrations, five distinct boundaries apply:

1. **Application Source Code Licensing:** astroAnime's original code is licensed under the [MIT License](../LICENSE).
2. **Third-Party API & Service Terms:** External APIs and resolvers remain independent third-party services governed by their own terms of use and rate limits.
3. **Media Redistribution Rights:** astroAnime does **not** bundle, host, mirror, or redistribute copyrighted episodes, subtitles, or promotional artwork.
4. **User-Provided Playback:** Local files, self-hosted Jellyfin servers, and user-entered direct stream URLs involve zero third-party anime streaming services.
5. **Metadata & Dynamic Artwork:** Cover images and descriptions loaded from metadata APIs at runtime belong to their respective rights holders and can be disabled via **Remote Artwork** or **Offline Mode**.

---

## 2. Service Classification & Provenance

| Service | Category | Endpoint | API / Terms Provenance | Control |
|---|---|---|---|---|
| **Local Media** | Local Files | Local FS / Android SAF | 100% offline, user-owned files | Always available offline |
| **Jellyfin** | Self-Hosted | User-configured URL | Official Jellyfin REST OpenAPI (`GPL-2.0` server, user-hosted) | Opt-in (disabled until user enters server URL) |
| **Direct Stream URL** | User-Supplied | User-entered URL | User-supplied authorized HLS/DASH/MP4 stream | User-initiated only |
| **AniList** | Metadata | `https://graphql.anilist.co` (+ `https://s4.anilist.co`) | Official documented public GraphQL API; free for non-commercial open-source use (rate-limited; attribution provided in `ATTRIBUTIONS.md`) | Toggle **Online Metadata** / **Remote Artwork** or Offline Mode |
| **AniSkip v2** | Skip Timestamps | `https://api.aniskip.com` | Public open-source community timestamp REST API (receives only MAL ID + episode number) | Toggle **Skip Timestamps** or set OP/ED skip modes to **Disabled** |
| **AniLiberty** | Third-Party Resolver (`RU DUB`) | `https://aniliberty.top/api/v1` | Community-maintained public REST v1 API (no formal corporate ToS; community non-commercial/attribution norms; subject to regional copyright laws) | Per-provider toggle + Strict Source Lock |
| **AnimeVost** | Third-Party Resolver (`RU DUB`) | `https://api.animevost.org/v1` + `https://video.animetop.info` | Unofficial community REST endpoint without formal public developer ToS; MP4 URLs upgraded to HTTPS and checked via `HEAD` | Per-provider toggle + Strict Source Lock |
| **AniZone** | Third-Party Resolver (`SUB`/`ENG DUB`) | `https://anizone.to` | Unofficial third-party web streaming resolver (no formal developer API license; no DRM or anti-bot circumvention) | Per-provider toggle + Strict Source Lock |
| **Zoko** | Third-Party Resolver (`SUB`/`ENG DUB`) | `https://zokoanime.video` | Unofficial MAL-mapped third-party resolver (no formal developer API license; validates `default_audio` and demuxed HLS audio tracks) | Per-provider toggle + Strict Source Lock |

---

## 3. Important Compliance & Usage Notice

- astroAnime never bypasses DRM, paywalls, authentication gates, or anti-bot/Cloudflare challenges, and embeds zero private third-party API keys or extracted cookies.
- A documentation notice is **not** legal clearance for third-party streaming endpoints. Third-party resolvers (`AniZone`, `Zoko`, `AniLiberty`, `AnimeVost`) are independent external websites whose legal status, availability, and terms vary by jurisdiction.
- Users who want strictly local or self-hosted operation can disable any or all third-party streaming providers inside **Settings -> Privacy & Network** or enable **Offline Mode** / **Strict Source Locking** (for example, locking exclusively to self-hosted Jellyfin).

---

## 4. Canonical Matching & Audio Correctness

- **Sequel & Season Isolation:** `TitleMatcher` / `title_match.rs` validates MAL IDs when present, enforces canonical sequel/season/OVA/movie boundaries (e.g., separating *Naruto* from *Naruto: Shippuuden*), checks release-year tolerances, and filters non-regular special/OVA labels.
- **No Silent Language Swapping:** Canonical audio codes (`ja`, `en`, `ru`) are strictly enforced; generic `"dub"` labels without provider context are never assumed to be English. When a requested language is unavailable on a locked source, astroAnime notifies the user rather than silently substituting another language.
