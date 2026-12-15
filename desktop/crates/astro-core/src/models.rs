//! Shared domain models across astroAnime backend, database, providers, and UI.

use std::collections::BTreeMap;

use astro_mpv::{HwdecMode, SubtitleAppearance};
use serde::{Deserialize, Serialize};

use crate::preferences::{PerAnimePlaybackPrefs, StreamingPlaybackPreferences};
use crate::privacy::PrivacyPolicy;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LibraryStatus {
    Watching,
    Completed,
    Planning,
    OnHold,
    Dropped,
}

impl LibraryStatus {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Watching => "watching",
            Self::Completed => "completed",
            Self::Planning => "planning",
            Self::OnHold => "on_hold",
            Self::Dropped => "dropped",
        }
    }

    pub fn from_db(s: &str) -> Self {
        match s {
            "watching" => Self::Watching,
            "completed" => Self::Completed,
            "planning" => Self::Planning,
            "on_hold" => Self::OnHold,
            "dropped" => Self::Dropped,
            _ => Self::Planning,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AudioMode {
    Sub,
    Dub,
    RuDub,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AnimeSummary {
    pub id: i64,
    pub mal_id: Option<i64>,
    pub title_romaji: String,
    pub title_english: Option<String>,
    pub title_native: Option<String>,
    #[serde(default)]
    pub title_ru: Option<String>,
    pub synonyms: Vec<String>,
    pub cover_url: Option<String>,
    pub banner_url: Option<String>,
    pub format: Option<String>,
    pub status: Option<String>,
    pub episodes: Option<i32>,
    pub season: Option<String>,
    pub season_year: Option<i32>,
    pub average_score: Option<i32>,
    pub genres: Vec<String>,
    pub description: Option<String>,
    pub next_airing_episode: Option<i32>,
    pub next_airing_at: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RelatedAnime {
    pub id: i64,
    pub relation_type: String,
    pub title: String,
    pub cover_url: Option<String>,
    pub format: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CharacterInfo {
    pub name: String,
    pub native_name: Option<String>,
    pub role: String,
    pub image_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AnimeDetail {
    pub summary: AnimeSummary,
    pub studios: Vec<String>,
    pub duration_minutes: Option<i32>,
    pub relations: Vec<RelatedAnime>,
    pub characters: Vec<CharacterInfo>,
    #[serde(default)]
    pub episode_titles_en: BTreeMap<i32, String>,
    pub from_cache: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SearchFilter {
    pub query: Option<String>,
    pub genre: Option<String>,
    pub format: Option<String>,
    pub year: Option<i32>,
    pub season: Option<String>,
    pub status: Option<String>,
    pub sort: Option<String>,
    pub page: i32,
    pub per_page: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EpisodeStream {
    pub url: String,
    pub format: String, // "hls", "dash", "mp4", "local"
    pub quality: String, // "1080p", "720p", "480p", "auto", "source"
    pub height: Option<u32>,
    pub headers: BTreeMap<String, String>,
    #[serde(default)]
    pub audio_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExternalSubtitle {
    pub url: String,
    pub label: String,
    pub language: String,
    pub format: String, // "srt", "ass", "ssa", "vtt"
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SkipInterval {
    pub kind: String, // "op" | "ed"
    pub start_seconds: f64,
    pub end_seconds: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResolvedServer {
    pub provider_id: String,
    pub provider_name: String,
    pub server_name: String,
    pub audio_mode: AudioMode,
    pub audio_language: String, // "ja", "en", "ru"
    pub dub_studio: Option<String>,
    pub streams: Vec<EpisodeStream>,
    pub subtitles: Vec<ExternalSubtitle>,
    pub skip_intervals: Vec<SkipInterval>,
    pub downloadable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProviderEpisode {
    pub provider_id: String,
    pub provider_release_id: String,
    pub episode_number: f64,
    pub title: Option<String>,
    #[serde(default)]
    pub title_en: Option<String>,
    #[serde(default)]
    pub title_ru: Option<String>,
    #[serde(default)]
    pub anime_title_ru: Option<String>,
    pub duration_seconds: Option<f64>,
    pub available_modes: Vec<AudioMode>,
    pub dub_studios: Vec<String>,
    pub servers: Vec<ResolvedServer>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProviderHealth {
    pub provider_id: String,
    pub name: String,
    pub enabled: bool,
    pub reachable: bool,
    pub latency_ms: Option<u64>,
    pub languages: Vec<String>,
    pub note: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LibraryEntry {
    pub media_key: String,
    pub anilist_id: Option<i64>,
    pub mal_id: Option<i64>,
    pub title: String,
    pub title_native: Option<String>,
    pub title_english: Option<String>,
    pub cover_url: Option<String>,
    pub status: LibraryStatus,
    pub favorite: bool,
    pub progress_episodes: i32,
    pub total_episodes: Option<i32>,
    pub rating: Option<f64>,
    pub notes: String,
    pub rewatch_count: i32,
    pub completed_at: Option<String>,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WatchHistoryEntry {
    pub id: i64,
    pub media_key: String,
    pub title: String,
    pub cover_url: Option<String>,
    pub episode_number: f64,
    pub episode_title: Option<String>,
    pub source_kind: String, // "local", "aniliberty", "jellyfin", "archive_org", "direct_url"
    pub source_ref: String,
    pub position_seconds: f64,
    pub duration_seconds: f64,
    pub audio_language: Option<String>,
    pub subtitle_language: Option<String>,
    pub watched_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CustomCollection {
    pub id: String,
    pub name: String,
    pub description: String,
    pub media_keys: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LocalMediaItem {
    pub id: i64,
    pub file_path: String,
    pub folder_root: String,
    pub anime_title: String,
    pub season_number: i32,
    pub episode_number: f64,
    pub file_size_bytes: i64,
    pub poster_path: Option<String>,
    pub external_subtitles: Vec<ExternalSubtitle>,
    pub missing: bool,
    pub duplicate_group: Option<String>,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DownloadItem {
    pub id: String,
    pub media_key: String,
    pub title: String,
    pub episode_number: f64,
    pub provider_id: String,
    pub source_url: String,
    pub quality: String,
    pub audio_language: String,
    pub target_path: String,
    pub status: String, // "queued", "downloading", "paused", "completed", "failed"
    pub bytes_downloaded: u64,
    pub total_bytes: Option<u64>,
    pub sha256: Option<String>,
    pub error: Option<String>,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct JellyfinConfig {
    pub server_url: String,
    pub username: String,
    pub user_id: Option<String>,
    /// Token is stored in OS Keyring / Android Keystore — never persisted in settings JSON.
    #[serde(skip_serializing)]
    pub api_token: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LanguagePreferences {
    pub ui_language: String, // "en", "ru"
    pub primary_audio: String, // "ja"
    pub primary_subtitle: String, // "en"
    pub secondary_audio: String, // "en"
    pub alternative_audio: String, // "ru"
    pub preferred_quality: String, // "1080p"
    pub auto_fallback: bool,
}

impl Default for LanguagePreferences {
    fn default() -> Self {
        Self {
            ui_language: "en".into(),
            primary_audio: "ja".into(),
            primary_subtitle: "en".into(),
            secondary_audio: "en".into(),
            alternative_audio: "ru".into(),
            preferred_quality: "1080p".into(),
            auto_fallback: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HomeSectionConfig {
    pub id: String,
    pub enabled: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppSettings {
    pub privacy: PrivacyPolicy,
    pub languages: LanguagePreferences,
    pub subtitles: SubtitleAppearance,
    pub hwdec: HwdecMode,
    pub volume: f64,
    pub playback_speed: f64,
    pub autoplay_next: bool,
    pub autoplay_countdown_secs: i32,
    pub skip_interval_secs: i32,
    pub auto_skip_intro: bool,
    pub reduced_motion: bool,
    pub language_learning_mode: bool,
    pub secondary_subtitle_language: String,
    pub download_dir: Option<String>,
    pub jellyfin_server_url: Option<String>,
    pub jellyfin_username: Option<String>,
    pub jellyfin_user_id: Option<String>,
    pub home_sections: Vec<HomeSectionConfig>,
    pub shortcuts: BTreeMap<String, String>,
    #[serde(default)]
    pub streaming: StreamingPlaybackPreferences,
    #[serde(default)]
    pub per_anime_prefs: BTreeMap<String, PerAnimePlaybackPrefs>,
}

impl Default for AppSettings {
    fn default() -> Self {
        let mut shortcuts = BTreeMap::new();
        shortcuts.insert("play_pause".into(), "Space".into());
        shortcuts.insert("fullscreen".into(), "F".into());
        shortcuts.insert("escape".into(), "Escape".into());
        shortcuts.insert("seek_back".into(), "ArrowLeft".into());
        shortcuts.insert("seek_forward".into(), "ArrowRight".into());
        shortcuts.insert("volume_up".into(), "ArrowUp".into());
        shortcuts.insert("volume_down".into(), "ArrowDown".into());
        shortcuts.insert("mute".into(), "M".into());
        shortcuts.insert("subtitles".into(), "S".into());
        shortcuts.insert("audio_track".into(), "A".into());
        shortcuts.insert("search".into(), "Ctrl+K".into());
        shortcuts.insert("open_file".into(), "Ctrl+O".into());
        shortcuts.insert("settings".into(), "Ctrl+,".into());

        let home_sections = [
            "hero",
            "continue_watching",
            "local_media",
            "favorites",
            "trending",
            "seasonal",
            "upcoming",
            "recommendations",
            "downloads",
        ]
        .into_iter()
        .map(|id| HomeSectionConfig {
            id: id.into(),
            enabled: true,
        })
        .collect();

        Self {
            privacy: PrivacyPolicy::default(),
            languages: LanguagePreferences::default(),
            subtitles: SubtitleAppearance::default(),
            hwdec: HwdecMode::AutoSafe,
            volume: 85.0,
            playback_speed: 1.0,
            autoplay_next: true,
            autoplay_countdown_secs: 8,
            skip_interval_secs: 10,
            auto_skip_intro: false,
            reduced_motion: false,
            language_learning_mode: false,
            secondary_subtitle_language: "ja".into(),
            download_dir: None,
            jellyfin_server_url: None,
            jellyfin_username: None,
            jellyfin_user_id: None,
            home_sections,
            shortcuts,
            streaming: StreamingPlaybackPreferences::default(),
            per_anime_prefs: BTreeMap::new(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn migrates_v011_settings_json_preserving_existing_fields() {
        let legacy = serde_json::json!({
            "privacy": PrivacyPolicy::default(),
            "languages": LanguagePreferences {
                ui_language: "ru".into(),
                primary_audio: "ru".into(),
                ..Default::default()
            },
            "subtitles": SubtitleAppearance::default(),
            "hwdec": "auto_safe",
            "volume": 72.0,
            "playback_speed": 1.25,
            "autoplay_next": false,
            "autoplay_countdown_secs": 5,
            "skip_interval_secs": 10,
            "auto_skip_intro": true,
            "reduced_motion": false,
            "language_learning_mode": false,
            "secondary_subtitle_language": "ja",
            "download_dir": null,
            "jellyfin_server_url": null,
            "jellyfin_username": null,
            "jellyfin_user_id": null,
            "home_sections": [],
            "shortcuts": {}
        });
        let migrated: AppSettings = serde_json::from_value(legacy).expect("legacy v0.1.1 settings must deserialize");
        assert_eq!(migrated.languages.ui_language, "ru");
        assert_eq!(migrated.languages.primary_audio, "ru");
        assert!((migrated.volume - 72.0).abs() < 0.01);
        assert!(!migrated.autoplay_next);
        assert!(migrated.per_anime_prefs.is_empty());
        assert_eq!(migrated.streaming.skip_auto_countdown_seconds, 3);
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupPayload {
    pub schema_version: u32,
    pub exported_at: String,
    pub app_version: String,
    pub library: Vec<LibraryEntry>,
    pub history: Vec<WatchHistoryEntry>,
    pub collections: Vec<CustomCollection>,
    pub settings: AppSettings,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncProgressEntry {
    pub media_key: String,
    pub title: String,
    pub episode_number: f64,
    pub position_seconds: f64,
    pub duration_seconds: f64,
    pub audio_language: Option<String>,
    pub subtitle_language: Option<String>,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncPayload {
    pub schema_version: u32,
    pub exported_at: String,
    pub ephemeral_session_id: String,
    pub progress_entries: Vec<SyncProgressEntry>,
}
