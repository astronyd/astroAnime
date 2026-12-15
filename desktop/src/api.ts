import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { open } from "@tauri-apps/plugin-dialog";
import type {
  AnimeDetail,
  AnimeSummary,
  AppInfo,
  AppSettings,
  AudioMode,
  CustomCollection,
  DownloadItem,
  EpisodeResolutionResult,
  ExternalSubtitle,
  LibraryEntry,
  LibraryStatus,
  LocalMediaItem,
  PlaybackLoadRequest,
  PlayerDiagnostics,
  PlayerSnapshot,
  PrivacyStats,
  ProviderEpisode,
  ProviderHealth,
  ProviderPerfSnapshot,
  ResolvedServer,
  SkipInterval,
  SubtitleAppearance,
  WatchHistoryEntry,
} from "./types";

export const api = {
  getAppInfo: () => invoke<AppInfo>("get_app_info"),
  openExternalUrl: (url: string) => invoke<void>("open_external_url", { url }),

  discoverAnime: (category: string, page = 1, perPage = 18) =>
    invoke<AnimeSummary[]>("discover_anime", { category, page, perPage }),

  searchAnime: (filter: {
    query?: string | null;
    genre?: string | null;
    format?: string | null;
    year?: number | null;
    season?: string | null;
    status?: string | null;
    sort?: string | null;
    page: number;
    per_page: number;
  }) => invoke<AnimeSummary[]>("search_anime", { filter }),

  getAnimeDetail: (anilistId: number) => invoke<AnimeDetail>("get_anime_detail", { anilistId }),
  getSkipTimes: (malId: number, episode: number, episodeLength: number, mediaKey?: string | null) =>
    invoke<SkipInterval[]>("get_skip_times", { malId, episode, episodeLength, mediaKey: mediaKey ?? null }),

  resolveEpisodes: (
    anilistId: number | null,
    malId: number | null,
    titles: string[],
    knownEpisodes: number | null,
    episodeTitlesEn?: Record<string, string>,
    strictProviderId?: string | null,
  ) =>
    invoke<ProviderEpisode[]>("resolve_episodes", {
      anilistId,
      malId,
      titles,
      knownEpisodes,
      episodeTitlesEn: episodeTitlesEn ?? null,
      strictProviderId: strictProviderId ?? null,
    }),
  resolveEpisodeStream: (
    anilistId: number | null,
    malId: number | null,
    titles: string[],
    episodeNumber: number,
    mode: AudioMode,
    dubStudio?: string | null,
  ) =>
    invoke<ResolvedServer>("resolve_episode_stream", {
      anilistId,
      malId,
      titles,
      episodeNumber,
      mode,
      dubStudio: dubStudio ?? null,
    }),
  resolveEpisodeServers: (
    anilistId: number | null,
    malId: number | null,
    titles: string[],
    episodeNumber: number,
    mode: AudioMode,
    dubStudio?: string | null,
    strictProviderId?: string | null,
  ) =>
    invoke<ResolvedServer[]>("resolve_episode_servers", {
      anilistId,
      malId,
      titles,
      episodeNumber,
      mode,
      dubStudio: dubStudio ?? null,
      strictProviderId: strictProviderId ?? null,
    }),
  resolveEpisodeWithPrefs: (params: {
    mediaKey?: string | null;
    anilistId?: number | null;
    malId?: number | null;
    titles: string[];
    episodeNumber: number;
    explicitAudioMode?: AudioMode | null;
    explicitProviderId?: string | null;
    explicitQuality?: string | null;
    explicitSubtitle?: string | null;
    explicitStudio?: string | null;
    failedServerKeys?: string[];
  }) =>
    invoke<EpisodeResolutionResult>("resolve_episode_with_prefs", {
      mediaKey: params.mediaKey ?? null,
      anilistId: params.anilistId ?? null,
      malId: params.malId ?? null,
      titles: params.titles,
      episodeNumber: params.episodeNumber,
      explicitAudioMode: params.explicitAudioMode ?? null,
      explicitProviderId: params.explicitProviderId ?? null,
      explicitQuality: params.explicitQuality ?? null,
      explicitSubtitle: params.explicitSubtitle ?? null,
      explicitStudio: params.explicitStudio ?? null,
      failedServerKeys: params.failedServerKeys ?? [],
    }),
  getProviderStats: () => invoke<ProviderPerfSnapshot[]>("get_provider_stats"),
  resetProviderStats: () => invoke<void>("reset_provider_stats"),
  healthCheckProviders: () => invoke<ProviderHealth[]>("health_check_providers"),
  buildDirectStream: (
    url: string,
    audioMode: AudioMode,
    audioLanguage: string,
    subtitles: ExternalSubtitle[],
    headers: Record<string, string>,
  ) => invoke<ResolvedServer>("build_direct_stream", { url, audioMode, audioLanguage, subtitles, headers }),

  jellyfinLogin: (serverUrl: string, username: string, password: string) =>
    invoke<string>("jellyfin_login", { serverUrl, username, password }),
  jellyfinLogout: () => invoke<void>("jellyfin_logout"),

  playerLoad: (req: PlaybackLoadRequest) => invoke<PlayerSnapshot>("player_load", { req }),
  playerControl: (action: Record<string, unknown>) => invoke<PlayerSnapshot>("player_control", { action }),
  playerState: () => invoke<PlayerSnapshot>("player_state"),
  playerApplySubtitles: (style: SubtitleAppearance) => invoke<void>("player_apply_subtitles", { style }),
  playerDiagnostics: () => invoke<PlayerDiagnostics>("player_diagnostics"),
  onPlayerState: (cb: (snap: PlayerSnapshot) => void) => listen<PlayerSnapshot>("player:state", (e) => cb(e.payload)),

  listLibrary: (status?: LibraryStatus | null, favoritesOnly = false) =>
    invoke<LibraryEntry[]>("list_library", { status: status ?? null, favoritesOnly }),
  upsertLibrary: (entry: LibraryEntry) => invoke<void>("upsert_library", { entry }),
  deleteLibrary: (mediaKey: string) => invoke<void>("delete_library", { mediaKey }),

  listHistory: (limit = 50) => invoke<WatchHistoryEntry[]>("list_history", { limit }),
  listContinueWatching: (limit = 16) => invoke<WatchHistoryEntry[]>("list_continue_watching", { limit }),
  clearHistory: () => invoke<void>("clear_history"),
  listCollections: () => invoke<CustomCollection[]>("list_collections"),
  upsertCollection: (collection: CustomCollection) => invoke<void>("upsert_collection", { collection }),
  listSearchHistory: () => invoke<string[]>("list_search_history"),
  clearSearchHistory: () => invoke<void>("clear_search_history"),

  addLocalFolder: (folderPath: string) => invoke<LocalMediaItem[]>("add_local_folder", { folderPath }),
  removeLocalFolder: (folderPath: string) => invoke<void>("remove_local_folder", { folderPath }),
  listLocalFolders: () => invoke<string[]>("list_local_folders"),
  scanLocalMedia: () => invoke<LocalMediaItem[]>("scan_local_media"),
  listLocalMedia: () => invoke<LocalMediaItem[]>("list_local_media"),

  startDownload: (params: {
    mediaKey: string;
    title: string;
    episodeNumber: number;
    providerId: string;
    sourceUrl: string;
    quality: string;
    audioLanguage: string;
  }) => invoke<DownloadItem>("start_download", params),
  listDownloads: () => invoke<DownloadItem[]>("list_downloads"),
  removeDownload: (id: string, deleteFile: boolean) => invoke<void>("remove_download", { id, deleteFile }),

  getSettings: () => invoke<AppSettings>("get_settings"),
  saveSettings: (settings: AppSettings) => invoke<void>("save_settings", { settings }),
  resetSettings: () => invoke<AppSettings>("reset_settings"),
  getPrivacyStats: () => invoke<PrivacyStats>("get_privacy_stats"),
  clearCache: () => invoke<void>("clear_cache"),
  wipeAllData: () => invoke<void>("wipe_all_data"),

  exportBackup: () => invoke<unknown>("export_backup"),
  importBackup: (payload: unknown) => invoke<void>("import_backup", { payload }),
  exportSyncPayload: () => invoke<unknown>("export_sync_payload"),
  mergeSyncPayload: (payload: unknown) => invoke<number>("merge_sync_payload", { payload }),

  pickFolder: async (): Promise<string | null> => {
    const selected = await open({ directory: true, multiple: false });
    return typeof selected === "string" ? selected : null;
  },
  pickVideoFile: async (): Promise<string | null> => {
    const selected = await open({
      multiple: false,
      filters: [{ name: "Video", extensions: ["mkv", "mp4", "webm", "avi", "m4v", "mov", "ts"] }],
    });
    return typeof selected === "string" ? selected : null;
  },
  pickSubtitleFile: async (): Promise<string | null> => {
    const selected = await open({
      multiple: false,
      filters: [{ name: "Subtitles", extensions: ["srt", "ass", "ssa", "vtt"] }],
    });
    return typeof selected === "string" ? selected : null;
  },
};
