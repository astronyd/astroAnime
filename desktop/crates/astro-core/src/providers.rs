//! Unified extensible streaming provider engine with language-preserving fallback.
//!
//! Supported providers (plain HTTP, zero telemetry, zero DRM/anti-bot bypass):
//! 1. `anizone` (`https://anizone.to`) — Multi-audio HLS master (Japanese SUB + English ENG DUB,
//!    360p/720p/1080p) + multi-language ASS subtitles (English, Russian, etc.)
//! 2. `aniliberty` (`https://aniliberty.top/api/v1`) — Official API v1; RU DUB (480p/720p/1080p HLS)
//! 3. `jellyfin` (user self-hosted server) — Multi-audio (JA/EN/RU) & embedded/external subtitles
//! 4. `direct_url` — User-provided authorized HLS / DASH / MP4 URLs

use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;
use std::time::{Duration, Instant};

use base64::Engine as _;
use reqwest::Client;
use serde_json::Value;
use thiserror::Error;
use tokio::sync::{Mutex, watch};
use url::Url;

use crate::animevost::AnimeVostClient;
use crate::models::{
    AudioMode, EpisodeStream, ExternalSubtitle, JellyfinConfig, ProviderEpisode, ProviderHealth,
    ResolvedServer, SkipInterval,
};
use crate::preferences::{
    EffectivePlaybackPreferences, PreferredSourcePolicy, ServerSelectionOutcome,
    matches_canonical, normalize_audio_language, select_server_and_stream,
};
use crate::privacy::{NetworkFeature, PrivacyError, PrivacyGate, is_allowed_local_cleartext_host, redact_url};
use crate::provider_stats::ProviderPerfTracker;
use crate::title_match::{is_non_regular_episode_label, score_candidate_match};

pub const ANIZONE_BASE: &str = "https://anizone.to";
pub const ZOKO_BASE: &str = "https://zokoanime.video";
pub const ANILIBERTY_BASE: &str = "https://aniliberty.top/api/v1";
const ZOKO_KEY: &[u8] = b"otaku-embed-v1";

#[derive(Debug, Error)]
pub enum ProviderError {
    #[error(transparent)]
    Privacy(#[from] PrivacyError),
    #[error("HTTP error: {0}")]
    Http(#[from] reqwest::Error),
    #[error("provider '{provider}' returned status {status}")]
    HttpStatus { provider: String, status: u16 },
    #[error("provider '{provider}' failed: {message}")]
    Failed { provider: String, message: String },
    #[error("no matching stream found for requested audio mode '{0}'")]
    NoMatch(String),
}

#[derive(Debug, Clone)]
pub struct AniZoneMatch {
    pub slug: String,
    pub main_title: String,
    pub episode_count: Option<i32>,
}

type TimedCache<T> = Arc<Mutex<BTreeMap<String, (Instant, T)>>>;
type InflightMap<T> = Arc<Mutex<BTreeMap<String, watch::Receiver<Option<T>>>>>;

const MATCH_CACHE_TTL: Duration = Duration::from_secs(15 * 60);
const EPISODE_CACHE_TTL: Duration = Duration::from_secs(3 * 60);
const PROVIDER_TIMEOUT: Duration = Duration::from_secs(6);

#[derive(Clone)]
pub struct ProviderEngine {
    http: Client,
    privacy: PrivacyGate,
    perf: ProviderPerfTracker,
    animevost: AnimeVostClient,
    az_match_cache: TimedCache<Option<AniZoneMatch>>,
    al_ep_cache: TimedCache<Vec<ProviderEpisode>>,
    av_ep_cache: TimedCache<Vec<ProviderEpisode>>,
    ep_list_cache: TimedCache<Vec<ProviderEpisode>>,
    server_cache: TimedCache<Vec<ResolvedServer>>,
    inflight_ep_lists: InflightMap<Vec<ProviderEpisode>>,
    inflight_servers: InflightMap<Vec<ResolvedServer>>,
}

impl ProviderEngine {
    pub fn new(privacy: PrivacyGate, perf: ProviderPerfTracker) -> Self {
        let redirect_policy = reqwest::redirect::Policy::custom(|attempt| {
            if attempt.previous().len() >= 5 {
                return attempt.stop();
            }
            if let Some(prev) = attempt.previous().last() {
                if prev.scheme() == "https" && attempt.url().scheme() == "http" {
                    return attempt.error("blocked insecure HTTPS to HTTP redirect");
                }
            }
            if attempt.url().scheme() == "http" {
                let host = attempt.url().host_str().unwrap_or("");
                if !is_allowed_local_cleartext_host(host) {
                    return attempt.error("blocked redirect to non-local HTTP URL");
                }
            }
            attempt.follow()
        });
        let http = Client::builder()
            .user_agent(concat!("astroAnime/", env!("CARGO_PKG_VERSION")))
            .redirect(redirect_policy)
            .connect_timeout(Duration::from_secs(6))
            .timeout(Duration::from_secs(10))
            .pool_max_idle_per_host(10)
            .build()
            .expect("reqwest client");
        let animevost = AnimeVostClient::new(http.clone(), privacy.clone());
        Self {
            http,
            privacy,
            perf,
            animevost,
            az_match_cache: Arc::new(Mutex::new(BTreeMap::new())),
            al_ep_cache: Arc::new(Mutex::new(BTreeMap::new())),
            av_ep_cache: Arc::new(Mutex::new(BTreeMap::new())),
            ep_list_cache: Arc::new(Mutex::new(BTreeMap::new())),
            server_cache: Arc::new(Mutex::new(BTreeMap::new())),
            inflight_ep_lists: Arc::new(Mutex::new(BTreeMap::new())),
            inflight_servers: Arc::new(Mutex::new(BTreeMap::new())),
        }
    }

    pub fn clear_caches(&self) {
        if let Ok(mut g) = self.az_match_cache.try_lock() {
            g.clear();
        }
        if let Ok(mut g) = self.al_ep_cache.try_lock() {
            g.clear();
        }
        if let Ok(mut g) = self.av_ep_cache.try_lock() {
            g.clear();
        }
        if let Ok(mut g) = self.ep_list_cache.try_lock() {
            g.clear();
        }
        if let Ok(mut g) = self.server_cache.try_lock() {
            g.clear();
        }
    }

    /// Run on-demand concurrent health checks for all configured providers.
    pub async fn health_check(&self, jellyfin: Option<&JellyfinConfig>) -> Vec<ProviderHealth> {
        let policy = self.privacy.policy();

        let probe = |pid: &'static str, url: String| {
            let enabled = policy.enabled_providers.get(pid).copied().unwrap_or(true);
            async move {
                if !enabled || policy.offline_mode {
                    (
                        enabled,
                        false,
                        None,
                        if policy.offline_mode {
                            "Offline mode active".to_owned()
                        } else {
                            "Disabled".to_owned()
                        },
                    )
                } else {
                    let (r, l, n) = self.probe_url(NetworkFeature::Streaming, pid, &url).await;
                    (enabled, r, l, n)
                }
            }
        };

        let jf_fut = async {
            let jf_enabled = policy.enabled_providers.get("jellyfin").copied().unwrap_or(true);
            match jellyfin {
                Some(cfg) if !cfg.server_url.trim().is_empty() && jf_enabled && !policy.offline_mode => {
                    let url = format!("{}/System/Info/Public", cfg.server_url.trim_end_matches('/'));
                    let (r, l, n) = self.probe_url(NetworkFeature::Streaming, "jellyfin", &url).await;
                    (jf_enabled, r, l, n)
                }
                _ => (jf_enabled, false, None, "Not configured".to_owned()),
            }
        };

        let (az, zk, al, av, jf) = tokio::join!(
            probe("anizone", format!("{ANIZONE_BASE}/anime?search=Frieren")),
            probe("zoko", format!("{ZOKO_BASE}/stream/mal/1735/1/sub")),
            probe("aniliberty", format!("{ANILIBERTY_BASE}/app/search/releases?query=Frieren")),
            async {
                let enabled = policy.enabled_providers.get("animevost").copied().unwrap_or(true);
                if !enabled || policy.offline_mode {
                    return (
                        enabled,
                        false,
                        None,
                        if policy.offline_mode { "Offline mode active" } else { "Disabled" }.to_owned(),
                    );
                }
                let start = Instant::now();
                let res = tokio::time::timeout(
                    Duration::from_secs(5),
                    self.animevost.search_series(&["Naruto".to_owned()]),
                )
                .await;
                let lat = start.elapsed().as_millis() as u64;
                match res {
                    Ok(Some(_)) => (enabled, true, Some(lat), "API v1 Online".to_owned()),
                    Ok(None) => (enabled, false, Some(lat), "No search response".to_owned()),
                    Err(_) => (enabled, false, None, "Timeout (5s)".to_owned()),
                }
            },
            jf_fut,
        );

        vec![
            ProviderHealth {
                provider_id: "anizone".into(),
                name: "AniZone (SUB, ENG DUB & Multi-Sub)".into(),
                enabled: az.0,
                reachable: az.1,
                latency_ms: az.2,
                languages: vec!["ja".into(), "en".into()],
                note: az.3,
            },
            ProviderHealth {
                provider_id: "zoko".into(),
                name: "Zoko (Universal MAL SUB & ENG DUB)".into(),
                enabled: zk.0,
                reachable: zk.1,
                latency_ms: zk.2,
                languages: vec!["ja".into(), "en".into()],
                note: zk.3,
            },
            ProviderHealth {
                provider_id: "aniliberty".into(),
                name: "AniLiberty (Official API v1 — RU DUB)".into(),
                enabled: al.0,
                reachable: al.1,
                latency_ms: al.2,
                languages: vec!["ru".into()],
                note: al.3,
            },
            ProviderHealth {
                provider_id: "animevost".into(),
                name: "AnimeVost (API v1 — RU DUB MP4)".into(),
                enabled: av.0,
                reachable: av.1,
                latency_ms: av.2,
                languages: vec!["ru".into()],
                note: av.3,
            },
            ProviderHealth {
                provider_id: "jellyfin".into(),
                name: "Jellyfin (Self-Hosted)".into(),
                enabled: jf.0,
                reachable: jf.1,
                latency_ms: jf.2,
                languages: vec!["ja".into(), "en".into(), "ru".into()],
                note: jf.3,
            },
            ProviderHealth {
                provider_id: "direct_url".into(),
                name: "Direct Authorized Stream URL".into(),
                enabled: policy.enabled_providers.get("direct_url").copied().unwrap_or(true),
                reachable: !policy.offline_mode,
                latency_ms: Some(0),
                languages: vec!["ja".into(), "en".into(), "ru".into()],
                note: "HLS / DASH / MP4".into(),
            },
        ]
    }

    async fn probe_url(&self, feature: NetworkFeature, provider_id: &str, url: &str) -> (bool, Option<u64>, String) {
        if let Err(e) = self.privacy.check(feature, Some(provider_id), url) {
            return (false, None, e.to_string());
        }
        let start = Instant::now();
        match self.http.get(url).send().await {
            Ok(resp) if resp.status().is_success() => (
                true,
                Some(start.elapsed().as_millis() as u64),
                format!("HTTP {}", resp.status().as_u16()),
            ),
            Ok(resp) => (
                false,
                Some(start.elapsed().as_millis() as u64),
                format!("HTTP {}", resp.status().as_u16()),
            ),
            Err(e) => (false, None, format!("Unreachable ({e})")),
        }
    }

    /// Search AniZone and return the best matching series slug & episode count (15m cached).
    pub async fn find_anizone_match(&self, titles: &[String]) -> Result<AniZoneMatch, ProviderError> {
        let queries: Vec<String> = titles
            .iter()
            .map(|t| t.trim().to_owned())
            .filter(|t| !t.is_empty() && t.chars().any(|c| c.is_ascii_alphanumeric()))
            .take(3)
            .collect();
        if queries.is_empty() {
            return Err(ProviderError::NoMatch("anizone".into()));
        }
        let cache_key = queries
            .iter()
            .map(|q| q.to_ascii_lowercase())
            .collect::<Vec<_>>()
            .join("|");
        if let Some((ts, cached)) = self.az_match_cache.lock().await.get(&cache_key).cloned() {
            if ts.elapsed() < MATCH_CACHE_TTL {
                return cached.ok_or_else(|| ProviderError::NoMatch("anizone".into()));
            }
        }

        for q in &queries {
            let mut url = Url::parse(&format!("{ANIZONE_BASE}/anime")).unwrap();
            url.query_pairs_mut().append_pair("search", q);
            self.privacy.check(NetworkFeature::Streaming, Some("anizone"), url.as_str())?;

            let Ok(resp) = self
                .http
                .get(url)
                .header("Referer", format!("{ANIZONE_BASE}/"))
                .send()
                .await
            else {
                continue;
            };
            if !resp.status().is_success() {
                continue;
            }
            let Ok(html) = resp.text().await else {
                continue;
            };
            if let Some(m) = parse_anizone_search(&html, titles) {
                self.az_match_cache
                    .lock()
                    .await
                    .insert(cache_key, (Instant::now(), Some(m.clone())));
                return Ok(m);
            }
        }
        self.az_match_cache
            .lock()
            .await
            .insert(cache_key, (Instant::now(), None));
        Err(ProviderError::NoMatch("anizone".into()))
    }

    /// Resolve a specific AniZone episode page and inspect its HLS master for genuine audio languages (SUB / ENG DUB).
    pub async fn resolve_anizone_episode(
        &self,
        slug: &str,
        episode_number: f64,
        requested_mode: Option<AudioMode>,
    ) -> Result<Vec<ResolvedServer>, ProviderError> {
        let ep_str = if episode_number.fract() == 0.0 {
            format!("{}", episode_number as i64)
        } else {
            format!("{episode_number}")
        };
        let ep_url = format!("{ANIZONE_BASE}/anime/{slug}/{ep_str}");
        self.privacy.check(NetworkFeature::Streaming, Some("anizone"), &ep_url)?;

        let resp = self
            .http
            .get(&ep_url)
            .header("Referer", format!("{ANIZONE_BASE}/"))
            .send()
            .await?;
        if !resp.status().is_success() {
            return Err(ProviderError::HttpStatus {
                provider: "anizone".into(),
                status: resp.status().as_u16(),
            });
        }
        let html = resp.text().await?;
        let Some(raw_json) = extract_js_single_quoted(&html, "vidstackPlayer(JSON.parse(") else {
            return Err(ProviderError::NoMatch(format!("anizone ep {ep_str}")));
        };
        let player: Value = serde_json::from_str(&raw_json).map_err(|e| ProviderError::Failed {
            provider: "anizone".into(),
            message: format!("invalid player JSON: {e}"),
        })?;
        let master_url = player
            .get("src")
            .and_then(Value::as_str)
            .filter(|s| s.starts_with("http"))
            .ok_or_else(|| ProviderError::NoMatch("missing src".into()))?
            .to_owned();

        let subtitles: Vec<ExternalSubtitle> = player
            .get("subtitles")
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(|s| {
                        let url = s.get("file").or_else(|| s.get("url")).and_then(Value::as_str)?;
                        let label = s.get("title").or_else(|| s.get("label")).and_then(Value::as_str).unwrap_or("Subtitle");
                        let lang = s.get("language").or_else(|| s.get("lang")).and_then(Value::as_str).unwrap_or("en");
                        let fmt = s.get("format").and_then(Value::as_str).unwrap_or("ass");
                        Some(ExternalSubtitle {
                            url: url.to_owned(),
                            label: label.to_owned(),
                            language: normalize_iso_lang(lang),
                            format: fmt.to_owned(),
                        })
                    })
                    .collect()
            })
            .unwrap_or_default();

        // Inspect master.m3u8 for genuine video qualities (1080p/720p/360p) and separate audio playlists (ja/en/ru)
        let mut audio_by_lang: BTreeMap<String, String> = BTreeMap::new();
        let mut video_variants: Vec<(String, u32, String)> = Vec::new();
        if self.privacy.check(NetworkFeature::Streaming, Some("anizone"), &master_url).is_ok() {
            if let Ok(m3u8_resp) = self.http.get(&master_url).send().await {
                if m3u8_resp.status().is_success() {
                    if let Ok(text) = m3u8_resp.text().await {
                        if let Ok(base_url) = Url::parse(&master_url) {
                            audio_by_lang = parse_hls_audio_tracks(&text, &base_url);
                            video_variants = parse_hls_video_variants(&text, &base_url);
                        }
                    }
                }
            }
        }

        let has_separate_audio = !audio_by_lang.is_empty();
        let has_ja = !has_separate_audio || audio_by_lang.contains_key("ja");
        let has_en_dub = audio_by_lang.contains_key("en");
        let has_ru_dub = audio_by_lang.contains_key("ru");

        let make_streams = |audio_url: Option<String>| -> Vec<EpisodeStream> {
            if !video_variants.is_empty() {
                video_variants
                    .iter()
                    .map(|(label, h, u)| EpisodeStream {
                        url: u.clone(),
                        format: "hls".into(),
                        quality: label.clone(),
                        height: Some(*h),
                        headers: BTreeMap::new(),
                        audio_url: audio_url.clone(),
                    })
                    .collect()
            } else {
                vec![EpisodeStream {
                    url: master_url.clone(),
                    format: "hls".into(),
                    quality: "auto".into(),
                    height: Some(1080),
                    headers: BTreeMap::new(),
                    audio_url,
                }]
            }
        };

        let mut servers = Vec::new();
        if has_ja && requested_mode.is_none_or(|m| m == AudioMode::Sub) {
            servers.push(ResolvedServer {
                provider_id: "anizone".into(),
                provider_name: "AniZone".into(),
                server_name: "AniZone HLS (Japanese + Multi-Sub)".into(),
                audio_mode: AudioMode::Sub,
                audio_language: "ja".into(),
                dub_studio: None,
                streams: make_streams(audio_by_lang.get("ja").cloned()),
                subtitles: subtitles.clone(),
                skip_intervals: Vec::new(),
                downloadable: false,
            });
        }
        if has_en_dub && requested_mode.is_none_or(|m| m == AudioMode::Dub) {
            servers.push(ResolvedServer {
                provider_id: "anizone".into(),
                provider_name: "AniZone".into(),
                server_name: "AniZone HLS (English Dub)".into(),
                audio_mode: AudioMode::Dub,
                audio_language: "en".into(),
                dub_studio: None,
                streams: make_streams(audio_by_lang.get("en").cloned()),
                subtitles: subtitles.clone(),
                skip_intervals: Vec::new(),
                downloadable: false,
            });
        }
        if has_ru_dub && requested_mode.is_none_or(|m| m == AudioMode::RuDub) {
            servers.push(ResolvedServer {
                provider_id: "anizone".into(),
                provider_name: "AniZone".into(),
                server_name: "AniZone HLS (Russian Dub)".into(),
                audio_mode: AudioMode::RuDub,
                audio_language: "ru".into(),
                dub_studio: None,
                streams: make_streams(audio_by_lang.get("ru").cloned()),
                subtitles,
                skip_intervals: Vec::new(),
                downloadable: false,
            });
        }

        if servers.is_empty() {
            return Err(ProviderError::NoMatch(format!("{requested_mode:?}")));
        }
        Ok(servers)
    }

    /// Probe whether Zoko has a playable SUB or ENG DUB stream for `(mal_id, episode)`.
    pub async fn resolve_zoko_episode(
        &self,
        mal_id: i64,
        episode_number: f64,
        mode: AudioMode,
    ) -> Result<ResolvedServer, ProviderError> {
        let (mode_str, audio_lang) = match mode {
            AudioMode::Sub => ("sub", "ja"),
            AudioMode::Dub => ("dub", "en"),
            AudioMode::RuDub => return Err(ProviderError::NoMatch("ru_dub".into())),
        };
        let ep_str = if episode_number.fract() == 0.0 {
            format!("{}", episode_number as i64)
        } else {
            format!("{episode_number}")
        };
        let url = format!("{ZOKO_BASE}/stream/mal/{mal_id}/{ep_str}/{mode_str}");
        self.privacy.check(NetworkFeature::Streaming, Some("zoko"), &url)?;

        let resp = self
            .http
            .get(&url)
            .header("Referer", format!("{ZOKO_BASE}/"))
            .send()
            .await?;
        if !resp.status().is_success() {
            return Err(ProviderError::HttpStatus {
                provider: "zoko".into(),
                status: resp.status().as_u16(),
            });
        }
        let html = resp.text().await?;
        let payload = decode_zoko_payload(&html).ok_or_else(|| ProviderError::NoMatch(mode_str.into()))?;

        let master_url = payload
            .get("src")
            .and_then(Value::as_str)
            .filter(|s| s.starts_with("http"))
            .or_else(|| {
                payload
                    .get("backup_src")
                    .and_then(Value::as_str)
                    .filter(|s| s.starts_with("http"))
            })
            .ok_or_else(|| ProviderError::NoMatch(mode_str.into()))?
            .to_owned();

        let mut headers = BTreeMap::new();
        headers.insert("Referer".into(), format!("{ZOKO_BASE}/"));

        // Inspect master.m3u8 for genuine video qualities (1080p/720p/480p) AND separate audio renditions
        // so switching video quality NEVER drops HLS audio groups!
        let mut streams = Vec::new();
        let mut hls_audio_by_lang: BTreeMap<String, String> = BTreeMap::new();
        if self.privacy.check(NetworkFeature::Streaming, Some("zoko"), &master_url).is_ok() {
            if let Ok(m_resp) = self
                .http
                .get(&master_url)
                .header("Referer", format!("{ZOKO_BASE}/"))
                .send()
                .await
            {
                if m_resp.status().is_success() {
                    if let Ok(m_text) = m_resp.text().await {
                        if let Ok(base_url) = Url::parse(&master_url) {
                            hls_audio_by_lang = parse_hls_audio_tracks(&m_text, &base_url);
                            let matched_audio = hls_audio_by_lang.get(audio_lang).cloned();
                            for (label, height, var_url) in parse_hls_video_variants(&m_text, &base_url) {
                                streams.push(EpisodeStream {
                                    url: var_url,
                                    format: "hls".into(),
                                    quality: label,
                                    height: Some(height),
                                    headers: headers.clone(),
                                    audio_url: matched_audio.clone(),
                                });
                            }
                        }
                    }
                }
            }
        }

        // Validate canonical default_audio / demuxed audio tracks so Zoko NEVER serves silent or reversed SUB/DUB
        if !validate_zoko_audio_payload(&payload, &hls_audio_by_lang, audio_lang) {
            return Err(ProviderError::NoMatch(format!("zoko_{mode_str}_mismatch")));
        }

        let matched_audio = hls_audio_by_lang.get(audio_lang).cloned();
        streams.push(EpisodeStream {
            url: master_url,
            format: "hls".into(),
            quality: "auto".into(),
            height: None,
            headers: headers.clone(),
            audio_url: matched_audio,
        });

        let subtitles: Vec<ExternalSubtitle> = payload
            .get("subtitles")
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(|s| {
                        let u = s.get("src").or_else(|| s.get("url")).and_then(Value::as_str)?;
                        let label = s.get("label").and_then(Value::as_str).unwrap_or("Subtitle");
                        let lang = s.get("lang").or_else(|| s.get("language")).and_then(Value::as_str).unwrap_or(label);
                        Some(ExternalSubtitle {
                            url: u.to_owned(),
                            label: label.to_owned(),
                            language: normalize_iso_lang(lang),
                            format: "vtt".into(),
                        })
                    })
                    .collect()
            })
            .unwrap_or_default();

        let mut skip_intervals = Vec::new();
        if let Some(skip) = payload.get("skip") {
            for (field, kind) in [("intro", "op"), ("outro", "ed")] {
                if let (Some(st), Some(en)) = (
                    skip.pointer(&format!("/{field}/start")).and_then(Value::as_f64),
                    skip.pointer(&format!("/{field}/end")).and_then(Value::as_f64),
                ) {
                    if en > st {
                        skip_intervals.push(SkipInterval {
                            kind: kind.into(),
                            start_seconds: st,
                            end_seconds: en,
                        });
                    }
                }
            }
        }

        Ok(ResolvedServer {
            provider_id: "zoko".into(),
            provider_name: "Zoko".into(),
            server_name: if mode == AudioMode::Dub {
                "Zoko HLS (ENG DUB)".into()
            } else {
                "Zoko HLS (SUB)".into()
            },
            audio_mode: mode,
            audio_language: audio_lang.into(),
            dub_studio: None,
            streams,
            subtitles,
            skip_intervals,
            downloadable: false,
        })
    }

    /// Resolve episodes and HLS streams from AniLiberty API v1 (Russian Dub, 5m cached).
    pub async fn resolve_aniliberty_episodes(&self, titles: &[String]) -> Result<Vec<ProviderEpisode>, ProviderError> {
        self.resolve_aniliberty_episodes_for_mal(titles, None).await
    }

    /// Resolve episodes and HLS streams from AniLiberty API v1 with optional MAL ID identity guard.
    pub async fn resolve_aniliberty_episodes_for_mal(
        &self,
        titles: &[String],
        expected_mal_id: Option<i64>,
    ) -> Result<Vec<ProviderEpisode>, ProviderError> {
        let queries: Vec<String> = titles
            .iter()
            .map(|t| t.trim().to_owned())
            .filter(|t| !t.is_empty())
            .take(4)
            .collect();
        if queries.is_empty() {
            return Err(ProviderError::NoMatch("ru".into()));
        }
        let cache_key = format!(
            "{}|{}",
            expected_mal_id.map_or(0, |v| v),
            queries.iter().map(|q| q.to_ascii_lowercase()).collect::<Vec<_>>().join("|")
        );
        if let Some((ts, eps)) = self.al_ep_cache.lock().await.get(&cache_key).cloned() {
            if ts.elapsed() < Duration::from_secs(5 * 60) {
                return if eps.is_empty() {
                    Err(ProviderError::NoMatch("ru".into()))
                } else {
                    Ok(eps)
                };
            }
        }

        let mut release_id: Option<i64> = None;
        for candidate in &queries {
            let mut search_url = Url::parse(&format!("{ANILIBERTY_BASE}/app/search/releases")).unwrap();
            search_url.query_pairs_mut().append_pair("query", candidate);
            self.privacy
                .check(NetworkFeature::Streaming, Some("aniliberty"), search_url.as_str())?;

            let Ok(resp) = self.http.get(search_url).send().await else {
                continue;
            };
            if !resp.status().is_success() {
                continue;
            }
            let Ok(arr) = resp.json::<Value>().await else {
                continue;
            };
            if let Some(id) = pick_best_aniliberty_release(&arr, titles, expected_mal_id, None) {
                release_id = Some(id);
                break;
            }
        }

        let Some(id) = release_id else {
            self.al_ep_cache.lock().await.insert(cache_key, (Instant::now(), Vec::new()));
            return Err(ProviderError::NoMatch("ru".into()));
        };

        let release_url = format!("{ANILIBERTY_BASE}/anime/releases/{id}");
        self.privacy
            .check(NetworkFeature::Streaming, Some("aniliberty"), &release_url)?;
        let resp = self.http.get(&release_url).send().await?;
        if !resp.status().is_success() {
            return Err(ProviderError::HttpStatus {
                provider: "aniliberty".into(),
                status: resp.status().as_u16(),
            });
        }
        let val: Value = resp.json().await?;
        let eps = parse_aniliberty_release(&val);
        self.al_ep_cache.lock().await.insert(cache_key, (Instant::now(), eps.clone()));
        Ok(eps)
    }

    /// Resolve Russian Dub episodes from AnimeVost API v1 (5m cached).
    pub async fn resolve_animevost_episodes(&self, titles: &[String]) -> Result<Vec<ProviderEpisode>, ProviderError> {
        let queries: Vec<String> = titles
            .iter()
            .map(|t| t.trim().to_owned())
            .filter(|t| t.chars().count() >= 2)
            .take(4)
            .collect();
        if queries.is_empty() {
            return Err(ProviderError::NoMatch("ru".into()));
        }
        let cache_key = queries.iter().map(|q| q.to_ascii_lowercase()).collect::<Vec<_>>().join("|");
        if let Some((ts, eps)) = self.av_ep_cache.lock().await.get(&cache_key).cloned() {
            if ts.elapsed() < Duration::from_secs(5 * 60) {
                return if eps.is_empty() {
                    Err(ProviderError::NoMatch("ru".into()))
                } else {
                    Ok(eps)
                };
            }
        }
        let Some(series) = self.animevost.search_series(&queries).await else {
            self.av_ep_cache.lock().await.insert(cache_key, (Instant::now(), Vec::new()));
            return Err(ProviderError::NoMatch("ru".into()));
        };
        let eps = self.animevost.fetch_playlist(&series).await;
        self.av_ep_cache.lock().await.insert(cache_key, (Instant::now(), eps.clone()));
        if eps.is_empty() {
            Err(ProviderError::NoMatch("ru".into()))
        } else {
            Ok(eps)
        }
    }

    /// Authenticate with a user's self-hosted Jellyfin server and return (user_id, access_token).
    pub async fn jellyfin_authenticate(
        &self,
        server_url: &str,
        username: &str,
        password: &str,
    ) -> Result<(String, String), ProviderError> {
        let base = server_url.trim_end_matches('/');
        let url = format!("{base}/Users/AuthenticateByName");
        self.privacy
            .check(NetworkFeature::Streaming, Some("jellyfin"), &url)?;
        let resp = self
            .http
            .post(&url)
            .header(
                "X-Emby-Authorization",
                r#"MediaBrowser Client="astroAnime", Device="Desktop", DeviceId="astroanime-local", Version="0.1.0""#,
            )
            .json(&serde_json::json!({ "Username": username, "Pw": password }))
            .send()
            .await?;
        if !resp.status().is_success() {
            return Err(ProviderError::HttpStatus {
                provider: "jellyfin".into(),
                status: resp.status().as_u16(),
            });
        }
        let val: Value = resp.json().await?;
        let token = val
            .get("AccessToken")
            .and_then(Value::as_str)
            .ok_or_else(|| ProviderError::Failed {
                provider: "jellyfin".into(),
                message: "missing AccessToken".into(),
            })?
            .to_owned();
        let user_id = val
            .pointer("/User/Id")
            .and_then(Value::as_str)
            .ok_or_else(|| ProviderError::Failed {
                provider: "jellyfin".into(),
                message: "missing User.Id".into(),
            })?
            .to_owned();
        Ok((user_id, token))
    }

    /// Resolve matching episodes from the user's Jellyfin server (preserves multi-audio & subtitles).
    pub async fn resolve_jellyfin_episodes(
        &self,
        cfg: &JellyfinConfig,
        titles: &[String],
    ) -> Result<Vec<ProviderEpisode>, ProviderError> {
        let token = cfg.api_token.as_deref().ok_or_else(|| ProviderError::Failed {
            provider: "jellyfin".into(),
            message: "not signed in to Jellyfin".into(),
        })?;
        let user_id = cfg.user_id.as_deref().ok_or_else(|| ProviderError::Failed {
            provider: "jellyfin".into(),
            message: "missing Jellyfin user_id".into(),
        })?;
        let base = cfg.server_url.trim_end_matches('/');

        for candidate in titles.iter().filter(|t| !t.trim().is_empty()) {
            let mut search_url = Url::parse(&format!("{base}/Users/{user_id}/Items")).map_err(|_| {
                ProviderError::Failed {
                    provider: "jellyfin".into(),
                    message: "invalid Jellyfin server URL".into(),
                }
            })?;
            search_url
                .query_pairs_mut()
                .append_pair("searchTerm", candidate.trim())
                .append_pair("IncludeItemTypes", "Series")
                .append_pair("Recursive", "true");
            self.privacy
                .check(NetworkFeature::Streaming, Some("jellyfin"), search_url.as_str())?;

            let resp = self
                .http
                .get(search_url)
                .header("X-Emby-Token", token)
                .send()
                .await?;
            if !resp.status().is_success() {
                continue;
            }
            let val: Value = resp.json().await?;
            let Some(series_id) = val
                .pointer("/Items/0/Id")
                .and_then(Value::as_str)
                .map(str::to_owned)
            else {
                continue;
            };

            let mut eps_url = Url::parse(&format!("{base}/Shows/{series_id}/Episodes")).unwrap();
            eps_url
                .query_pairs_mut()
                .append_pair("userId", user_id)
                .append_pair("Fields", "MediaSources,MediaStreams");
            self.privacy
                .check(NetworkFeature::Streaming, Some("jellyfin"), eps_url.as_str())?;
            let eps_resp = self
                .http
                .get(eps_url)
                .header("X-Emby-Token", token)
                .send()
                .await?;
            if !eps_resp.status().is_success() {
                continue;
            }
            let eps_val: Value = eps_resp.json().await?;
            return Ok(parse_jellyfin_episodes(base, token, &series_id, &eps_val));
        }
        Err(ProviderError::NoMatch("any".into()))
    }

    /// Validate and normalize an authorized direct stream URL (HLS, DASH, MP4) safely.
    pub fn build_direct_stream_server(
        &self,
        raw_url: &str,
        audio_mode: AudioMode,
        audio_language: &str,
        subtitles: Vec<ExternalSubtitle>,
        headers: BTreeMap<String, String>,
    ) -> Result<ResolvedServer, ProviderError> {
        let parsed = self
            .privacy
            .check(NetworkFeature::Streaming, Some("direct_url"), raw_url)?;
        let lower = parsed.path().to_ascii_lowercase();
        let format = if lower.ends_with(".m3u8") {
            "hls"
        } else if lower.ends_with(".mpd") {
            "dash"
        } else {
            "mp4"
        };
        tracing::info!(url = %redact_url(parsed.as_str()), format, "prepared authorized direct stream");
        Ok(ResolvedServer {
            provider_id: "direct_url".into(),
            provider_name: "Direct Stream".into(),
            server_name: parsed.host_str().unwrap_or("Direct").to_owned(),
            audio_mode,
            audio_language: audio_language.to_owned(),
            dub_studio: None,
            streams: vec![EpisodeStream {
                url: parsed.to_string(),
                format: format.into(),
                quality: "auto".into(),
                height: None,
                headers,
                audio_url: None,
            }],
            subtitles,
            skip_intervals: Vec::new(),
            downloadable: format == "mp4",
        })
    }

    /// Build the unified episode list across enabled providers concurrently
    /// (`anizone`, `zoko`, `aniliberty`, `animevost`, `jellyfin`).
    #[allow(clippy::too_many_arguments)]
    pub async fn resolve_all_episodes(
        &self,
        anilist_id: Option<i64>,
        mal_id: Option<i64>,
        titles: &[String],
        known_episode_count: Option<i32>,
        episode_titles_en: &BTreeMap<i32, String>,
        jellyfin: Option<&JellyfinConfig>,
    ) -> Vec<ProviderEpisode> {
        self.resolve_episodes_with_policy(
            anilist_id,
            mal_id,
            titles,
            known_episode_count,
            episode_titles_en,
            jellyfin,
            None,
        )
        .await
    }

    /// Bounded concurrent episode list resolution with optional `strict_provider_id` isolation,
    /// in-flight request deduplication, and 3-minute caching.
    #[allow(clippy::too_many_arguments)]
    pub async fn resolve_episodes_with_policy(
        &self,
        anilist_id: Option<i64>,
        mal_id: Option<i64>,
        titles: &[String],
        known_episode_count: Option<i32>,
        episode_titles_en: &BTreeMap<i32, String>,
        jellyfin: Option<&JellyfinConfig>,
        strict_provider_id: Option<&str>,
    ) -> Vec<ProviderEpisode> {
        let policy = self.privacy.policy();
        if policy.offline_mode || !policy.allow_streaming {
            return Vec::new();
        }
        let strict_norm = strict_provider_id
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty() && s != "auto");
        let allow_provider = |pid: &str| -> bool {
            if !policy.enabled_providers.get(pid).copied().unwrap_or(true) {
                return false;
            }
            strict_norm.as_deref().is_none_or(|locked| locked == pid)
        };

        let norm_key = format!(
            "{}|{}|{}",
            strict_norm.as_deref().unwrap_or("all"),
            anilist_id.map_or(0, |v| v),
            titles.first().map(|s| s.to_ascii_lowercase()).unwrap_or_default()
        );
        if let Some((ts, cached)) = self.ep_list_cache.lock().await.get(&norm_key).cloned() {
            if ts.elapsed() < EPISODE_CACHE_TTL {
                return cached;
            }
        }

        // Deduplicate concurrent identical episode-list resolutions
        let mut inflight_guard = self.inflight_ep_lists.lock().await;
        if let Some(mut rx) = inflight_guard.get(&norm_key).cloned() {
            drop(inflight_guard);
            let _ = rx.changed().await;
            if let Some(eps) = rx.borrow().clone() {
                return eps;
            }
        } else {
            let (tx, rx) = watch::channel(None);
            inflight_guard.insert(norm_key.clone(), rx);
            drop(inflight_guard);

            let timed = |pid: &'static str, fut: std::pin::Pin<Box<dyn std::future::Future<Output = Result<Vec<ProviderEpisode>, ProviderError>> + Send>>| {
                let perf = self.perf.clone();
                async move {
                    let start = Instant::now();
                    match tokio::time::timeout(PROVIDER_TIMEOUT, fut).await {
                        Ok(Ok(v)) => {
                            if !v.is_empty() {
                                perf.record_success(pid, start.elapsed().as_millis() as u64);
                            }
                            Ok(v)
                        }
                        Ok(Err(e)) => {
                            perf.record_failure(pid, false);
                            Err(e)
                        }
                        Err(_) => {
                            perf.record_failure(pid, true);
                            Err(ProviderError::Failed {
                                provider: pid.into(),
                                message: "timeout".into(),
                            })
                        }
                    }
                }
            };

            let al_fut = async {
                if !allow_provider("aniliberty") {
                    return Vec::new();
                }
                timed("aniliberty", Box::pin(self.resolve_aniliberty_episodes_for_mal(titles, mal_id)))
                    .await
                    .unwrap_or_default()
            };
            let av_fut = async {
                if !allow_provider("animevost") {
                    return Vec::new();
                }
                timed("animevost", Box::pin(self.resolve_animevost_episodes(titles)))
                    .await
                    .unwrap_or_default()
            };
            let jf_fut = async {
                if !allow_provider("jellyfin") {
                    return Vec::new();
                }
                let Some(jf) = jellyfin else {
                    return Vec::new();
                };
                timed("jellyfin", Box::pin(self.resolve_jellyfin_episodes(jf, titles)))
                    .await
                    .unwrap_or_default()
            };
            let az_fut = async {
                if !allow_provider("anizone") {
                    return (Vec::new(), false, false);
                }
                let start = Instant::now();
                let res = tokio::time::timeout(PROVIDER_TIMEOUT, async {
                    let az = self.find_anizone_match(titles).await?;
                    let ep1_servers = self.resolve_anizone_episode(&az.slug, 1.0, None).await.unwrap_or_default();
                    let mut modes: Vec<AudioMode> = ep1_servers.iter().map(|s| s.audio_mode).collect();
                    modes.dedup();
                    if modes.is_empty() {
                        return Err(ProviderError::NoMatch("anizone".into()));
                    }
                    let count = known_episode_count
                        .or(az.episode_count)
                        .unwrap_or(1)
                        .clamp(1, 2000);
                    let eps: Vec<ProviderEpisode> = (1..=count)
                        .map(|n| ProviderEpisode {
                            provider_id: "anizone".into(),
                            provider_release_id: az.slug.clone(),
                            episode_number: n as f64,
                            title: None,
                            title_en: episode_titles_en.get(&n).cloned(),
                            title_ru: None,
                            anime_title_ru: None,
                            duration_seconds: None,
                            available_modes: modes.clone(),
                            dub_studios: Vec::new(),
                            servers: if n == 1 { ep1_servers.clone() } else { Vec::new() },
                        })
                        .collect();
                    Ok((eps, modes.contains(&AudioMode::Sub), modes.contains(&AudioMode::Dub)))
                })
                .await;
                match res {
                    Ok(Ok(tuple)) => {
                        self.perf.record_success("anizone", start.elapsed().as_millis() as u64);
                        tuple
                    }
                    Ok(Err(_)) => {
                        self.perf.record_failure("anizone", false);
                        (Vec::new(), false, false)
                    }
                    Err(_) => {
                        self.perf.record_failure("anizone", true);
                        (Vec::new(), false, false)
                    }
                }
            };
            let zk_fut = async {
                if !allow_provider("zoko") {
                    return Vec::new();
                }
                let Some(mid) = mal_id else {
                    return Vec::new();
                };
                let start = Instant::now();
                let res = tokio::time::timeout(PROVIDER_TIMEOUT, async {
                    let (sub_res, dub_res) = tokio::join!(
                        self.resolve_zoko_episode(mid, 1.0, AudioMode::Sub),
                        self.resolve_zoko_episode(mid, 1.0, AudioMode::Dub),
                    );
                    let mut zoko_modes = Vec::new();
                    let mut ep1_servers = Vec::new();
                    if let Ok(srv) = sub_res {
                        zoko_modes.push(AudioMode::Sub);
                        ep1_servers.push(srv);
                    }
                    if let Ok(srv) = dub_res {
                        zoko_modes.push(AudioMode::Dub);
                        ep1_servers.push(srv);
                    }
                    if zoko_modes.is_empty() {
                        return Vec::new();
                    }
                    let count = known_episode_count.unwrap_or(1).clamp(1, 2000);
                    (1..=count)
                        .map(|n| ProviderEpisode {
                            provider_id: "zoko".into(),
                            provider_release_id: mid.to_string(),
                            episode_number: n as f64,
                            title: None,
                            title_en: episode_titles_en.get(&n).cloned(),
                            title_ru: None,
                            anime_title_ru: None,
                            duration_seconds: None,
                            available_modes: zoko_modes.clone(),
                            dub_studios: Vec::new(),
                            servers: if n == 1 { ep1_servers.clone() } else { Vec::new() },
                        })
                        .collect::<Vec<_>>()
                })
                .await;
                match res {
                    Ok(eps) => {
                        if !eps.is_empty() {
                            self.perf.record_success("zoko", start.elapsed().as_millis() as u64);
                        }
                        eps
                    }
                    Err(_) => {
                        self.perf.record_failure("zoko", true);
                        Vec::new()
                    }
                }
            };

            let (al_eps, av_eps, jf_eps, az_res, zk_eps) =
                tokio::join!(al_fut, av_fut, jf_fut, az_fut, zk_fut);

            let filter_by_expected_count = |list: Vec<ProviderEpisode>| -> Vec<ProviderEpisode> {
                if let Some(expected) = known_episode_count.filter(|&c| c > 0) {
                    let min_ep = list
                        .iter()
                        .map(|e| e.episode_number)
                        .fold(f64::INFINITY, f64::min);
                    if min_ep > expected as f64 {
                        return Vec::new();
                    }
                    return list
                        .into_iter()
                        .filter(|e| e.episode_number >= 1.0 && e.episode_number <= expected as f64 + 0.05)
                        .collect();
                }
                list
            };

            let al_eps = filter_by_expected_count(al_eps);
            let av_eps = filter_by_expected_count(av_eps);

            let mut by_ep: BTreeMap<i64, ProviderEpisode> = BTreeMap::new();
            let mut discovered_ru_anime_title: Option<String> = None;

            for ru_eps in [al_eps, av_eps] {
                if let Some(ru) = ru_eps.first().and_then(|e| e.anime_title_ru.clone()) {
                    discovered_ru_anime_title = discovered_ru_anime_title.or(Some(ru));
                }
                merge_episodes(&mut by_ep, ru_eps);
            }
            merge_episodes(&mut by_ep, jf_eps);
            merge_episodes(&mut by_ep, az_res.0);
            if !zk_eps.is_empty() && (!az_res.1 || !az_res.2 || strict_norm.as_deref() == Some("zoko")) {
                merge_episodes(&mut by_ep, zk_eps);
            }

            for ep in by_ep.values_mut() {
                let n = ep.episode_number.round() as i32;
                if ep.title_en.is_none() {
                    ep.title_en = episode_titles_en.get(&n).cloned();
                }
                if ep.anime_title_ru.is_none() {
                    ep.anime_title_ru = discovered_ru_anime_title.clone();
                }
            }

            let out: Vec<ProviderEpisode> = by_ep.into_values().collect();
            if !out.is_empty() {
                self.ep_list_cache.lock().await.insert(norm_key.clone(), (Instant::now(), out.clone()));
            }
            self.inflight_ep_lists.lock().await.remove(&norm_key);
            let _ = tx.send(Some(out.clone()));
            return out;
        }
        Vec::new()
    }

    /// Resolve ALL compatible stream servers concurrently for `(episode, mode)` under an optional
    /// strict provider lock, strictly preserving canonical language & isolating caches per language.
    #[allow(clippy::too_many_arguments)]
    pub async fn resolve_episode_servers(
        &self,
        anilist_id: Option<i64>,
        mal_id: Option<i64>,
        titles: &[String],
        episode_number: f64,
        mode: AudioMode,
        dub_studio: Option<&str>,
        jellyfin: Option<&JellyfinConfig>,
        strict_provider_id: Option<&str>,
    ) -> Result<Vec<ResolvedServer>, ProviderError> {
        let policy = self.privacy.policy();
        if policy.offline_mode {
            return Err(ProviderError::Privacy(PrivacyError::OfflineModeActive));
        }

        let target_lang = match mode {
            AudioMode::Sub => "ja",
            AudioMode::Dub => "en",
            AudioMode::RuDub => "ru",
        };
        let strict_norm = strict_provider_id
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty() && s != "auto");
        let allow_provider = |pid: &str| -> bool {
            if !policy.enabled_providers.get(pid).copied().unwrap_or(true) {
                return false;
            }
            strict_norm.as_deref().is_none_or(|locked| locked == pid)
        };

        let cache_key = format!(
            "{}|{}|{}|{}|{}",
            strict_norm.as_deref().unwrap_or("all"),
            anilist_id.map_or_else(|| titles.first().cloned().unwrap_or_default(), |v| v.to_string()),
            episode_number,
            target_lang,
            dub_studio.unwrap_or("")
        );
        if let Some((ts, cached)) = self.server_cache.lock().await.get(&cache_key).cloned() {
            if ts.elapsed() < EPISODE_CACHE_TTL {
                return Ok(cached);
            }
        }

        let mut inflight = self.inflight_servers.lock().await;
        if let Some(mut rx) = inflight.get(&cache_key).cloned() {
            drop(inflight);
            let _ = rx.changed().await;
            if let Some(res) = rx.borrow().clone() {
                return Ok(res);
            }
        } else {
            let (tx, rx) = watch::channel(None);
            inflight.insert(cache_key.clone(), rx);
            drop(inflight);

            let jf_fut = async {
                if !allow_provider("jellyfin") {
                    return Vec::new();
                }
                let Some(jf) = jellyfin else {
                    return Vec::new();
                };
                let start = Instant::now();
                match tokio::time::timeout(PROVIDER_TIMEOUT, self.resolve_jellyfin_episodes(jf, titles)).await {
                    Ok(Ok(eps)) => {
                        let srvs: Vec<ResolvedServer> = eps
                            .into_iter()
                            .find(|e| (e.episode_number - episode_number).abs() < 0.05)
                            .map(|e| e.servers)
                            .unwrap_or_default();
                        if !srvs.is_empty() {
                            self.perf.record_success("jellyfin", start.elapsed().as_millis() as u64);
                        }
                        srvs
                    }
                    _ => Vec::new(),
                }
            };

            let al_fut = async {
                if mode != AudioMode::RuDub || !allow_provider("aniliberty") {
                    return Vec::new();
                }
                let start = Instant::now();
                match tokio::time::timeout(PROVIDER_TIMEOUT, self.resolve_aniliberty_episodes_for_mal(titles, mal_id)).await {
                    Ok(Ok(eps)) => {
                        let srvs: Vec<ResolvedServer> = eps
                            .into_iter()
                            .find(|e| (e.episode_number - episode_number).abs() < 0.05)
                            .map(|e| e.servers)
                            .unwrap_or_default();
                        if !srvs.is_empty() {
                            self.perf.record_success("aniliberty", start.elapsed().as_millis() as u64);
                        }
                        srvs
                    }
                    Ok(Err(_)) => {
                        self.perf.record_failure("aniliberty", false);
                        Vec::new()
                    }
                    Err(_) => {
                        self.perf.record_failure("aniliberty", true);
                        Vec::new()
                    }
                }
            };

            let av_fut = async {
                if mode != AudioMode::RuDub || !allow_provider("animevost") {
                    return Vec::new();
                }
                let start = Instant::now();
                match tokio::time::timeout(PROVIDER_TIMEOUT, self.resolve_animevost_episodes(titles)).await {
                    Ok(Ok(eps)) => {
                        let Some(ep) = eps.into_iter().find(|e| (e.episode_number - episode_number).abs() < 0.05) else {
                            return Vec::new();
                        };
                        let mut verified_srvs = Vec::new();
                        for mut s in ep.servers {
                            s.streams = self.animevost.verify_reachable_streams(&s.streams).await;
                            if !s.streams.is_empty() {
                                verified_srvs.push(s);
                            }
                        }
                        if !verified_srvs.is_empty() {
                            self.perf.record_success("animevost", start.elapsed().as_millis() as u64);
                        }
                        verified_srvs
                    }
                    Ok(Err(_)) => {
                        self.perf.record_failure("animevost", false);
                        Vec::new()
                    }
                    Err(_) => {
                        self.perf.record_failure("animevost", true);
                        Vec::new()
                    }
                }
            };

            let az_fut = async {
                if !allow_provider("anizone") {
                    return Vec::new();
                }
                let start = Instant::now();
                let res = tokio::time::timeout(PROVIDER_TIMEOUT, async {
                    let az = self.find_anizone_match(titles).await?;
                    self.resolve_anizone_episode(&az.slug, episode_number, Some(mode)).await
                })
                .await;
                match res {
                    Ok(Ok(srvs)) => {
                        if !srvs.is_empty() {
                            self.perf.record_success("anizone", start.elapsed().as_millis() as u64);
                        }
                        srvs
                    }
                    Ok(Err(_)) => {
                        self.perf.record_failure("anizone", false);
                        Vec::new()
                    }
                    Err(_) => {
                        self.perf.record_failure("anizone", true);
                        Vec::new()
                    }
                }
            };

            let zk_fut = async {
                if mode == AudioMode::RuDub || !allow_provider("zoko") {
                    return Vec::new();
                }
                let Some(mid) = mal_id else {
                    return Vec::new();
                };
                let start = Instant::now();
                match tokio::time::timeout(PROVIDER_TIMEOUT, self.resolve_zoko_episode(mid, episode_number, mode)).await {
                    Ok(Ok(srv)) => {
                        self.perf.record_success("zoko", start.elapsed().as_millis() as u64);
                        vec![srv]
                    }
                    Ok(Err(_)) => {
                        self.perf.record_failure("zoko", false);
                        Vec::new()
                    }
                    Err(_) => {
                        self.perf.record_failure("zoko", true);
                        Vec::new()
                    }
                }
            };

            let (jf_s, al_s, av_s, az_s, zk_s) = tokio::join!(jf_fut, al_fut, av_fut, az_fut, zk_fut);
            let mut combined: Vec<ResolvedServer> = [jf_s, al_s, av_s, az_s, zk_s]
                .into_iter()
                .flatten()
                .filter(|s| {
                    s.audio_mode == mode
                        && matches_canonical(Some(&s.audio_language), Some(target_lang))
                        && !s.streams.is_empty()
                })
                .collect();

            if let Some(st) = dub_studio.filter(|s| !s.trim().is_empty() && !s.eq_ignore_ascii_case("any")) {
                // Keep requested studio servers first without discarding fallback unless empty
                combined.sort_by_key(|s| {
                    if s.dub_studio.as_deref().is_some_and(|x| x.eq_ignore_ascii_case(st)) {
                        0
                    } else {
                        1
                    }
                });
            }

            if !combined.is_empty() {
                self.server_cache.lock().await.insert(cache_key.clone(), (Instant::now(), combined.clone()));
            }
            self.inflight_servers.lock().await.remove(&cache_key);
            let _ = tx.send(Some(combined.clone()));
            return Ok(combined);
        }
        Ok(Vec::new())
    }

    /// Resolve a playable stream honoring the 5-tier `EffectivePlaybackPreferences`,
    /// `PreferredSourcePolicy` ranking (`Fastest`/`MostReliable`), and strict source locking.
    #[allow(clippy::too_many_arguments)]
    pub async fn resolve_episode_with_preferences(
        &self,
        anilist_id: Option<i64>,
        mal_id: Option<i64>,
        titles: &[String],
        episode_number: f64,
        prefs: &EffectivePlaybackPreferences,
        source_policy: PreferredSourcePolicy,
        jellyfin: Option<&JellyfinConfig>,
        failed_server_keys: &BTreeSet<String>,
    ) -> Result<(ServerSelectionOutcome, Vec<ResolvedServer>), ProviderError> {
        let strict_lock = if prefs.is_strict_provider_lock {
            prefs.preferred_provider_id.as_deref()
        } else {
            None
        };
        let servers = self
            .resolve_episode_servers(
                anilist_id,
                mal_id,
                titles,
                episode_number,
                prefs.audio_mode,
                prefs.preferred_dub_studio.as_deref(),
                jellyfin,
                strict_lock,
            )
            .await?;

        let defaults = ["jellyfin", "aniliberty", "animevost", "anizone", "zoko"];
        let ranking = self.perf.ranked_provider_ids(source_policy, &defaults);
        let outcome = select_server_and_stream(&servers, prefs, &ranking, failed_server_keys);
        Ok((outcome, servers))
    }

    /// Resolve a playable stream server for a specific episode & audio mode (SUB, ENG DUB, or RU DUB)
    /// on demand, strictly preserving the requested audio language.
    pub async fn resolve_episode_stream(
        &self,
        anilist_id: Option<i64>,
        mal_id: Option<i64>,
        titles: &[String],
        episode_number: f64,
        mode: AudioMode,
        jellyfin: Option<&JellyfinConfig>,
    ) -> Result<ResolvedServer, ProviderError> {
        self.resolve_episode_stream_with_studio(anilist_id, mal_id, titles, episode_number, mode, None, jellyfin)
            .await
    }

    /// Resolve a playable stream server with optional preferred dubbing studio filter (e.g. multiple RU dub studios).
    #[allow(clippy::too_many_arguments)]
    pub async fn resolve_episode_stream_with_studio(
        &self,
        anilist_id: Option<i64>,
        mal_id: Option<i64>,
        titles: &[String],
        episode_number: f64,
        mode: AudioMode,
        dub_studio: Option<&str>,
        jellyfin: Option<&JellyfinConfig>,
    ) -> Result<ResolvedServer, ProviderError> {
        let target_lang = match mode {
            AudioMode::Sub => "ja",
            AudioMode::Dub => "en",
            AudioMode::RuDub => "ru",
        };
        let servers = self
            .resolve_episode_servers(
                anilist_id,
                mal_id,
                titles,
                episode_number,
                mode,
                dub_studio,
                jellyfin,
                None,
            )
            .await?;
        select_server_with_fallback(&servers, mode, target_lang, None, &[])
            .cloned()
            .ok_or_else(|| ProviderError::NoMatch(target_lang.into()))
    }
}

/// Reject Zoko payloads whose `default_audio` contradicts requested SUB/ENG DUB
/// unless a separate matching `#EXT-X-MEDIA:TYPE=AUDIO` track exists.
pub fn validate_zoko_audio_payload(
    payload: &Value,
    hls_audio_by_lang: &BTreeMap<String, String>,
    expected_lang: &str,
) -> bool {
    if hls_audio_by_lang.contains_key(expected_lang) {
        return true;
    }
    let Some(raw_default) = payload.get("default_audio").and_then(Value::as_str) else {
        return true;
    };
    if let Some(norm) = normalize_audio_language(Some(raw_default)) {
        return norm == expected_lang;
    }
    // Generic bare `"dub"` in Zoko response: valid only when requesting `"en"`, never for `"ja"` SUB!
    if raw_default.trim().eq_ignore_ascii_case("dub") {
        return expected_lang == "en";
    }
    true
}

pub fn decode_zoko_payload(html: &str) -> Option<Value> {
    let idx = html.find("window.__P")?;
    let blob = html[idx..].split('"').nth(1)?;
    let mut bytes = base64::engine::general_purpose::STANDARD.decode(blob).ok()?;
    for (i, b) in bytes.iter_mut().enumerate() {
        *b ^= ZOKO_KEY[i % ZOKO_KEY.len()];
    }
    serde_json::from_slice(&bytes).ok()
}

/// Extract a single-quoted JS string argument passed to `JSON.parse('...')`, unescaping JS escapes.
pub fn extract_js_single_quoted(html: &str, marker: &str) -> Option<String> {
    let idx = html.find(marker)?;
    let rest = &html[idx + marker.len()..];
    let bytes = rest.as_bytes();
    if *bytes.first()? != b'\'' {
        return None;
    }
    let mut out = String::new();
    let mut chars = rest[1..].chars().peekable();
    while let Some(c) = chars.next() {
        if c == '\'' {
            break;
        }
        if c == '\\' {
            match chars.next()? {
                'n' => out.push('\n'),
                'r' => out.push('\r'),
                't' => out.push('\t'),
                '\'' => out.push('\''),
                '"' => out.push('"'),
                '\\' => out.push('\\'),
                '/' => out.push('/'),
                'u' => {
                    let hex: String = chars.by_ref().take(4).collect();
                    if let Ok(cp) = u32::from_str_radix(&hex, 16) {
                        if let Some(ch) = char::from_u32(cp) {
                            out.push(ch);
                        }
                    }
                }
                other => out.push(other),
            }
        } else {
            out.push(c);
        }
    }
    Some(out)
}

pub fn parse_anizone_search(html: &str, target_titles: &[String]) -> Option<AniZoneMatch> {
    let raw = extract_js_single_quoted(html, "items: JSON.parse(")?;
    let items: Vec<Value> = serde_json::from_str(&raw).ok()?;

    let mut best: Option<(usize, AniZoneMatch)> = None;
    for item in items {
        let Some(slug) = item.get("slug").and_then(Value::as_str).map(str::to_owned) else {
            continue;
        };
        let main_title = item
            .get("main_title")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_owned();
        let episode_count = item
            .get("episode_count")
            .and_then(Value::as_i64)
            .or_else(|| item.get("episode_count").and_then(Value::as_str).and_then(|s| s.parse().ok()))
            .map(|n| n as i32);

        let mut candidate_names = vec![main_title.clone()];
        if let Some(list) = item.get("title_list").and_then(Value::as_array) {
            for t in list {
                if let Some(s) = t.as_str() {
                    candidate_names.push(s.to_owned());
                }
            }
        } else if let Some(obj) = item.get("title_list").and_then(Value::as_object) {
            for t in obj.values() {
                if let Some(s) = t.as_str() {
                    candidate_names.push(s.to_owned());
                }
            }
        }

        let score = score_candidate_match(&candidate_names, target_titles, None, None, None, None);
        if score >= 55 && best.as_ref().is_none_or(|(bs, _)| score > *bs) {
            best = Some((
                score,
                AniZoneMatch {
                    slug,
                    main_title,
                    episode_count,
                },
            ));
        }
    }
    best.map(|(_, m)| m)
}

pub fn parse_hls_audio_tracks(m3u8: &str, base: &Url) -> BTreeMap<String, String> {
    let mut map = BTreeMap::new();
    for line in m3u8.lines() {
        if !line.starts_with("#EXT-X-MEDIA:") || !line.contains("TYPE=AUDIO") {
            continue;
        }
        let lang = extract_m3u8_attr(line, "LANGUAGE");
        let uri = extract_m3u8_attr(line, "URI");
        if let (Some(l), Some(u)) = (lang, uri) {
            let iso = normalize_iso_lang(&l);
            if let Ok(resolved) = base.join(&u) {
                map.entry(iso).or_insert_with(|| resolved.to_string());
            }
        }
    }
    map
}

pub fn parse_hls_video_variants(m3u8: &str, base: &Url) -> Vec<(String, u32, String)> {
    let mut out = Vec::new();
    let mut lines = m3u8.lines().peekable();
    while let Some(line) = lines.next() {
        if let Some(rest) = line.strip_prefix("#EXT-X-STREAM-INF:") {
            let height = rest
                .split(',')
                .find_map(|kv| kv.trim().strip_prefix("RESOLUTION="))
                .and_then(|r| r.split('x').nth(1))
                .and_then(|h| h.parse::<u32>().ok())
                .unwrap_or(720);
            while let Some(next_line) = lines.next() {
                let trimmed = next_line.trim();
                if trimmed.is_empty() || trimmed.starts_with('#') {
                    continue;
                }
                if let Ok(resolved) = base.join(trimmed) {
                    out.push((format!("{height}p"), height, resolved.to_string()));
                }
                break;
            }
        }
    }
    out.sort_by(|a, b| b.1.cmp(&a.1));
    out
}

fn extract_m3u8_attr(line: &str, attr: &str) -> Option<String> {
    let needle = format!("{attr}=\"");
    let pos = line.find(&needle)?;
    let rest = &line[pos + needle.len()..];
    let end = rest.find('"')?;
    Some(rest[..end].to_owned())
}

pub fn parse_hls_audio_languages(m3u8: &str) -> Vec<String> {
    let mut langs = Vec::new();
    for line in m3u8.lines() {
        if !line.starts_with("#EXT-X-MEDIA:") || !line.contains("TYPE=AUDIO") {
            continue;
        }
        if let Some(l) = extract_m3u8_attr(line, "LANGUAGE") {
            let iso = normalize_iso_lang(&l);
            if !langs.contains(&iso) {
                langs.push(iso);
            }
        }
    }
    langs
}

/// Language-preserving fallback selector: selects the best compatible server matching the exact
/// requested audio language & mode. NEVER silently switches audio language!
pub fn select_server_with_fallback<'a>(
    servers: &'a [ResolvedServer],
    requested_mode: AudioMode,
    requested_audio_language: &str,
    preferred_provider: Option<&str>,
    failed_server_keys: &[String],
) -> Option<&'a ResolvedServer> {
    let matches_lang = |s: &&ResolvedServer| -> bool {
        s.audio_mode == requested_mode
            && s.audio_language.eq_ignore_ascii_case(requested_audio_language)
            && !s.streams.is_empty()
            && !failed_server_keys
                .iter()
                .any(|f| f == &format!("{}:{}", s.provider_id, s.server_name))
    };

    if let Some(pref) = preferred_provider {
        if let Some(s) = servers.iter().find(|s| s.provider_id == pref && matches_lang(s)) {
            return Some(s);
        }
    }
    servers.iter().find(matches_lang)
}

/// Select the best quality stream matching user preference (e.g., "1080p", "720p", "480p", "auto").
pub fn select_stream_quality<'a>(streams: &'a [EpisodeStream], preferred: &str) -> Option<&'a EpisodeStream> {
    if streams.is_empty() {
        return None;
    }
    if preferred.eq_ignore_ascii_case("auto") {
        if let Some(auto) = streams.iter().find(|s| s.quality.eq_ignore_ascii_case("auto")) {
            return Some(auto);
        }
        return streams.iter().max_by_key(|s| s.height.unwrap_or(0));
    }
    if let Some(exact) = streams.iter().find(|s| s.quality.eq_ignore_ascii_case(preferred)) {
        return Some(exact);
    }
    let target_h: u32 = preferred.trim_end_matches('p').parse().unwrap_or(1080);
    streams
        .iter()
        .min_by_key(|s| s.height.unwrap_or(720).abs_diff(target_h))
}

fn merge_episodes(target: &mut BTreeMap<i64, ProviderEpisode>, incoming: Vec<ProviderEpisode>) {
    for ep in incoming {
        let key = (ep.episode_number * 100.0).round() as i64;
        if let Some(existing) = target.get_mut(&key) {
            for m in ep.available_modes {
                if !existing.available_modes.contains(&m) {
                    existing.available_modes.push(m);
                }
            }
            for st in ep.dub_studios {
                if !existing.dub_studios.contains(&st) {
                    existing.dub_studios.push(st);
                }
            }
            if existing.title.is_none() {
                existing.title = ep.title;
            }
            if existing.title_en.is_none() {
                existing.title_en = ep.title_en;
            }
            if existing.title_ru.is_none() {
                existing.title_ru = ep.title_ru;
            }
            if existing.anime_title_ru.is_none() {
                existing.anime_title_ru = ep.anime_title_ru;
            }
            for srv in ep.servers {
                let dup = existing.servers.iter().any(|s| {
                    s.provider_id == srv.provider_id
                        && s.server_name == srv.server_name
                        && s.audio_mode == srv.audio_mode
                        && s.audio_language == srv.audio_language
                        && s.dub_studio == srv.dub_studio
                });
                if !dup {
                    existing.servers.push(srv);
                }
            }
        } else {
            target.insert(key, ep);
        }
    }
}

pub fn pick_best_aniliberty_release(
    val: &Value,
    titles: &[String],
    expected_mal_id: Option<i64>,
    expected_year: Option<i32>,
) -> Option<i64> {
    let arr = val.as_array()?;
    let mut best: Option<(usize, i64)> = None;
    for item in arr {
        let id = item.get("id")?.as_i64()?;
        let cand_mal_id = item.pointer("/mal/id").and_then(Value::as_i64);
        let cand_year = item.get("year").and_then(Value::as_i64).map(|y| y as i32);
        let names: Vec<String> = [
            item.pointer("/name/english").and_then(Value::as_str),
            item.pointer("/name/main").and_then(Value::as_str),
            item.pointer("/name/alternative").and_then(Value::as_str),
        ]
        .into_iter()
        .flatten()
        .map(str::to_owned)
        .collect();
        let score = score_candidate_match(
            &names,
            titles,
            expected_mal_id,
            cand_mal_id,
            expected_year,
            cand_year,
        );
        if score >= 60 && best.is_none_or(|(bs, _)| score > bs) {
            best = Some((score, id));
        }
    }
    best.map(|(_, id)| id)
}

pub fn parse_aniliberty_release(val: &Value) -> Vec<ProviderEpisode> {
    let release_id = val.get("id").and_then(Value::as_i64).unwrap_or(0).to_string();
    let anime_title_ru = val
        .pointer("/name/main")
        .and_then(Value::as_str)
        .filter(|s| !s.trim().is_empty())
        .map(str::to_owned);
    let Some(eps) = val.get("episodes").and_then(Value::as_array) else {
        return Vec::new();
    };
    eps.iter()
        .filter_map(|e| {
            let ordinal = e.get("ordinal")?.as_f64()?;
            if ordinal < 1.0 {
                return None;
            }
            let raw_name = e.get("name").and_then(Value::as_str).unwrap_or("");
            if is_non_regular_episode_label(raw_name) {
                return None;
            }
            let mut streams = Vec::new();
            for (field, label, height) in [
                ("hls_1080", "1080p", 1080u32),
                ("hls_720", "720p", 720u32),
                ("hls_480", "480p", 480u32),
            ] {
                if let Some(u) = e.get(field).and_then(Value::as_str).filter(|s| s.starts_with("http")) {
                    streams.push(EpisodeStream {
                        url: u.to_owned(),
                        format: "hls".into(),
                        quality: label.into(),
                        height: Some(height),
                        headers: BTreeMap::new(),
                        audio_url: None,
                    });
                }
            }
            if streams.is_empty() {
                return None;
            }
            let mut skips = Vec::new();
            if let (Some(s), Some(end)) = (
                e.pointer("/opening/start").and_then(Value::as_f64),
                e.pointer("/opening/stop").and_then(Value::as_f64),
            ) {
                if end > s {
                    skips.push(SkipInterval {
                        kind: "op".into(),
                        start_seconds: s,
                        end_seconds: end,
                    });
                }
            }
            if let (Some(s), Some(end)) = (
                e.pointer("/ending/start").and_then(Value::as_f64),
                e.pointer("/ending/stop").and_then(Value::as_f64),
            ) {
                if end > s {
                    skips.push(SkipInterval {
                        kind: "ed".into(),
                        start_seconds: s,
                        end_seconds: end,
                    });
                }
            }
            let server = ResolvedServer {
                provider_id: "aniliberty".into(),
                provider_name: "AniLiberty".into(),
                server_name: "AniLiberty HLS".into(),
                audio_mode: AudioMode::RuDub,
                audio_language: "ru".into(),
                dub_studio: Some("AniLiberty".into()),
                streams,
                subtitles: Vec::new(),
                skip_intervals: skips,
                downloadable: false,
            };
            let title_ru = e
                .get("name")
                .and_then(Value::as_str)
                .filter(|s| !s.trim().is_empty())
                .map(str::to_owned);
            let title_en = e
                .get("name_english")
                .and_then(Value::as_str)
                .filter(|s| !s.trim().is_empty())
                .map(str::to_owned);
            Some(ProviderEpisode {
                provider_id: "aniliberty".into(),
                provider_release_id: release_id.clone(),
                episode_number: ordinal,
                title: title_en.clone(),
                title_en,
                title_ru,
                anime_title_ru: anime_title_ru.clone(),
                duration_seconds: e.get("duration").and_then(Value::as_f64),
                available_modes: vec![AudioMode::RuDub],
                dub_studios: vec!["AniLiberty".into()],
                servers: vec![server],
            })
        })
        .collect()
}

pub fn parse_jellyfin_episodes(base: &str, token: &str, series_id: &str, val: &Value) -> Vec<ProviderEpisode> {
    let Some(items) = val.get("Items").and_then(Value::as_array) else {
        return Vec::new();
    };
    let mut headers = BTreeMap::new();
    headers.insert("X-Emby-Token".into(), token.to_owned());

    items
        .iter()
        .filter_map(|item| {
            let item_id = item.get("Id")?.as_str()?;
            let ep_num = item.get("IndexNumber").and_then(Value::as_f64).unwrap_or(1.0);
            let title = item.get("Name").and_then(Value::as_str).map(str::to_owned);
            let duration_secs = item
                .get("RunTimeTicks")
                .and_then(Value::as_f64)
                .map(|t| t / 10_000_000.0);

            let mut modes = Vec::new();
            let mut servers = Vec::new();
            let mut external_subs = Vec::new();
            let mut audio_langs = Vec::new();

            if let Some(streams) = item.pointer("/MediaSources/0/MediaStreams").and_then(Value::as_array) {
                for ms in streams {
                    let kind = ms.get("Type").and_then(Value::as_str).unwrap_or("");
                    let lang = ms.get("Language").and_then(Value::as_str).unwrap_or("und").to_lowercase();
                    if kind == "Audio" {
                        audio_langs.push(lang);
                    } else if kind == "Subtitle" {
                        if let Some(idx) = ms.get("Index").and_then(Value::as_i64) {
                            let codec = ms.get("Codec").and_then(Value::as_str).unwrap_or("srt");
                            let ext = if codec.contains("ass") { "ass" } else { "vtt" };
                            let sub_url = format!("{base}/Videos/{item_id}/{item_id}/Subtitles/{idx}/Stream.{ext}");
                            external_subs.push(ExternalSubtitle {
                                url: sub_url,
                                label: ms
                                    .get("DisplayTitle")
                                    .and_then(Value::as_str)
                                    .unwrap_or(&lang)
                                    .to_owned(),
                                language: normalize_iso_lang(&lang),
                                format: ext.into(),
                            });
                        }
                    }
                }
            }

            if audio_langs.is_empty() {
                audio_langs.push("ja".into());
            }

            let direct_url = format!("{base}/Videos/{item_id}/stream?static=true");
            let hls_url = format!("{base}/Videos/{item_id}/master.m3u8");

            for lang in audio_langs {
                let iso = normalize_iso_lang(&lang);
                let mode = match iso.as_str() {
                    "en" => AudioMode::Dub,
                    "ru" => AudioMode::RuDub,
                    _ => AudioMode::Sub,
                };
                if !modes.contains(&mode) {
                    modes.push(mode);
                }
                servers.push(ResolvedServer {
                    provider_id: "jellyfin".into(),
                    provider_name: "Jellyfin".into(),
                    server_name: format!("Jellyfin Direct ({})", iso.to_uppercase()),
                    audio_mode: mode,
                    audio_language: iso,
                    dub_studio: None,
                    streams: vec![
                        EpisodeStream {
                            url: direct_url.clone(),
                            format: "mp4".into(),
                            quality: "source".into(),
                            height: Some(1080),
                            headers: headers.clone(),
                            audio_url: None,
                        },
                        EpisodeStream {
                            url: hls_url.clone(),
                            format: "hls".into(),
                            quality: "auto".into(),
                            height: None,
                            headers: headers.clone(),
                            audio_url: None,
                        },
                    ],
                    subtitles: external_subs.clone(),
                    skip_intervals: Vec::new(),
                    downloadable: true,
                });
            }

            Some(ProviderEpisode {
                provider_id: "jellyfin".into(),
                provider_release_id: series_id.to_owned(),
                episode_number: ep_num,
                title: title.clone(),
                title_en: title,
                title_ru: None,
                anime_title_ru: None,
                duration_seconds: duration_secs,
                available_modes: modes,
                dub_studios: Vec::new(),
                servers,
            })
        })
        .collect()
}

fn normalize_iso_lang(raw: &str) -> String {
    let lower = raw.to_ascii_lowercase();
    if lower.starts_with("jp") || lower.starts_with("ja") {
        "ja".into()
    } else if lower.starts_with("en") {
        "en".into()
    } else if lower.starts_with("ru") {
        "ru".into()
    } else {
        lower
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fallback_never_silently_changes_audio_language() {
        let servers = vec![
            ResolvedServer {
                provider_id: "aniliberty".into(),
                provider_name: "AniLiberty".into(),
                server_name: "HLS".into(),
                audio_mode: AudioMode::RuDub,
                audio_language: "ru".into(),
                dub_studio: Some("AniLiberty".into()),
                streams: vec![EpisodeStream {
                    url: "https://example.invalid/ru.m3u8".into(),
                    format: "hls".into(),
                    quality: "1080p".into(),
                    height: Some(1080),
                    headers: BTreeMap::new(),
                    audio_url: None,
                }],
                subtitles: vec![],
                skip_intervals: vec![],
                downloadable: false,
            },
            ResolvedServer {
                provider_id: "anizone".into(),
                provider_name: "AniZone".into(),
                server_name: "HLS".into(),
                audio_mode: AudioMode::Sub,
                audio_language: "ja".into(),
                dub_studio: None,
                streams: vec![EpisodeStream {
                    url: "https://example.invalid/ja.m3u8".into(),
                    format: "hls".into(),
                    quality: "auto".into(),
                    height: Some(1080),
                    headers: BTreeMap::new(),
                    audio_url: None,
                }],
                subtitles: vec![],
                skip_intervals: vec![],
                downloadable: false,
            },
        ];

        let failed = vec!["anizone:HLS".to_owned()];
        let picked = select_server_with_fallback(&servers, AudioMode::Sub, "ja", None, &failed);
        assert!(picked.is_none());

        let picked_ru = select_server_with_fallback(&servers, AudioMode::RuDub, "ru", None, &failed);
        assert_eq!(picked_ru.unwrap().provider_id, "aniliberty");
    }

    #[test]
    fn parses_anizone_hls_languages_and_aniliberty_release() {
        let m3u8 = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"en\",URI=\"a.m3u8\"\n#EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE=\"ja\",URI=\"b.m3u8\"\n";
        let langs = parse_hls_audio_languages(m3u8);
        assert_eq!(langs, vec!["en", "ja"]);

        let sample = serde_json::json!({
            "id": 9542,
            "episodes": [{
                "ordinal": 1,
                "name": "«Конец приключений»",
                "duration": 1560,
                "hls_480": "https://cdn.example/480.m3u8",
                "hls_720": "https://cdn.example/720.m3u8",
                "hls_1080": "https://cdn.example/1080.m3u8",
                "opening": {"start": 10.0, "stop": 100.0},
                "ending": {"start": 1400.0, "stop": 1490.0}
            }]
        });
        let eps = parse_aniliberty_release(&sample);
        assert_eq!(eps.len(), 1);
        assert_eq!(eps[0].available_modes, vec![AudioMode::RuDub]);
        let q720 = select_stream_quality(&eps[0].servers[0].streams, "720p").unwrap();
        assert_eq!(q720.height, Some(720));
    }

    #[test]
    fn parses_anizone_object_title_list_and_validates_zoko_audio() {
        let html = r#"<script>const x = { items: JSON.parse('[{\"slug\":\"jjk-01\",\"main_title\":\"Jujutsu Kaisen\",\"episode_count\":\"24\",\"title_list\":{\"0\":\"Sorcery Fight\",\"1\":\"Магическая битва\"}}]') };</script>"#;
        let matched = parse_anizone_search(html, &["Sorcery Fight".into()]).unwrap();
        assert_eq!(matched.slug, "jjk-01");
        assert_eq!(matched.episode_count, Some(24));

        // Zoko payload claiming default_audio="ja" must NOT pass ENG DUB ("en") without an "en" HLS audio group!
        let ja_payload = serde_json::json!({ "default_audio": "ja" });
        let empty_tracks = BTreeMap::new();
        assert!(validate_zoko_audio_payload(&ja_payload, &empty_tracks, "ja"));
        assert!(!validate_zoko_audio_payload(&ja_payload, &empty_tracks, "en"));

        let mut demuxed = BTreeMap::new();
        demuxed.insert("en".into(), "https://zoko.invalid/en.m3u8".into());
        assert!(validate_zoko_audio_payload(&ja_payload, &demuxed, "en"));

        // Generic bare "dub" rejected for "ja" SUB, accepted for "en" DUB
        let dub_payload = serde_json::json!({ "default_audio": "dub" });
        assert!(!validate_zoko_audio_payload(&dub_payload, &empty_tracks, "ja"));
        assert!(validate_zoko_audio_payload(&dub_payload, &empty_tracks, "en"));
    }

    #[test]
    fn perf_tracker_ranks_fastest_and_requires_two_samples() {
        let tracker = ProviderPerfTracker::default();
        tracker.record_success("zoko", 250); // 1 sample -> gets penalty
        tracker.record_success("anizone", 400);
        tracker.record_success("anizone", 420); // 2 samples -> promoted ahead of 1-sample provider
        let ranked = tracker.ranked_provider_ids(
            PreferredSourcePolicy::Fastest,
            &["aniliberty", "anizone", "zoko"],
        );
        assert_eq!(ranked[0], "anizone");
    }

    #[test]
    fn rejects_naruto_shippuden_when_resolving_naruto_and_blocks_special_collisions() {
        let aniliberty_search = serde_json::json!([
            {
                "id": 413,
                "year": 2007,
                "mal": { "id": 1735 },
                "name": {
                    "main": "Наруто Ураганные хроники",
                    "english": "Naruto: Shippuuden"
                }
            }
        ]);
        // Resolving Naruto (MAL 20) MUST NOT match Naruto: Shippuuden (MAL 1735)!
        assert_eq!(
            pick_best_aniliberty_release(&aniliberty_search, &["NARUTO".into(), "Naruto".into()], Some(20), Some(2002)),
            None
        );
        // Resolving Naruto: Shippuuden (MAL 1735) matches cleanly!
        assert_eq!(
            pick_best_aniliberty_release(&aniliberty_search, &["NARUTO: Shippuuden".into()], Some(1735), Some(2007)),
            Some(413)
        );
        // Even without MAL ID, sequel markers reject Shippuden -> OG Naruto
        assert_eq!(
            pick_best_aniliberty_release(&aniliberty_search, &["Naruto".into()], None, None),
            None
        );
    }
}
