export type LibraryStatus = "watching" | "completed" | "planning" | "on_hold" | "dropped";
export type AudioMode = "sub" | "dub" | "ru_dub";
export type HwdecMode = "auto_safe" | "software" | "vaapi_copy";
export type PreferredSourcePolicy = "auto" | "fastest" | "most_reliable" | "specific";
export type SourceBehavior = "strict_only" | "prefer_with_fallback" | "auto_best" | "ask_before_switch";
export type LanguageFallbackPolicy = "never_change" | "ask_before_changing" | "use_secondary_language";
export type SkipActionMode = "disabled" | "show_button" | "auto_skip";

export interface LanguageSourceOverride {
  preferred_provider_id: string | null;
  source_behavior: SourceBehavior;
  preferred_subtitle: string | null;
  preferred_dub_studio: string | null;
}

export interface PerAnimePlaybackPrefs {
  media_key: string;
  preferred_audio_mode: AudioMode | null;
  preferred_provider_id: string | null;
  preferred_dub_studio: string | null;
  preferred_subtitle: string | null;
  preferred_quality: string | null;
  skip_opening_mode: SkipActionMode | null;
  skip_ending_mode: SkipActionMode | null;
}

export interface StreamingPlaybackPreferences {
  preferred_source_policy: PreferredSourcePolicy;
  preferred_provider_id: string | null;
  source_behavior: SourceBehavior;
  language_fallback_policy: LanguageFallbackPolicy;
  preferred_dub_studio: string | null;
  skip_opening_mode: SkipActionMode;
  skip_ending_mode: SkipActionMode;
  skip_auto_countdown_seconds: number;
  remember_playback_position: boolean;
  remember_playback_speed: boolean;
  preload_next_episode: boolean;
  quick_play_enabled: boolean;
  remember_per_anime: boolean;
  language_overrides: Record<string, LanguageSourceOverride>;
}

export interface EffectivePlaybackPreferences {
  audio_mode: AudioMode;
  audio_language: string;
  preferred_provider_id: string | null;
  source_behavior: SourceBehavior;
  is_strict_provider_lock: boolean;
  preferred_quality: string;
  preferred_subtitle: string;
  preferred_dub_studio: string | null;
  skip_opening_mode: SkipActionMode;
  skip_ending_mode: SkipActionMode;
  skip_auto_countdown_seconds: number;
}

export type ServerSelectionOutcome =
  | { status: "selected"; server: ResolvedServer; stream: EpisodeStream }
  | { status: "unavailable_from_preferred_source"; provider_id: string; mode: AudioMode }
  | { status: "language_unavailable_from_preferred_source"; provider_id: string; mode: AudioMode }
  | { status: "no_compatible_source"; mode: AudioMode };

export interface EpisodeResolutionResult {
  prefs: EffectivePlaybackPreferences;
  outcome: ServerSelectionOutcome;
  servers: ResolvedServer[];
}

export interface ProviderPerfSnapshot {
  provider_id: string;
  success_count: number;
  failure_count: number;
  timeout_count: number;
  median_latency_ms: number;
  composite_score: number;
}

export interface PrivacyPolicy {
  offline_mode: boolean;
  allow_metadata: boolean;
  allow_streaming: boolean;
  allow_skip_times: boolean;
  allow_remote_artwork: boolean;
  allow_downloads: boolean;
  enabled_providers: Record<string, boolean>;
}

export interface LanguagePreferences {
  ui_language: string;
  primary_audio: string;
  primary_subtitle: string;
  secondary_audio: string;
  alternative_audio: string;
  preferred_quality: string;
  auto_fallback: boolean;
}

export interface SubtitleAppearance {
  font: string;
  font_size: number;
  color: string;
  outline_color: string;
  outline_thickness: number;
  background_opacity: number;
  margin_y: number;
  margin_x: number;
  timing_offset: number;
}

export interface HomeSectionConfig {
  id: string;
  enabled: boolean;
}

export interface AppSettings {
  privacy: PrivacyPolicy;
  languages: LanguagePreferences;
  subtitles: SubtitleAppearance;
  hwdec: HwdecMode;
  volume: number;
  playback_speed: number;
  autoplay_next: boolean;
  autoplay_countdown_secs: number;
  skip_interval_secs: number;
  auto_skip_intro: boolean;
  reduced_motion: boolean;
  language_learning_mode: boolean;
  secondary_subtitle_language: string;
  download_dir: string | null;
  jellyfin_server_url: string | null;
  jellyfin_username: string | null;
  jellyfin_user_id: string | null;
  home_sections: HomeSectionConfig[];
  shortcuts: Record<string, string>;
  streaming: StreamingPlaybackPreferences;
  per_anime_prefs: Record<string, PerAnimePlaybackPrefs>;
}

export interface AnimeSummary {
  id: number;
  mal_id: number | null;
  title_romaji: string;
  title_english: string | null;
  title_native: string | null;
  title_ru?: string | null;
  synonyms: string[];
  cover_url: string | null;
  banner_url: string | null;
  format: string | null;
  status: string | null;
  episodes: number | null;
  season: string | null;
  season_year: number | null;
  average_score: number | null;
  genres: string[];
  description: string | null;
  next_airing_episode: number | null;
  next_airing_at: number | null;
}

export interface RelatedAnime {
  id: number;
  relation_type: string;
  title: string;
  cover_url: string | null;
  format: string | null;
}

export interface CharacterInfo {
  name: string;
  native_name: string | null;
  role: string;
  image_url: string | null;
}

export interface AnimeDetail {
  summary: AnimeSummary;
  studios: string[];
  duration_minutes: number | null;
  relations: RelatedAnime[];
  characters: CharacterInfo[];
  episode_titles_en?: Record<string, string>;
  from_cache: boolean;
}

export interface EpisodeStream {
  url: string;
  format: string;
  quality: string;
  height: number | null;
  headers: Record<string, string>;
  audio_url?: string | null;
}

export interface ExternalSubtitle {
  url: string;
  label: string;
  language: string;
  format: string;
}

export interface SkipInterval {
  kind: string;
  start_seconds: number;
  end_seconds: number;
}

export interface ResolvedServer {
  provider_id: string;
  provider_name: string;
  server_name: string;
  audio_mode: AudioMode;
  audio_language: string;
  dub_studio: string | null;
  streams: EpisodeStream[];
  subtitles: ExternalSubtitle[];
  skip_intervals: SkipInterval[];
  downloadable: boolean;
}

export interface ProviderEpisode {
  provider_id: string;
  provider_release_id: string;
  episode_number: number;
  title: string | null;
  title_en?: string | null;
  title_ru?: string | null;
  anime_title_ru?: string | null;
  duration_seconds: number | null;
  available_modes: AudioMode[];
  dub_studios: string[];
  servers: ResolvedServer[];
}

export interface ProviderHealth {
  provider_id: string;
  name: string;
  enabled: boolean;
  reachable: boolean;
  latency_ms: number | null;
  languages: string[];
  note: string;
}

export interface LibraryEntry {
  media_key: string;
  anilist_id: number | null;
  mal_id: number | null;
  title: string;
  title_native: string | null;
  title_english: string | null;
  cover_url: string | null;
  status: LibraryStatus;
  favorite: boolean;
  progress_episodes: number;
  total_episodes: number | null;
  rating: number | null;
  notes: string;
  rewatch_count: number;
  completed_at: string | null;
  updated_at: string;
}

export interface WatchHistoryEntry {
  id: number;
  media_key: string;
  title: string;
  cover_url: string | null;
  episode_number: number;
  episode_title: string | null;
  source_kind: string;
  source_ref: string;
  position_seconds: number;
  duration_seconds: number;
  audio_language: string | null;
  subtitle_language: string | null;
  watched_at: string;
}

export interface CustomCollection {
  id: string;
  name: string;
  description: string;
  media_keys: string[];
}

export interface LocalMediaItem {
  id: number;
  file_path: string;
  folder_root: string;
  anime_title: string;
  season_number: number;
  episode_number: number;
  file_size_bytes: number;
  poster_path: string | null;
  external_subtitles: ExternalSubtitle[];
  missing: boolean;
  duplicate_group: string | null;
  updated_at: string;
}

export interface DownloadItem {
  id: string;
  media_key: string;
  title: string;
  episode_number: number;
  provider_id: string;
  source_url: string;
  quality: string;
  audio_language: string;
  target_path: string;
  status: string;
  bytes_downloaded: number;
  total_bytes: number | null;
  sha256: string | null;
  error: string | null;
  created_at: string;
}

export interface TrackInfo {
  id: number;
  type: string;
  title: string | null;
  lang: string | null;
  codec: string | null;
  selected: boolean;
  external: boolean;
}

export interface PlayerSnapshot {
  active: boolean;
  media_key: string | null;
  title: string | null;
  episode_number: number | null;
  episode_title: string | null;
  source_kind: string | null;
  paused: boolean;
  buffering: boolean;
  media_ready?: boolean;
  load_generation?: number;
  position: number;
  duration: number;
  volume: number;
  muted: boolean;
  speed: number;
  aspect_mode: string;
  hwdec_current: string;
  tracks: TrackInfo[];
  skip_intervals: SkipInterval[];
  video_height?: number | null;
  desired_audio_language?: string | null;
  actual_audio_language?: string | null;
  audio_mismatch_warning?: string | null;
  last_error: string | null;
}

export interface PlaybackEpisodeContext {
  anilistId: number | null;
  malId: number | null;
  titles: string[];
  animeTitleRu: string | null;
  episodes: ProviderEpisode[];
  currentEpisodeNumber: number;
  currentMode: AudioMode;
  currentStudio: string | null;
  availableServers?: ResolvedServer[];
  effectivePrefs?: EffectivePlaybackPreferences | null;
}

export interface PlaybackLoadRequest {
  media_key: string;
  title: string;
  cover_url: string | null;
  episode_number: number;
  episode_title: string | null;
  source_kind: string;
  target: string;
  external_audio_url?: string | null;
  headers: Record<string, string>;
  external_subtitles: ExternalSubtitle[];
  skip_intervals: SkipInterval[];
  start_seconds: number | null;
  preferred_audio: string | null;
  preferred_subtitle: string | null;
  start_paused?: boolean | null;
  preserve_speed?: number | null;
  available_streams?: EpisodeStream[];
  current_quality?: string | null;
  episode_context?: PlaybackEpisodeContext | null;
}

export interface PrivacyStats {
  offline_mode: boolean;
  blocked_requests: number;
  db_path: string;
  jellyfin_connected: boolean;
}

export interface PlayerDiagnostics {
  libmpv_api: string;
  gl_renderer: string | null;
  video_surface_ready: boolean;
  hwdec_active: string;
}

export interface AppInfo {
  name: string;
  version: string;
  creator_signature: string;
  creator_github: string;
  platform: string;
}
