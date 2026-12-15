# External Services & Provider Architecture

astroAnime decouples catalogue metadata from streaming resolution and supports local files, self-hosted media servers, and optional online integrations. All external network calls are routed through `PrivacyGate` and are completely disabled when **Offline Mode** is enabled.

---

## 1. Metadata & Skip Timestamp Services

| Service | Protocol / Endpoint | Purpose | Control |
|---|---|---|---|
| **AniList** | `https://graphql.anilist.co` | Public anime discovery, search, localized titles, episode counts, cover artwork | Toggle **Online Metadata** / **Remote Artwork** or enable Offline Mode |
| **AniSkip v2** | `https://api.aniskip.com` | Community opening/ending skip intervals by MAL ID and episode number | Toggle **Skip Timestamps** or set OP/ED skip modes to **Disabled** |

---

## 2. Streaming & Media Sources

| Source | Languages / Formats | Notes |
|---|---|---|
| **Local Media** | Any embedded/external audio & subtitle tracks (MKV/MP4/SRT/ASS/VTT) | 100% offline; Desktop folder scan or Android SAF `OpenDocument` |
| **Jellyfin (Self-Hosted)** | User server tracks & HLS/direct streams | Credentials stored in Linux Secret Service / Android Keystore; never contacts third parties |
| **Direct Authorized URL** | HLS / DASH / MP4 | Plays user-supplied stream URLs directly |
| **AniLiberty API v1** | Russian Dub (`ru`), HLS (`480p`–`1080p`) | Official REST v1 API (`https://aniliberty.top/api/v1`); supports Strict Source Lock |
| **AnimeVost API v1** | Russian Dub (`ru`), HTTPS MP4 (`480p`/`720p`) | REST v1 API (`https://api.animevost.org/v1`); stream URLs automatically upgraded to `https://video.animetop.info` and checked via `HEAD` |
| **AniZone** | Japanese (`ja`) / English Dub (`en`), demuxed HLS & `.ass` subtitles | Optional third-party stream resolver (`https://anizone.to`) |
| **Zoko** | Japanese (`ja`) / English Dub (`en`), HLS & `.vtt` subtitles | Optional MAL-mapped resolver (`https://zokoanime.video`); validates `default_audio` and demuxed tracks to prevent SUB/DUB reversal |

---

## 3. Canonical Matching & Audio Correctness

- **Sequel & Season Isolation:** `TitleMatcher` / `title_match.rs` enforces MAL ID equality when available, canonical sequel/season/OVA/movie token boundaries (preventing cross-contamination such as *Naruto* vs. *Naruto: Shippuuden*), release-year tolerance, and non-regular episode label filtering.
- **No Silent Language Swapping:** Canonical codes (`ja`, `en`, `ru`) are normalized consistently; generic `"dub"` labels without provider-specific evidence are never assumed to be English. If a requested language is unavailable on a locked source, astroAnime informs the user and offers explicit alternatives rather than silently substituting another language.

---

## 4. Terms & Responsibility Notice

astroAnime does not host media files, operate streaming servers, bypass DRM/paywalls, or circumvent anti-bot challenges. Third-party services integrated as optional resolvers are independent external platforms subject to their own terms of service, regional availability, and legal restrictions. Users are responsible for complying with applicable laws and service terms in their jurisdiction.
