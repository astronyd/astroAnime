//! astroAnime Desktop Tauri 2 entry point and IPC command surface.

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod keyring_store;
mod player;
mod player_linux;

use std::collections::{BTreeMap, BTreeSet};
use std::path::PathBuf;
use std::sync::Arc;

use astro_core::AstroCore;
use astro_core::local_media;
use astro_core::models::{
    AnimeDetail, AnimeSummary, AppSettings, AudioMode, BackupPayload, CustomCollection,
    DownloadItem, ExternalSubtitle, JellyfinConfig, LibraryEntry, LibraryStatus, LocalMediaItem,
    ProviderEpisode, ProviderHealth, ResolvedServer, SearchFilter, SkipInterval, SyncPayload,
    WatchHistoryEntry,
};
use astro_core::preferences::{
    EffectivePlaybackPreferences, ServerSelectionOutcome, SkipActionMode,
    resolve_effective_preferences,
};
use astro_core::provider_stats::ProviderPerfSnapshot;
use astro_mpv::{SubtitleAppearance, TrackInfo};
use player::{DesktopPlayer, PlaybackLoadRequest, PlayerAction, PlayerDiagnostics, PlayerSnapshot};
use serde::Serialize;
use tauri::{Manager, State};

struct AppState {
    core: AstroCore,
    player: Arc<DesktopPlayer>,
}

#[derive(Serialize)]
struct PrivacyStats {
    offline_mode: bool,
    blocked_requests: u64,
    db_path: String,
    jellyfin_connected: bool,
}

#[derive(Serialize)]
struct AppInfo {
    name: String,
    version: String,
    creator_signature: String,
    creator_github: String,
    platform: String,
}

fn data_dir() -> PathBuf {
    dirs::data_local_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("io.github.astronyd.astroanime")
}

fn jellyfin_config(core: &AstroCore) -> Option<JellyfinConfig> {
    let settings = core.db.get_settings().ok()?;
    let server_url = settings.jellyfin_server_url?;
    if server_url.trim().is_empty() {
        return None;
    }
    Some(JellyfinConfig {
        server_url,
        username: settings.jellyfin_username.unwrap_or_default(),
        user_id: settings.jellyfin_user_id,
        api_token: keyring_store::load_jellyfin_token(),
    })
}

#[tauri::command]
fn get_app_info() -> AppInfo {
    AppInfo {
        name: "astroAnime".into(),
        version: env!("CARGO_PKG_VERSION").into(),
        creator_signature: "Made with ❤️ by Justin".into(),
        creator_github: "https://github.com/astronyd".into(),
        platform: format!("{}-{}", std::env::consts::OS, std::env::consts::ARCH),
    }
}

#[tauri::command]
async fn discover_anime(
    state: State<'_, AppState>,
    category: String,
    page: Option<i32>,
    per_page: Option<i32>,
) -> Result<Vec<AnimeSummary>, String> {
    state
        .core
        .anilist
        .discover_list(&category, page.unwrap_or(1), per_page.unwrap_or(18))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn search_anime(state: State<'_, AppState>, filter: SearchFilter) -> Result<Vec<AnimeSummary>, String> {
    state
        .core
        .anilist
        .search(&filter)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_anime_detail(state: State<'_, AppState>, anilist_id: i64) -> Result<AnimeDetail, String> {
    state
        .core
        .anilist
        .detail(anilist_id)
        .await
        .map_err(|e| e.to_string())
}

#[derive(Serialize)]
struct EpisodeResolutionResult {
    prefs: EffectivePlaybackPreferences,
    outcome: ServerSelectionOutcome,
    servers: Vec<ResolvedServer>,
}

#[tauri::command]
async fn get_skip_times(
    state: State<'_, AppState>,
    mal_id: i64,
    episode: i32,
    episode_length: f64,
    media_key: Option<String>,
) -> Result<Vec<SkipInterval>, String> {
    if let Ok(settings) = state.core.db.get_settings() {
        let anime_pref = media_key
            .as_deref()
            .filter(|_| settings.streaming.remember_per_anime)
            .and_then(|k| settings.per_anime_prefs.get(k));
        let op_mode = anime_pref
            .and_then(|p| p.skip_opening_mode)
            .unwrap_or(settings.streaming.skip_opening_mode);
        let ed_mode = anime_pref
            .and_then(|p| p.skip_ending_mode)
            .unwrap_or(settings.streaming.skip_ending_mode);
        if op_mode == SkipActionMode::Disabled && ed_mode == SkipActionMode::Disabled {
            return Ok(Vec::new());
        }
    }
    Ok(state
        .core
        .aniskip
        .skip_times(mal_id, episode, episode_length)
        .await)
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
async fn resolve_episodes(
    state: State<'_, AppState>,
    anilist_id: Option<i64>,
    mal_id: Option<i64>,
    titles: Vec<String>,
    known_episodes: Option<i32>,
    episode_titles_en: Option<BTreeMap<i32, String>>,
    strict_provider_id: Option<String>,
) -> Result<Vec<ProviderEpisode>, String> {
    let jf = jellyfin_config(&state.core);
    let en_map = episode_titles_en.unwrap_or_default();
    Ok(state
        .core
        .providers
        .resolve_episodes_with_policy(
            anilist_id,
            mal_id,
            &titles,
            known_episodes,
            &en_map,
            jf.as_ref(),
            strict_provider_id.as_deref(),
        )
        .await)
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
async fn resolve_episode_servers(
    state: State<'_, AppState>,
    anilist_id: Option<i64>,
    mal_id: Option<i64>,
    titles: Vec<String>,
    episode_number: f64,
    mode: AudioMode,
    dub_studio: Option<String>,
    strict_provider_id: Option<String>,
) -> Result<Vec<ResolvedServer>, String> {
    let jf = jellyfin_config(&state.core);
    state
        .core
        .providers
        .resolve_episode_servers(
            anilist_id,
            mal_id,
            &titles,
            episode_number,
            mode,
            dub_studio.as_deref(),
            jf.as_ref(),
            strict_provider_id.as_deref(),
        )
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
async fn resolve_episode_with_prefs(
    state: State<'_, AppState>,
    media_key: Option<String>,
    anilist_id: Option<i64>,
    mal_id: Option<i64>,
    titles: Vec<String>,
    episode_number: f64,
    explicit_audio_mode: Option<AudioMode>,
    explicit_provider_id: Option<String>,
    explicit_quality: Option<String>,
    explicit_subtitle: Option<String>,
    explicit_studio: Option<String>,
    failed_server_keys: Option<Vec<String>>,
) -> Result<EpisodeResolutionResult, String> {
    let settings = state.core.db.get_settings().map_err(|e| e.to_string())?;
    let prefs = resolve_effective_preferences(
        &settings.streaming,
        &settings.per_anime_prefs,
        &settings.languages.primary_audio,
        &settings.languages.primary_subtitle,
        &settings.languages.preferred_quality,
        media_key.as_deref(),
        explicit_audio_mode,
        explicit_provider_id.as_deref(),
        explicit_quality.as_deref(),
        explicit_subtitle.as_deref(),
        explicit_studio.as_deref(),
    );
    let jf = jellyfin_config(&state.core);
    let failed: BTreeSet<String> = failed_server_keys.unwrap_or_default().into_iter().collect();
    let (outcome, servers) = state
        .core
        .providers
        .resolve_episode_with_preferences(
            anilist_id,
            mal_id,
            &titles,
            episode_number,
            &prefs,
            settings.streaming.preferred_source_policy,
            jf.as_ref(),
            &failed,
        )
        .await
        .map_err(|e| e.to_string())?;
    Ok(EpisodeResolutionResult {
        prefs,
        outcome,
        servers,
    })
}

#[tauri::command]
fn get_provider_stats(state: State<'_, AppState>) -> Vec<ProviderPerfSnapshot> {
    state.core.perf_stats.snapshots()
}

#[tauri::command]
fn reset_provider_stats(state: State<'_, AppState>) {
    state.core.perf_stats.reset();
    state.core.providers.clear_caches();
}

#[tauri::command]
async fn resolve_episode_stream(
    state: State<'_, AppState>,
    anilist_id: Option<i64>,
    mal_id: Option<i64>,
    titles: Vec<String>,
    episode_number: f64,
    mode: AudioMode,
    dub_studio: Option<String>,
) -> Result<ResolvedServer, String> {
    let jf = jellyfin_config(&state.core);
    state
        .core
        .providers
        .resolve_episode_stream_with_studio(
            anilist_id,
            mal_id,
            &titles,
            episode_number,
            mode,
            dub_studio.as_deref(),
            jf.as_ref(),
        )
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn health_check_providers(state: State<'_, AppState>) -> Result<Vec<ProviderHealth>, String> {
    let jf = jellyfin_config(&state.core);
    Ok(state.core.providers.health_check(jf.as_ref()).await)
}

#[tauri::command]
fn build_direct_stream(
    state: State<'_, AppState>,
    url: String,
    audio_mode: AudioMode,
    audio_language: String,
    subtitles: Vec<ExternalSubtitle>,
    headers: BTreeMap<String, String>,
) -> Result<ResolvedServer, String> {
    state
        .core
        .providers
        .build_direct_stream_server(&url, audio_mode, &audio_language, subtitles, headers)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn jellyfin_login(
    state: State<'_, AppState>,
    server_url: String,
    username: String,
    password: String,
) -> Result<String, String> {
    let (user_id, token) = state
        .core
        .providers
        .jellyfin_authenticate(&server_url, &username, &password)
        .await
        .map_err(|e| e.to_string())?;
    keyring_store::save_jellyfin_token(&token)?;
    let mut settings = state.core.db.get_settings().map_err(|e| e.to_string())?;
    settings.jellyfin_server_url = Some(server_url);
    settings.jellyfin_username = Some(username);
    settings.jellyfin_user_id = Some(user_id.clone());
    state.core.db.save_settings(&settings).map_err(|e| e.to_string())?;
    Ok(user_id)
}

#[tauri::command]
fn jellyfin_logout(state: State<'_, AppState>) -> Result<(), String> {
    keyring_store::delete_jellyfin_token()?;
    let mut settings = state.core.db.get_settings().map_err(|e| e.to_string())?;
    settings.jellyfin_user_id = None;
    state.core.db.save_settings(&settings).map_err(|e| e.to_string())
}

#[tauri::command]
fn player_load(state: State<'_, AppState>, req: PlaybackLoadRequest) -> Result<PlayerSnapshot, String> {
    state.player.load(req)
}

#[tauri::command]
fn player_control(state: State<'_, AppState>, action: PlayerAction) -> Result<PlayerSnapshot, String> {
    state.player.control(action)
}

#[tauri::command]
fn player_state(state: State<'_, AppState>) -> PlayerSnapshot {
    state.player.snapshot()
}

#[tauri::command]
fn player_tracks(state: State<'_, AppState>) -> Vec<TrackInfo> {
    state.player.tracks()
}

#[tauri::command]
fn player_apply_subtitles(state: State<'_, AppState>, style: SubtitleAppearance) -> Result<(), String> {
    state.player.apply_subtitles(&style);
    let mut settings = state.core.db.get_settings().map_err(|e| e.to_string())?;
    settings.subtitles = style;
    state.core.db.save_settings(&settings).map_err(|e| e.to_string())
}

#[tauri::command]
fn player_diagnostics(state: State<'_, AppState>) -> PlayerDiagnostics {
    state.player.diagnostics()
}

#[tauri::command]
fn list_library(
    state: State<'_, AppState>,
    status: Option<LibraryStatus>,
    favorites_only: Option<bool>,
) -> Result<Vec<LibraryEntry>, String> {
    state
        .core
        .db
        .list_library(status, favorites_only.unwrap_or(false))
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn upsert_library(state: State<'_, AppState>, entry: LibraryEntry) -> Result<(), String> {
    state.core.db.upsert_library_entry(&entry).map_err(|e| e.to_string())
}

#[tauri::command]
fn delete_library(state: State<'_, AppState>, media_key: String) -> Result<(), String> {
    state
        .core
        .db
        .delete_library_entry(&media_key)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn list_history(state: State<'_, AppState>, limit: Option<usize>) -> Result<Vec<WatchHistoryEntry>, String> {
    state
        .core
        .db
        .list_watch_history(limit.unwrap_or(50))
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn list_continue_watching(state: State<'_, AppState>, limit: Option<usize>) -> Result<Vec<WatchHistoryEntry>, String> {
    state
        .core
        .db
        .list_continue_watching(limit.unwrap_or(16))
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn clear_history(state: State<'_, AppState>) -> Result<(), String> {
    state.core.db.clear_watch_history().map_err(|e| e.to_string())
}

#[tauri::command]
fn list_collections(state: State<'_, AppState>) -> Result<Vec<CustomCollection>, String> {
    state.core.db.list_collections().map_err(|e| e.to_string())
}

#[tauri::command]
fn upsert_collection(state: State<'_, AppState>, collection: CustomCollection) -> Result<(), String> {
    state
        .core
        .db
        .upsert_collection(&collection)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn list_search_history(state: State<'_, AppState>) -> Result<Vec<String>, String> {
    state.core.db.list_search_history(20).map_err(|e| e.to_string())
}

#[tauri::command]
fn clear_search_history(state: State<'_, AppState>) -> Result<(), String> {
    state.core.db.clear_search_history().map_err(|e| e.to_string())
}

#[tauri::command]
fn add_local_folder(state: State<'_, AppState>, folder_path: String) -> Result<Vec<LocalMediaItem>, String> {
    state.core.db.add_local_folder(&folder_path).map_err(|e| e.to_string())?;
    local_media::scan_registered_folders(&state.core.db).map_err(|e| e.to_string())
}

#[tauri::command]
fn remove_local_folder(state: State<'_, AppState>, folder_path: String) -> Result<(), String> {
    state
        .core
        .db
        .remove_local_folder(&folder_path)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn list_local_folders(state: State<'_, AppState>) -> Result<Vec<String>, String> {
    state.core.db.list_local_folders().map_err(|e| e.to_string())
}

#[tauri::command]
fn scan_local_media(state: State<'_, AppState>) -> Result<Vec<LocalMediaItem>, String> {
    local_media::scan_registered_folders(&state.core.db).map_err(|e| e.to_string())
}

#[tauri::command]
fn list_local_media(state: State<'_, AppState>) -> Result<Vec<LocalMediaItem>, String> {
    state.core.db.list_local_media().map_err(|e| e.to_string())
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
async fn start_download(
    state: State<'_, AppState>,
    media_key: String,
    title: String,
    episode_number: f64,
    provider_id: String,
    source_url: String,
    quality: String,
    audio_language: String,
) -> Result<DownloadItem, String> {
    let settings = state.core.db.get_settings().map_err(|e| e.to_string())?;
    let base_dir = settings
        .download_dir
        .map(PathBuf::from)
        .unwrap_or_else(|| data_dir().join("downloads"));
    let safe_name: String = title
        .chars()
        .map(|c| if c.is_alphanumeric() || c == '-' || c == '_' { c } else { '_' })
        .take(60)
        .collect();
    let target = base_dir.join(format!("{safe_name}_ep{episode_number:.0}_{quality}.mp4"));
    state
        .core
        .downloads
        .download_file(
            &media_key,
            &title,
            episode_number,
            &provider_id,
            &source_url,
            &quality,
            &audio_language,
            &target,
            &[],
        )
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn list_downloads(state: State<'_, AppState>) -> Result<Vec<DownloadItem>, String> {
    state.core.db.list_downloads().map_err(|e| e.to_string())
}

#[tauri::command]
fn remove_download(state: State<'_, AppState>, id: String, delete_file: bool) -> Result<(), String> {
    state
        .core
        .downloads
        .remove_download(&id, delete_file)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn get_settings(state: State<'_, AppState>) -> Result<AppSettings, String> {
    state.core.db.get_settings().map_err(|e| e.to_string())
}

#[tauri::command]
fn save_settings(state: State<'_, AppState>, settings: AppSettings) -> Result<(), String> {
    state.core.privacy.update(settings.privacy.clone());
    state.player.apply_subtitles(&settings.subtitles);
    state.core.db.save_settings(&settings).map_err(|e| e.to_string())
}

#[tauri::command]
fn reset_settings(state: State<'_, AppState>) -> Result<AppSettings, String> {
    let def = AppSettings::default();
    state.core.privacy.update(def.privacy.clone());
    state.player.apply_subtitles(&def.subtitles);
    state.core.db.save_settings(&def).map_err(|e| e.to_string())?;
    Ok(def)
}

#[tauri::command]
fn get_privacy_stats(state: State<'_, AppState>) -> PrivacyStats {
    let policy = state.core.privacy.policy();
    PrivacyStats {
        offline_mode: policy.offline_mode,
        blocked_requests: state.core.privacy.blocked_requests(),
        db_path: data_dir().join("astroanime.db").to_string_lossy().into_owned(),
        jellyfin_connected: keyring_store::load_jellyfin_token().is_some(),
    }
}

#[tauri::command]
fn clear_cache(state: State<'_, AppState>) -> Result<(), String> {
    state.core.db.clear_cache().map_err(|e| e.to_string())
}

#[tauri::command]
fn wipe_all_data(state: State<'_, AppState>) -> Result<(), String> {
    let _ = keyring_store::delete_jellyfin_token();
    state.core.db.wipe_all_user_data().map_err(|e| e.to_string())
}

#[tauri::command]
fn export_backup(state: State<'_, AppState>) -> Result<BackupPayload, String> {
    state.core.db.export_backup().map_err(|e| e.to_string())
}

#[tauri::command]
fn import_backup(state: State<'_, AppState>, payload: BackupPayload) -> Result<(), String> {
    state.core.db.import_backup(&payload).map_err(|e| e.to_string())?;
    state.core.privacy.update(payload.settings.privacy);
    Ok(())
}

#[tauri::command]
fn export_sync_payload(state: State<'_, AppState>) -> Result<SyncPayload, String> {
    state.core.db.export_sync_payload().map_err(|e| e.to_string())
}

#[tauri::command]
fn merge_sync_payload(state: State<'_, AppState>, payload: SyncPayload) -> Result<usize, String> {
    state
        .core
        .db
        .merge_sync_payload(&payload)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn open_external_url(app: tauri::AppHandle, url: String) -> Result<(), String> {
    // Only permit explicit http/https external links (e.g., https://github.com/astronyd)
    let parsed = url::Url::parse(&url).map_err(|_| "invalid URL".to_owned())?;
    if parsed.scheme() != "https" && parsed.scheme() != "http" {
        return Err("only http/https URLs may be opened externally".into());
    }
    tauri_plugin_opener::OpenerExt::opener(&app)
        .open_url(parsed.as_str(), None::<&str>)
        .map_err(|e| e.to_string())
}

fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::from_default_env())
        .init();

    let db_path = data_dir().join("astroanime.db");
    let core = AstroCore::open(&db_path).expect("failed to initialize astroAnime SQLite database");

    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .setup(move |app| {
            let player = DesktopPlayer::new(app.handle().clone(), core.clone())
                .map_err(|e| std::io::Error::other(e))?;
            if let Some(window) = app.get_webview_window("main") {
                if let Err(err) = player.attach_to_window(&window) {
                    tracing::error!(%err, "failed to attach Linux libmpv surface");
                }
            }
            app.manage(AppState { core, player });
            Ok(())
        })
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::CloseRequested { .. } = event {
                if let Some(state) = window.try_state::<AppState>() {
                    state.player.persist_progress_now();
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            get_app_info,
            discover_anime,
            search_anime,
            get_anime_detail,
            get_skip_times,
            resolve_episodes,
            resolve_episode_stream,
            resolve_episode_servers,
            resolve_episode_with_prefs,
            get_provider_stats,
            reset_provider_stats,
            health_check_providers,
            build_direct_stream,
            jellyfin_login,
            jellyfin_logout,
            player_load,
            player_control,
            player_state,
            player_tracks,
            player_apply_subtitles,
            player_diagnostics,
            list_library,
            upsert_library,
            delete_library,
            list_history,
            list_continue_watching,
            clear_history,
            list_collections,
            upsert_collection,
            list_search_history,
            clear_search_history,
            add_local_folder,
            remove_local_folder,
            list_local_folders,
            scan_local_media,
            list_local_media,
            start_download,
            list_downloads,
            remove_download,
            get_settings,
            save_settings,
            reset_settings,
            get_privacy_stats,
            clear_cache,
            wipe_all_data,
            export_backup,
            import_backup,
            export_sync_payload,
            merge_sync_payload,
            open_external_url,
        ])
        .run(tauri::generate_context!())
        .expect("error running astroAnime");
}
