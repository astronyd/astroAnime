//! Canonical audio language normalization, 5-tier preference resolution,
//! and strict single-provider locking across all playback paths.

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};

use crate::models::{AudioMode, EpisodeStream, ResolvedServer};

/// Canonical audio language normalizer separating UI labels from stream/track ISO codes.
/// Never infers English from a bare `"dub"` string without provider confirmation.
pub fn normalize_audio_language(raw: Option<&str>) -> Option<String> {
    let clean = raw?.trim().to_ascii_lowercase();
    if clean.is_empty() {
        return None;
    }
    let base = clean
        .split(['-', '_'])
        .next()
        .unwrap_or("")
        .trim();

    if matches!(
        clean.as_str(),
        "ja" | "jp" | "jpn" | "japanese" | "original" | "sub" | "ja-jp"
    ) || matches!(base, "ja" | "jp" | "jpn")
    {
        return Some("ja".into());
    }
    if matches!(
        clean.as_str(),
        "en" | "eng" | "english" | "eng dub" | "english dub" | "en-us" | "en-gb"
    ) || matches!(base, "en" | "eng")
    {
        return Some("en".into());
    }
    if matches!(
        clean.as_str(),
        "ru" | "rus" | "russian" | "ru dub" | "russian dub" | "ru-ru"
    ) || matches!(base, "ru" | "rus")
    {
        return Some("ru".into());
    }
    if clean == "dub" {
        // Generic "dub" alone is ambiguous without provider context
        return None;
    }
    let mapped = match base {
        "de" | "ger" | "deu" => "de",
        "fr" | "fra" | "fre" => "fr",
        "es" | "spa" => {
            if clean == "es-419" {
                "es-419"
            } else {
                "es"
            }
        }
        "pt" | "por" => {
            if clean == "pt-br" {
                "pt-br"
            } else {
                "pt"
            }
        }
        "it" | "ita" => "it",
        "pl" | "pol" => "pl",
        "hi" | "hin" => "hi",
        "ta" | "tam" => "ta",
        "te" | "tel" => "te",
        "th" | "tha" => "th",
        _ => return Some(clean),
    };
    Some(mapped.into())
}

pub fn canonical_for_mode(mode: AudioMode) -> &'static str {
    match mode {
        AudioMode::Sub => "ja",
        AudioMode::Dub => "en",
        AudioMode::RuDub => "ru",
    }
}

pub fn mode_for_canonical(raw: Option<&str>) -> AudioMode {
    match normalize_audio_language(raw).as_deref() {
        Some("ru") => AudioMode::RuDub,
        Some("en") => AudioMode::Dub,
        _ => AudioMode::Sub,
    }
}

pub fn matches_canonical(candidate_lang: Option<&str>, desired_canonical_lang: Option<&str>) -> bool {
    match (
        normalize_audio_language(candidate_lang),
        normalize_audio_language(desired_canonical_lang),
    ) {
        (Some(c), Some(d)) => c == d,
        _ => false,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum PreferredSourcePolicy {
    #[default]
    Auto,
    Fastest,
    MostReliable,
    Specific,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SourceBehavior {
    StrictOnly,
    #[default]
    PreferWithFallback,
    AutoBest,
    AskBeforeSwitch,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum LanguageFallbackPolicy {
    #[default]
    NeverChange,
    AskBeforeChanging,
    UseSecondaryLanguage,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SkipActionMode {
    Disabled,
    #[default]
    ShowButton,
    AutoSkip,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
pub struct LanguageSourceOverride {
    pub preferred_provider_id: Option<String>,
    #[serde(default)]
    pub source_behavior: SourceBehavior,
    pub preferred_subtitle: Option<String>,
    pub preferred_dub_studio: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
pub struct PerAnimePlaybackPrefs {
    pub media_key: String,
    pub preferred_audio_mode: Option<AudioMode>,
    pub preferred_provider_id: Option<String>,
    pub preferred_dub_studio: Option<String>,
    pub preferred_subtitle: Option<String>,
    pub preferred_quality: Option<String>,
    pub skip_opening_mode: Option<SkipActionMode>,
    pub skip_ending_mode: Option<SkipActionMode>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
pub struct StreamingPlaybackPreferences {
    pub preferred_source_policy: PreferredSourcePolicy,
    pub preferred_provider_id: Option<String>,
    pub source_behavior: SourceBehavior,
    pub language_fallback_policy: LanguageFallbackPolicy,
    pub preferred_dub_studio: Option<String>,
    pub skip_opening_mode: SkipActionMode,
    pub skip_ending_mode: SkipActionMode,
    pub skip_auto_countdown_seconds: i32,
    pub remember_playback_position: bool,
    pub remember_playback_speed: bool,
    pub preload_next_episode: bool,
    pub quick_play_enabled: bool,
    pub remember_per_anime: bool,
    pub language_overrides: BTreeMap<String, LanguageSourceOverride>,
}

impl Default for StreamingPlaybackPreferences {
    fn default() -> Self {
        Self {
            preferred_source_policy: PreferredSourcePolicy::Auto,
            preferred_provider_id: None,
            source_behavior: SourceBehavior::PreferWithFallback,
            language_fallback_policy: LanguageFallbackPolicy::NeverChange,
            preferred_dub_studio: None,
            skip_opening_mode: SkipActionMode::ShowButton,
            skip_ending_mode: SkipActionMode::ShowButton,
            skip_auto_countdown_seconds: 3,
            remember_playback_position: true,
            remember_playback_speed: true,
            preload_next_episode: true,
            quick_play_enabled: true,
            remember_per_anime: true,
            language_overrides: BTreeMap::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EffectivePlaybackPreferences {
    pub audio_mode: AudioMode,
    pub audio_language: String,
    pub preferred_provider_id: Option<String>,
    pub source_behavior: SourceBehavior,
    pub is_strict_provider_lock: bool,
    pub preferred_quality: String,
    pub preferred_subtitle: String,
    pub preferred_dub_studio: Option<String>,
    pub skip_opening_mode: SkipActionMode,
    pub skip_ending_mode: SkipActionMode,
    pub skip_auto_countdown_seconds: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum ServerSelectionOutcome {
    Selected {
        server: ResolvedServer,
        stream: EpisodeStream,
    },
    UnavailableFromPreferredSource {
        provider_id: String,
        mode: AudioMode,
    },
    LanguageUnavailableFromPreferredSource {
        provider_id: String,
        mode: AudioMode,
    },
    NoCompatibleSource {
        mode: AudioMode,
    },
}

/// Resolve the strict 5-tier preference hierarchy:
/// 1. Explicit active playback selection
/// 2. Saved per-anime override
/// 3. Language-specific override (`ja` / `en` / `ru`)
/// 4. Global defaults
/// 5. Compatible automatic selection (unless `StrictOnly`)
#[allow(clippy::too_many_arguments)]
pub fn resolve_effective_preferences(
    streaming: &StreamingPlaybackPreferences,
    per_anime_prefs: &BTreeMap<String, PerAnimePlaybackPrefs>,
    primary_audio: &str,
    primary_subtitle: &str,
    global_quality: &str,
    media_key: Option<&str>,
    explicit_audio_mode: Option<AudioMode>,
    explicit_provider_id: Option<&str>,
    explicit_quality: Option<&str>,
    explicit_subtitle: Option<&str>,
    explicit_studio: Option<&str>,
) -> EffectivePlaybackPreferences {
    let anime_pref = if streaming.remember_per_anime {
        media_key.and_then(|k| per_anime_prefs.get(k))
    } else {
        None
    };

    let global_mode = mode_for_canonical(Some(primary_audio));
    let audio_mode = explicit_audio_mode
        .or_else(|| anime_pref.and_then(|p| p.preferred_audio_mode))
        .unwrap_or(global_mode);
    let audio_language = canonical_for_mode(audio_mode).to_owned();
    let lang_override = streaming.language_overrides.get(&audio_language);

    let raw_provider = explicit_provider_id
        .map(str::to_owned)
        .or_else(|| anime_pref.and_then(|p| p.preferred_provider_id.clone()))
        .or_else(|| lang_override.and_then(|l| l.preferred_provider_id.clone()))
        .or_else(|| streaming.preferred_provider_id.clone());

    let preferred_provider_id = raw_provider
        .map(|s| s.trim().to_owned())
        .filter(|s| !s.is_empty() && !s.eq_ignore_ascii_case("auto"));

    let effective_behavior = if explicit_provider_id.is_some() && preferred_provider_id.is_some() {
        SourceBehavior::PreferWithFallback
    } else if anime_pref.and_then(|p| p.preferred_provider_id.as_ref()).is_some() {
        lang_override
            .map(|l| l.source_behavior)
            .unwrap_or(streaming.source_behavior)
    } else if lang_override.and_then(|l| l.preferred_provider_id.as_ref()).is_some() {
        lang_override.map(|l| l.source_behavior).unwrap_or(streaming.source_behavior)
    } else {
        streaming.source_behavior
    };

    let is_strict_provider_lock =
        effective_behavior == SourceBehavior::StrictOnly && preferred_provider_id.is_some();

    let preferred_quality = explicit_quality
        .map(str::to_owned)
        .or_else(|| anime_pref.and_then(|p| p.preferred_quality.clone()))
        .unwrap_or_else(|| global_quality.to_owned());

    let preferred_subtitle = explicit_subtitle
        .map(str::to_owned)
        .or_else(|| anime_pref.and_then(|p| p.preferred_subtitle.clone()))
        .or_else(|| lang_override.and_then(|l| l.preferred_subtitle.clone()))
        .unwrap_or_else(|| primary_subtitle.to_owned());

    let preferred_dub_studio = explicit_studio
        .map(str::to_owned)
        .or_else(|| anime_pref.and_then(|p| p.preferred_dub_studio.clone()))
        .or_else(|| lang_override.and_then(|l| l.preferred_dub_studio.clone()))
        .or_else(|| streaming.preferred_dub_studio.clone())
        .filter(|s| !s.trim().is_empty() && !s.eq_ignore_ascii_case("any"));

    let skip_opening_mode = anime_pref
        .and_then(|p| p.skip_opening_mode)
        .unwrap_or(streaming.skip_opening_mode);
    let skip_ending_mode = anime_pref
        .and_then(|p| p.skip_ending_mode)
        .unwrap_or(streaming.skip_ending_mode);

    EffectivePlaybackPreferences {
        audio_mode,
        audio_language,
        preferred_provider_id,
        source_behavior: effective_behavior,
        is_strict_provider_lock,
        preferred_quality,
        preferred_subtitle,
        preferred_dub_studio,
        skip_opening_mode,
        skip_ending_mode,
        skip_auto_countdown_seconds: streaming.skip_auto_countdown_seconds.clamp(1, 10),
    }
}

pub fn select_stream_for_preference<'a>(
    streams: &'a [EpisodeStream],
    preferred: &str,
) -> Option<&'a EpisodeStream> {
    if streams.is_empty() {
        return None;
    }
    let pref = preferred.trim().to_ascii_lowercase();
    if pref == "auto" {
        if let Some(auto) = streams.iter().find(|s| s.quality.eq_ignore_ascii_case("auto")) {
            return Some(auto);
        }
        return streams.iter().max_by_key(|s| s.height.unwrap_or(0));
    }
    if pref == "highest" {
        return streams
            .iter()
            .filter(|s| !s.quality.eq_ignore_ascii_case("auto"))
            .max_by_key(|s| s.height.unwrap_or(1080))
            .or_else(|| streams.first());
    }
    if pref == "data_saver" {
        return streams
            .iter()
            .filter(|s| s.height.is_some())
            .min_by_key(|s| s.height.unwrap_or(1080))
            .or_else(|| streams.last());
    }
    if let Some(exact) = streams.iter().find(|s| s.quality.eq_ignore_ascii_case(&pref)) {
        return Some(exact);
    }
    let target_h: u32 = pref.trim_end_matches('p').parse().unwrap_or(1080);
    streams
        .iter()
        .filter(|s| s.height.is_some())
        .min_by_key(|s| s.height.unwrap_or(720).abs_diff(target_h))
        .or_else(|| streams.first())
}

fn pick_by_studio<'a>(servers: &[&'a ResolvedServer], studio: Option<&str>) -> &'a ResolvedServer {
    if let Some(st) = studio.filter(|s| !s.trim().is_empty() && !s.eq_ignore_ascii_case("any")) {
        if let Some(found) = servers
            .iter()
            .find(|s| s.dub_studio.as_deref().is_some_and(|x| x.eq_ignore_ascii_case(st)))
        {
            return found;
        }
    }
    servers[0]
}

/// Strictly select a server & stream honoring requested `AudioMode` / canonical language
/// and `is_strict_provider_lock`. Never substitutes SUB <-> ENG DUB <-> RU DUB.
pub fn select_server_and_stream(
    servers: &[ResolvedServer],
    prefs: &EffectivePlaybackPreferences,
    ranking_order: &[String],
    failed_server_keys: &BTreeSet<String>,
) -> ServerSelectionOutcome {
    let non_failed: Vec<&ResolvedServer> = servers
        .iter()
        .filter(|s| {
            !s.streams.is_empty()
                && !failed_server_keys.contains(&format!("{}:{}", s.provider_id, s.server_name))
        })
        .collect();

    if prefs.is_strict_provider_lock {
        if let Some(ref locked_id) = prefs.preferred_provider_id {
            let provider_servers: Vec<&ResolvedServer> = non_failed
                .iter()
                .copied()
                .filter(|s| s.provider_id.eq_ignore_ascii_case(locked_id))
                .collect();
            if provider_servers.is_empty() {
                let ru_only = locked_id.eq_ignore_ascii_case("aniliberty")
                    || locked_id.eq_ignore_ascii_case("animevost");
                return if ru_only && prefs.audio_mode != AudioMode::RuDub {
                    ServerSelectionOutcome::LanguageUnavailableFromPreferredSource {
                        provider_id: locked_id.clone(),
                        mode: prefs.audio_mode,
                    }
                } else {
                    ServerSelectionOutcome::UnavailableFromPreferredSource {
                        provider_id: locked_id.clone(),
                        mode: prefs.audio_mode,
                    }
                };
            }
            let lang_matching: Vec<&ResolvedServer> = provider_servers
                .into_iter()
                .filter(|s| {
                    s.audio_mode == prefs.audio_mode
                        && matches_canonical(Some(&s.audio_language), Some(&prefs.audio_language))
                })
                .collect();
            if lang_matching.is_empty() {
                return ServerSelectionOutcome::LanguageUnavailableFromPreferredSource {
                    provider_id: locked_id.clone(),
                    mode: prefs.audio_mode,
                };
            }
            let chosen = pick_by_studio(&lang_matching, prefs.preferred_dub_studio.as_deref());
            let Some(stream) = select_stream_for_preference(&chosen.streams, &prefs.preferred_quality)
            else {
                return ServerSelectionOutcome::UnavailableFromPreferredSource {
                    provider_id: locked_id.clone(),
                    mode: prefs.audio_mode,
                };
            };
            return ServerSelectionOutcome::Selected {
                server: chosen.clone(),
                stream: stream.clone(),
            };
        }
    }

    let matching: Vec<&ResolvedServer> = non_failed
        .into_iter()
        .filter(|s| {
            s.audio_mode == prefs.audio_mode
                && matches_canonical(Some(&s.audio_language), Some(&prefs.audio_language))
        })
        .collect();
    if matching.is_empty() {
        return ServerSelectionOutcome::NoCompatibleSource {
            mode: prefs.audio_mode,
        };
    }

    if let Some(ref pref_id) = prefs.preferred_provider_id {
        let pref_matches: Vec<&ResolvedServer> = matching
            .iter()
            .copied()
            .filter(|s| s.provider_id.eq_ignore_ascii_case(pref_id))
            .collect();
        if !pref_matches.is_empty() {
            let chosen = pick_by_studio(&pref_matches, prefs.preferred_dub_studio.as_deref());
            if let Some(stream) = select_stream_for_preference(&chosen.streams, &prefs.preferred_quality) {
                return ServerSelectionOutcome::Selected {
                    server: chosen.clone(),
                    stream: stream.clone(),
                };
            }
        }
    }

    let mut ordered = matching;
    if !ranking_order.is_empty() {
        ordered.sort_by_key(|s| {
            ranking_order
                .iter()
                .position(|id| id.eq_ignore_ascii_case(&s.provider_id))
                .unwrap_or(usize::MAX)
        });
    }

    let chosen = pick_by_studio(&ordered, prefs.preferred_dub_studio.as_deref());
    let Some(stream) = select_stream_for_preference(&chosen.streams, &prefs.preferred_quality) else {
        return ServerSelectionOutcome::NoCompatibleSource {
            mode: prefs.audio_mode,
        };
    };
    ServerSelectionOutcome::Selected {
        server: chosen.clone(),
        stream: stream.clone(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_server(pid: &str, mode: AudioMode, lang: &str, studio: Option<&str>) -> ResolvedServer {
        ResolvedServer {
            provider_id: pid.into(),
            provider_name: pid.into(),
            server_name: format!("{pid}-hls"),
            audio_mode: mode,
            audio_language: lang.into(),
            dub_studio: studio.map(str::to_owned),
            streams: vec![
                EpisodeStream {
                    url: format!("https://{pid}.invalid/720.m3u8"),
                    format: "hls".into(),
                    quality: "720p".into(),
                    height: Some(720),
                    headers: BTreeMap::new(),
                    audio_url: None,
                },
                EpisodeStream {
                    url: format!("https://{pid}.invalid/1080.m3u8"),
                    format: "hls".into(),
                    quality: "1080p".into(),
                    height: Some(1080),
                    headers: BTreeMap::new(),
                    audio_url: None,
                },
            ],
            subtitles: vec![],
            skip_intervals: vec![],
            downloadable: false,
        }
    }

    #[test]
    fn normalizer_never_guesses_bare_dub_as_english() {
        assert_eq!(normalize_audio_language(Some("jpn")), Some("ja".into()));
        assert_eq!(normalize_audio_language(Some("SUB")), Some("ja".into()));
        assert_eq!(normalize_audio_language(Some("ENG DUB")), Some("en".into()));
        assert_eq!(normalize_audio_language(Some("Russian Dub")), Some("ru".into()));
        assert_eq!(normalize_audio_language(Some("dub")), None);
        assert_eq!(normalize_audio_language(Some("Dub")), None);
    }

    #[test]
    fn five_tier_precedence_and_strict_locking() {
        let mut streaming = StreamingPlaybackPreferences::default();
        streaming.preferred_provider_id = Some("anizone".into());
        streaming.source_behavior = SourceBehavior::StrictOnly;
        streaming.language_overrides.insert(
            "ru".into(),
            LanguageSourceOverride {
                preferred_provider_id: Some("animevost".into()),
                source_behavior: SourceBehavior::StrictOnly,
                preferred_subtitle: Some("no".into()),
                preferred_dub_studio: Some("AnimeVost".into()),
            },
        );
        let mut per_anime = BTreeMap::new();
        per_anime.insert(
            "anilist:42".into(),
            PerAnimePlaybackPrefs {
                media_key: "anilist:42".into(),
                preferred_audio_mode: Some(AudioMode::RuDub),
                preferred_provider_id: Some("aniliberty".into()),
                ..Default::default()
            },
        );

        let eff_per_anime = resolve_effective_preferences(
            &streaming,
            &per_anime,
            "ja",
            "en",
            "1080p",
            Some("anilist:42"),
            None,
            None,
            None,
            None,
            None,
        );
        assert_eq!(eff_per_anime.audio_mode, AudioMode::RuDub);
        assert_eq!(eff_per_anime.preferred_provider_id.as_deref(), Some("aniliberty"));
        assert!(eff_per_anime.is_strict_provider_lock);

        let servers = vec![mk_server("animevost", AudioMode::RuDub, "ru", Some("AnimeVost"))];
        let out = select_server_and_stream(&servers, &eff_per_anime, &[], &BTreeSet::new());
        assert!(matches!(
            out,
            ServerSelectionOutcome::UnavailableFromPreferredSource { provider_id, mode: AudioMode::RuDub }
            if provider_id == "aniliberty"
        ));
    }
}
