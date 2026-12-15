import { useEffect, useRef, useState } from "react";
import {
  Bookmark,
  Compass,
  Download,
  HardDrive,
  Home,
  Info,
  Menu,
  Settings,
  Shield,
  Trash2,
} from "lucide-react";
import { api } from "./api";
import { localizedEpisodeTitle, t } from "./i18n";
import { CreatorSignature } from "./components/CreatorSignature";
import { PlayerOverlay } from "./components/PlayerOverlay";
import { HomePage } from "./pages/HomePage";
import { DiscoverPage } from "./pages/DiscoverPage";
import { AnimeDetailPage } from "./pages/AnimeDetailPage";
import { LibraryPage } from "./pages/LibraryPage";
import { LocalMediaPage } from "./pages/LocalMediaPage";
import { SettingsPage } from "./pages/SettingsPage";
import { AboutPage } from "./pages/AboutPage";
import type {
  AppSettings,
  AudioMode,
  DownloadItem,
  EpisodeStream,
  PlaybackLoadRequest,
  PlayerSnapshot,
  ProviderEpisode,
  ResolvedServer,
} from "./types";

type NavTab = "home" | "discover" | "library" | "local" | "downloads" | "settings" | "about";

const DEFAULT_SETTINGS: AppSettings = {
  privacy: {
    offline_mode: false,
    allow_metadata: true,
    allow_streaming: true,
    allow_skip_times: true,
    allow_remote_artwork: true,
    allow_downloads: true,
    enabled_providers: {
      anizone: true,
      zoko: true,
      aniliberty: true,
      animevost: true,
      jellyfin: true,
      direct_url: true,
      local: true,
    },
  },
  languages: {
    ui_language: "en",
    primary_audio: "ja",
    primary_subtitle: "en",
    secondary_audio: "en",
    alternative_audio: "ru",
    preferred_quality: "1080p",
    auto_fallback: true,
  },
  subtitles: {
    font: "sans-serif",
    font_size: 46,
    color: "#FFFFFF",
    outline_color: "#000000",
    outline_thickness: 2.2,
    background_opacity: 0,
    margin_y: 36,
    margin_x: 24,
    timing_offset: 0,
  },
  hwdec: "auto_safe",
  volume: 85,
  playback_speed: 1,
  autoplay_next: true,
  autoplay_countdown_secs: 8,
  skip_interval_secs: 10,
  auto_skip_intro: false,
  reduced_motion: false,
  language_learning_mode: false,
  secondary_subtitle_language: "ja",
  download_dir: null,
  jellyfin_server_url: null,
  jellyfin_username: null,
  jellyfin_user_id: null,
  home_sections: [],
  shortcuts: {},
  streaming: {
    preferred_source_policy: "auto",
    preferred_provider_id: null,
    source_behavior: "prefer_with_fallback",
    language_fallback_policy: "never_change",
    preferred_dub_studio: null,
    skip_opening_mode: "show_button",
    skip_ending_mode: "show_button",
    skip_auto_countdown_seconds: 3,
    remember_playback_position: true,
    remember_playback_speed: true,
    preload_next_episode: true,
    quick_play_enabled: true,
    remember_per_anime: true,
    language_overrides: {},
  },
  per_anime_prefs: {},
};

export function App() {
  const [settings, setSettings] = useState<AppSettings>(DEFAULT_SETTINGS);
  const [tab, setTab] = useState<NavTab>("home");
  const [selectedAnimeId, setSelectedAnimeId] = useState<number | null>(null);
  const [collapsed, setCollapsed] = useState(false);
  const [playerSnap, setPlayerSnap] = useState<PlayerSnapshot | null>(null);
  const [activePlaybackReq, setActivePlaybackReq] = useState<PlaybackLoadRequest | null>(null);
  const [lastGoodReq, setLastGoodReq] = useState<PlaybackLoadRequest | null>(null);
  const [switchingAudio, setSwitchingAudio] = useState(false);
  const [playerNotice, setPlayerNotice] = useState<string | null>(null);
  const [unavailablePrompt, setUnavailablePrompt] = useState<{
    episode: ProviderEpisode;
    missingMode: AudioMode;
  } | null>(null);
  const [downloads, setDownloads] = useState<DownloadItem[]>([]);
  const switchSeqRef = useRef(0);
  const preloadedEpKeyRef = useRef<string | null>(null);
  const pendingRollbackRef = useRef<{ generation: number; fallbackReq: PlaybackLoadRequest; label: string } | null>(null);

  useEffect(() => {
    void api.getSettings().then(setSettings).catch(() => null);
    let unlisten: (() => void) | null = null;
    void api.onPlayerState((snap) => setPlayerSnap(snap)).then((fn) => {
      unlisten = fn;
    });
    return () => {
      if (unlisten) unlisten();
    };
  }, []);

  useEffect(() => {
    if (tab === "downloads") {
      void api.listDownloads().then(setDownloads).catch(() => []);
    }
  }, [tab]);

  // Global desktop shortcuts (Ctrl+K Search, Ctrl+O Open File, Ctrl+, Settings)
  useEffect(() => {
    const onGlobalKey = async (e: KeyboardEvent) => {
      if (playerSnap?.active) return;
      if (e.ctrlKey && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setSelectedAnimeId(null);
        setTab("discover");
        setTimeout(() => document.getElementById("discover-search-input")?.focus(), 60);
      } else if (e.ctrlKey && e.key === ",") {
        e.preventDefault();
        setSelectedAnimeId(null);
        setTab("settings");
      } else if (e.ctrlKey && e.key.toLowerCase() === "o") {
        e.preventDefault();
        const path = await api.pickVideoFile();
        if (path) {
          await handlePlay({
            media_key: `local:${path}`,
            title: path.split(/[\\/]/).pop() ?? "Local Video",
            cover_url: null,
            episode_number: 1,
            episode_title: null,
            source_kind: "local",
            target: path,
            headers: {},
            external_subtitles: [],
            skip_intervals: [],
            start_seconds: null,
            preferred_audio: settings.languages.primary_audio,
            preferred_subtitle: settings.languages.primary_subtitle,
          });
        }
      }
    };
    window.addEventListener("keydown", onGlobalKey);
    return () => window.removeEventListener("keydown", onGlobalKey);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [playerSnap?.active, settings.languages]);

  const handleSaveSettings = async (next: AppSettings) => {
    setSettings(next);
    await api.saveSettings(next);
  };

  const handlePlay = async (req: PlaybackLoadRequest) => {
    setPlayerNotice(null);
    setUnavailablePrompt(null);
    setActivePlaybackReq(req);
    setLastGoodReq(req);
    pendingRollbackRef.current = null;
    const snap = await api.playerLoad(req);
    setPlayerSnap(snap);
  };

  // Automatic rollback if a stream switch fails inside libmpv after load() started
  useEffect(() => {
    const pending = pendingRollbackRef.current;
    if (!pending || !playerSnap) return;
    if (playerSnap.load_generation === pending.generation) {
      if (playerSnap.media_ready) {
        pendingRollbackRef.current = null;
        if (activePlaybackReq) setLastGoodReq(activePlaybackReq);
      } else if (playerSnap.last_error) {
        pendingRollbackRef.current = null;
        setPlayerNotice(`Failed to switch (${pending.label}) — restored previous working stream`);
        setActivePlaybackReq(pending.fallbackReq);
        void api.playerLoad(pending.fallbackReq).then(setPlayerSnap).catch(() => null);
      }
    }
  }, [playerSnap, activePlaybackReq]);

  const activeSubPreference = () => {
    if (!playerSnap) return settings.languages.primary_subtitle;
    const subs = playerSnap.tracks.filter((tr) => tr.type === "sub");
    if (subs.length === 0) return settings.languages.primary_subtitle;
    const sel = subs.find((tr) => tr.selected);
    return sel ? (sel.lang ?? settings.languages.primary_subtitle) : "no";
  };

  const handleSelectQuality = async (stream: EpisodeStream) => {
    if (!activePlaybackReq || !playerSnap) return;
    const seq = ++switchSeqRef.current;
    const fallbackReq: PlaybackLoadRequest = {
      ...(lastGoodReq ?? activePlaybackReq),
      start_seconds: playerSnap.position > 0.25 ? playerSnap.position : null,
      start_paused: playerSnap.paused,
      preserve_speed: playerSnap.speed,
      preferred_subtitle: activeSubPreference(),
    };
    const nextReq: PlaybackLoadRequest = {
      ...activePlaybackReq,
      target: stream.url,
      external_audio_url: stream.audio_url ?? null,
      headers: stream.headers,
      start_seconds: playerSnap.position > 0.25 ? playerSnap.position : null,
      start_paused: playerSnap.paused,
      preserve_speed: playerSnap.speed,
      preferred_subtitle: activeSubPreference(),
      current_quality: stream.quality,
    };
    setSwitchingAudio(true);
    try {
      const snap = await api.playerLoad(nextReq);
      if (seq !== switchSeqRef.current) return;
      pendingRollbackRef.current = {
        generation: snap.load_generation ?? 0,
        fallbackReq,
        label: stream.quality,
      };
      setActivePlaybackReq(nextReq);
      setPlayerSnap(snap);
      void handleSaveSettings({
        ...settings,
        languages: { ...settings.languages, preferred_quality: stream.quality },
      });
    } catch {
      setPlayerNotice(`Quality ${stream.quality} unavailable — kept previous stream`);
    } finally {
      if (seq === switchSeqRef.current) setSwitchingAudio(false);
    }
  };

  const handleSelectServer = async (server: ResolvedServer) => {
    if (!activePlaybackReq || !playerSnap || server.streams.length === 0) return;
    const seq = ++switchSeqRef.current;
    const savedPos = playerSnap.position > 0.25 ? playerSnap.position : null;
    const savedPaused = playerSnap.paused;
    const savedSpeed = playerSnap.speed;
    const savedSub = activeSubPreference();
    const fallbackReq: PlaybackLoadRequest = {
      ...(lastGoodReq ?? activePlaybackReq),
      start_seconds: savedPos,
      start_paused: savedPaused,
      preserve_speed: savedSpeed,
      preferred_subtitle: savedSub,
    };
    const targetQuality = activePlaybackReq.current_quality ?? settings.languages.preferred_quality;
    const stream =
      server.streams.find((s) => s.quality.toLowerCase() === targetQuality.toLowerCase()) ??
      server.streams.find((s) => s.quality.toLowerCase() === "auto") ??
      server.streams[0];
    const nextReq: PlaybackLoadRequest = {
      ...activePlaybackReq,
      source_kind: server.provider_id,
      target: stream.url,
      external_audio_url: stream.audio_url ?? null,
      headers: stream.headers,
      external_subtitles: server.subtitles.length > 0 ? server.subtitles : activePlaybackReq.external_subtitles,
      skip_intervals: server.skip_intervals.length > 0 ? server.skip_intervals : activePlaybackReq.skip_intervals,
      start_seconds: savedPos,
      preferred_audio: server.audio_language,
      preferred_subtitle: savedSub,
      start_paused: savedPaused,
      preserve_speed: savedSpeed,
      available_streams: server.streams,
      current_quality: stream.quality,
      episode_context: activePlaybackReq.episode_context
        ? {
            ...activePlaybackReq.episode_context,
            currentMode: server.audio_mode,
            currentStudio: server.dub_studio ?? null,
          }
        : null,
    };
    setSwitchingAudio(true);
    try {
      const snap = await api.playerLoad(nextReq);
      if (seq !== switchSeqRef.current) return;
      pendingRollbackRef.current = {
        generation: snap.load_generation ?? 0,
        fallbackReq,
        label: server.provider_name,
      };
      setActivePlaybackReq(nextReq);
      setPlayerSnap(snap);
    } catch {
      setPlayerNotice(`Failed to switch to ${server.provider_name} — kept previous stream`);
    } finally {
      if (seq === switchSeqRef.current) setSwitchingAudio(false);
    }
  };

  const handleSelectAudioMode = async (mode: AudioMode, studio?: string | null) => {
    if (!activePlaybackReq || !playerSnap || !activePlaybackReq.episode_context) return;
    const ctx = activePlaybackReq.episode_context;
    const ep = ctx.episodes.find((e) => Math.abs(e.episode_number - ctx.currentEpisodeNumber) < 0.05);
    if (!ep) return;

    const seq = ++switchSeqRef.current;
    setSwitchingAudio(true);
    setPlayerNotice(null);
    const savedPos = playerSnap.position > 0.25 ? playerSnap.position : null;
    const savedPaused = playerSnap.paused;
    const savedSpeed = playerSnap.speed;
    const savedSub = activeSubPreference();
    const fallbackReq: PlaybackLoadRequest = {
      ...(lastGoodReq ?? activePlaybackReq),
      start_seconds: savedPos,
      start_paused: savedPaused,
      preserve_speed: savedSpeed,
      preferred_subtitle: savedSub,
    };

    try {
      const res = await api.resolveEpisodeWithPrefs({
        mediaKey: activePlaybackReq.media_key,
        anilistId: ctx.anilistId,
        malId: ctx.malId,
        titles: ctx.titles,
        episodeNumber: ep.episode_number,
        explicitAudioMode: mode,
        explicitQuality: activePlaybackReq.current_quality ?? null,
        explicitStudio: studio ?? null,
      });
      if (seq !== switchSeqRef.current) return;
      if (res.outcome.status !== "selected") {
        setPlayerNotice(`Requested ${mode.toUpperCase()} unavailable — kept previous working stream`);
        return;
      }
      const server = res.outcome.server;
      const stream = res.outcome.stream;

      const nextReq: PlaybackLoadRequest = {
        ...activePlaybackReq,
        source_kind: server.provider_id,
        target: stream.url,
        external_audio_url: stream.audio_url ?? null,
        headers: stream.headers,
        external_subtitles: server.subtitles.length > 0 ? server.subtitles : activePlaybackReq.external_subtitles,
        skip_intervals: server.skip_intervals.length > 0 ? server.skip_intervals : activePlaybackReq.skip_intervals,
        start_seconds: savedPos,
        preferred_audio: server.audio_language,
        preferred_subtitle: savedSub,
        start_paused: savedPaused,
        preserve_speed: savedSpeed,
        available_streams: server.streams,
        current_quality: stream.quality,
        episode_context: {
          ...ctx,
          currentMode: server.audio_mode,
          currentStudio: server.dub_studio ?? studio ?? null,
          availableServers: res.servers,
          effectivePrefs: res.prefs,
        },
      };

      const snap = await api.playerLoad(nextReq);
      if (seq !== switchSeqRef.current) return;
      pendingRollbackRef.current = {
        generation: snap.load_generation ?? 0,
        fallbackReq,
        label: mode.toUpperCase(),
      };
      setActivePlaybackReq(nextReq);
      setPlayerSnap(snap);
    } catch {
      if (seq === switchSeqRef.current) {
        setPlayerNotice(`Failed to resolve ${mode.toUpperCase()} — kept previous working stream`);
      }
    } finally {
      if (seq === switchSeqRef.current) setSwitchingAudio(false);
    }
  };

  const handleSelectEmbeddedAudio = async (trackId: number, audioLang: string | null) => {
    await api.playerControl({ action: "set_audio_track", id: String(trackId) });
    if (audioLang) {
      void handleSaveSettings({
        ...settings,
        languages: { ...settings.languages, primary_audio: audioLang },
      });
    }
  };

  const handleSelectSubtitleTrack = async (trackId: string, subLang: string | null) => {
    await api.playerControl({ action: "set_subtitle_track", id: trackId });
    if (subLang) {
      void handleSaveSettings({
        ...settings,
        languages: { ...settings.languages, primary_subtitle: subLang },
      });
    }
  };

  const loadEpisodeWithMode = async (ep: ProviderEpisode, mode: AudioMode, explicitProv?: string | null) => {
    if (!activePlaybackReq?.episode_context) return;
    const ctx = activePlaybackReq.episode_context;
    const seq = ++switchSeqRef.current;
    setUnavailablePrompt(null);
    setSwitchingAudio(true);
    setPlayerNotice(null);
    try {
      const studio = mode === "ru_dub" ? ctx.currentStudio : null;
      const res = await api.resolveEpisodeWithPrefs({
        mediaKey: activePlaybackReq.media_key,
        anilistId: ctx.anilistId,
        malId: ctx.malId,
        titles: ctx.titles,
        episodeNumber: ep.episode_number,
        explicitAudioMode: mode,
        explicitProviderId: explicitProv ?? null,
        explicitQuality: activePlaybackReq.current_quality ?? null,
        explicitSubtitle: activeSubPreference(),
        explicitStudio: studio,
      });
      if (seq !== switchSeqRef.current) return;
      if (res.outcome.status !== "selected") {
        await api.playerControl({ action: "set_pause", paused: true }).catch(() => null);
        setUnavailablePrompt({ episode: ep, missingMode: mode });
        return;
      }
      const server = res.outcome.server;
      const stream = res.outcome.stream;
      let skips = server.skip_intervals;
      if (
        skips.length === 0 &&
        ctx.malId &&
        (res.prefs.skip_opening_mode !== "disabled" || res.prefs.skip_ending_mode !== "disabled")
      ) {
        skips = await api
          .getSkipTimes(ctx.malId, Math.round(ep.episode_number), ep.duration_seconds ?? 1440, activePlaybackReq.media_key)
          .catch(() => []);
      }

      await handlePlay({
        media_key: activePlaybackReq.media_key,
        title: activePlaybackReq.title,
        cover_url: activePlaybackReq.cover_url,
        episode_number: ep.episode_number,
        episode_title: localizedEpisodeTitle(ep, settings.languages.ui_language),
        source_kind: server.provider_id,
        target: stream.url,
        external_audio_url: stream.audio_url ?? null,
        headers: stream.headers,
        external_subtitles: server.subtitles,
        skip_intervals: skips,
        start_seconds: null,
        preferred_audio: server.audio_language,
        preferred_subtitle: res.prefs.preferred_subtitle,
        preserve_speed: settings.streaming.remember_playback_speed ? (playerSnap?.speed ?? settings.playback_speed) : 1.0,
        available_streams: server.streams,
        current_quality: stream.quality,
        episode_context: {
          ...ctx,
          currentEpisodeNumber: ep.episode_number,
          currentMode: server.audio_mode,
          currentStudio: server.dub_studio ?? studio,
          availableServers: res.servers,
          effectivePrefs: res.prefs,
        },
      });
    } catch {
      setPlayerNotice(`Failed to load Episode ${ep.episode_number}`);
    } finally {
      if (seq === switchSeqRef.current) setSwitchingAudio(false);
    }
  };

  const handleRememberAnime = async () => {
    if (!activePlaybackReq) return;
    const mk = activePlaybackReq.media_key;
    const mode = activePlaybackReq.episode_context?.currentMode ?? "sub";
    const prov = activePlaybackReq.source_kind !== "local" && activePlaybackReq.source_kind !== "direct_url"
      ? activePlaybackReq.source_kind
      : null;
    const nextPrefs = {
      ...settings.per_anime_prefs,
      [mk]: {
        media_key: mk,
        preferred_audio_mode: mode,
        preferred_provider_id: prov,
        preferred_dub_studio: activePlaybackReq.episode_context?.currentStudio ?? null,
        preferred_subtitle: activeSubPreference(),
        preferred_quality: activePlaybackReq.current_quality ?? settings.languages.preferred_quality,
        skip_opening_mode: null,
        skip_ending_mode: null,
      },
    };
    await handleSaveSettings({ ...settings, per_anime_prefs: nextPrefs });
    setPlayerNotice(`Saved preferences for this anime (${mode.toUpperCase()}${prov ? ` · ${prov}` : ""}).`);
  };

  const handleUseGlobalPrefs = async () => {
    if (!activePlaybackReq) return;
    const next = { ...settings.per_anime_prefs };
    delete next[activePlaybackReq.media_key];
    await handleSaveSettings({ ...settings, per_anime_prefs: next });
    setPlayerNotice("Cleared per-anime override — using global preferences.");
  };

  const handleSetGlobalDefaults = async () => {
    if (!activePlaybackReq) return;
    const audioLang =
      playerSnap?.actual_audio_language ??
      activePlaybackReq.preferred_audio ??
      settings.languages.primary_audio;
    const prov =
      activePlaybackReq.source_kind !== "local" && activePlaybackReq.source_kind !== "direct_url"
        ? activePlaybackReq.source_kind
        : settings.streaming.preferred_provider_id;
    await handleSaveSettings({
      ...settings,
      languages: {
        ...settings.languages,
        primary_audio: audioLang,
        primary_subtitle: activeSubPreference(),
        preferred_quality: activePlaybackReq.current_quality ?? settings.languages.preferred_quality,
      },
      streaming: {
        ...settings.streaming,
        preferred_source_policy: prov ? "specific" : settings.streaming.preferred_source_policy,
        preferred_provider_id: prov,
        preferred_dub_studio: activePlaybackReq.episode_context?.currentStudio ?? settings.streaming.preferred_dub_studio,
      },
    });
    setPlayerNotice("Updated global playback defaults.");
  };

  const handlePreloadNext = async () => {
    const ctx = activePlaybackReq?.episode_context;
    if (!ctx || !settings.streaming.preload_next_episode) return;
    const idx = ctx.episodes.findIndex((e) => Math.abs(e.episode_number - ctx.currentEpisodeNumber) < 0.05);
    const nextEp = idx >= 0 ? ctx.episodes[idx + 1] : undefined;
    if (!nextEp) return;
    const key = `${activePlaybackReq.media_key}:${nextEp.episode_number}`;
    if (preloadedEpKeyRef.current === key) return;
    preloadedEpKeyRef.current = key;
    void api
      .resolveEpisodeWithPrefs({
        mediaKey: activePlaybackReq.media_key,
        anilistId: ctx.anilistId,
        malId: ctx.malId,
        titles: ctx.titles,
        episodeNumber: nextEp.episode_number,
      })
      .catch(() => null);
  };

  const handleStepEpisode = async (delta: -1 | 1) => {
    const ctx = activePlaybackReq?.episode_context;
    if (!ctx) return;
    const idx = ctx.episodes.findIndex((e) => Math.abs(e.episode_number - ctx.currentEpisodeNumber) < 0.05);
    const nextEp = idx >= 0 ? ctx.episodes[idx + delta] : undefined;
    if (!nextEp) return;
    // Apply preferred audio if genuinely available; if missing, notify user instead of silently substituting!
    if (nextEp.available_modes.includes(ctx.currentMode)) {
      await loadEpisodeWithMode(nextEp, ctx.currentMode);
    } else {
      await api.playerControl({ action: "set_pause", paused: true }).catch(() => null);
      setUnavailablePrompt({ episode: nextEp, missingMode: ctx.currentMode });
    }
  };

  const handleClosePlayer = async () => {
    switchSeqRef.current++;
    pendingRollbackRef.current = null;
    setActivePlaybackReq(null);
    setLastGoodReq(null);
    setPlayerNotice(null);
    setUnavailablePrompt(null);
    const snap = await api.playerControl({ action: "stop" });
    setPlayerSnap(snap);
  };

  const lang = settings.languages.ui_language;

  // When video is active, render transparent overlay so GtkGLArea libmpv surface is completely visible!
  if (playerSnap?.active) {
    return (
      <PlayerOverlay
        snapshot={playerSnap}
        settings={settings}
        mediaKey={activePlaybackReq?.media_key ?? null}
        availableStreams={activePlaybackReq?.available_streams ?? []}
        currentQuality={activePlaybackReq?.current_quality ?? "auto"}
        episodeContext={activePlaybackReq?.episode_context ?? null}
        switchingAudio={switchingAudio}
        playerNotice={playerNotice}
        unavailablePrompt={unavailablePrompt}
        onDismissUnavailable={() => setUnavailablePrompt(null)}
        onPickEpisodeWithMode={(ep, m) => void loadEpisodeWithMode(ep, m)}
        onSelectServer={(srv) => void handleSelectServer(srv)}
        onSelectQuality={(st) => void handleSelectQuality(st)}
        onSelectAudioMode={(m, st) => void handleSelectAudioMode(m, st)}
        onSelectEmbeddedAudio={(id, l) => void handleSelectEmbeddedAudio(id, l)}
        onSelectSubtitleTrack={(id, l) => void handleSelectSubtitleTrack(id, l)}
        onStepEpisode={(delta) => void handleStepEpisode(delta)}
        onPreloadNext={() => void handlePreloadNext()}
        onRememberForAnime={() => void handleRememberAnime()}
        onUseGlobalPrefs={() => void handleUseGlobalPrefs()}
        onSetGlobalDefaults={() => void handleSetGlobalDefaults()}
        onClose={() => void handleClosePlayer()}
        onUpdateSettings={setSettings}
      />
    );
  }

  const navItems: { id: NavTab; icon: typeof Home; label: string }[] = [
    { id: "home", icon: Home, label: t(lang, "nav.home") },
    { id: "discover", icon: Compass, label: t(lang, "nav.discover") },
    { id: "library", icon: Bookmark, label: t(lang, "nav.library") },
    { id: "local", icon: HardDrive, label: t(lang, "nav.local") },
    { id: "downloads", icon: Download, label: t(lang, "nav.downloads") },
    { id: "settings", icon: Settings, label: t(lang, "nav.settings") },
    { id: "about", icon: Info, label: t(lang, "nav.about") },
  ];

  return (
    <div className={`app-shell flex h-screen w-screen overflow-hidden text-slate-100 ${settings.reduced_motion ? "reduced-motion" : ""}`}>
      {/* Collapsible Sidebar */}
      <aside
        className={`flex flex-col justify-between border-r border-white/10 bg-[#0c0c16]/90 p-3 transition-all duration-200 ${
          collapsed ? "w-[74px]" : "w-60"
        }`}
      >
        <div className="space-y-5">
          <div className="flex items-center justify-between px-1.5 pt-1">
            <div className="flex items-center gap-2.5 overflow-hidden">
              <img src="/astroanime-logo.svg" alt="astroAnime" className="h-8 w-8 shrink-0 rounded-lg" />
              {!collapsed && <span className="text-base font-bold tracking-tight text-white">astroAnime</span>}
            </div>
            <button
              type="button"
              onClick={() => setCollapsed((c) => !c)}
              className="rounded-lg p-1.5 text-slate-400 hover:bg-white/10 hover:text-white"
              title="Toggle sidebar"
            >
              <Menu className="h-4 w-4" />
            </button>
          </div>

          <nav className="space-y-1">
            {navItems.map((item) => {
              const Icon = item.icon;
              const active = selectedAnimeId === null && tab === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => {
                    setSelectedAnimeId(null);
                    setTab(item.id);
                  }}
                  className={`flex w-full items-center gap-3 rounded-xl px-3 py-2.5 text-sm font-medium transition ${
                    active
                      ? "bg-violet-600/25 text-white ring-1 ring-violet-500/40"
                      : "text-slate-400 hover:bg-white/5 hover:text-slate-100"
                  }`}
                >
                  <Icon className={`h-4 w-4 shrink-0 ${active ? "text-violet-300" : ""}`} />
                  {!collapsed && <span className="truncate">{item.label}</span>}
                </button>
              );
            })}
          </nav>
        </div>

        <div className="space-y-3 border-t border-white/10 pt-3">
          {!collapsed && (
            <div className="flex rounded-xl border border-white/10 bg-[#0b0b15] p-1 text-xs font-semibold">
              {(
                [
                  ["en", "English"],
                  ["ru", "Русский"],
                ] as const
              ).map(([code, label]) => (
                <button
                  key={code}
                  type="button"
                  onClick={() =>
                    void handleSaveSettings({
                      ...settings,
                      languages: { ...settings.languages, ui_language: code },
                    })
                  }
                  className={`flex-1 rounded-lg py-1 transition ${
                    lang === code ? "bg-violet-600 text-white" : "text-slate-400 hover:text-white"
                  }`}
                >
                  {label}
                </button>
              ))}
            </div>
          )}
          {!collapsed && (
            <button
              type="button"
              onClick={() =>
                void handleSaveSettings({
                  ...settings,
                  privacy: { ...settings.privacy, offline_mode: !settings.privacy.offline_mode },
                })
              }
              className={`flex w-full items-center justify-between rounded-xl px-3 py-2 text-xs font-medium ${
                settings.privacy.offline_mode
                  ? "bg-sky-500/20 text-sky-200 ring-1 ring-sky-400/40"
                  : "bg-white/5 text-slate-300 hover:bg-white/10"
              }`}
            >
              <span className="inline-flex items-center gap-1.5">
                <Shield className="h-3.5 w-3.5" />
                {settings.privacy.offline_mode ? "Offline Mode ON" : "Privacy Shield"}
              </span>
              <span className="h-2 w-2 rounded-full bg-emerald-400" />
            </button>
          )}
          {!collapsed && (
            <div className="px-2">
              <CreatorSignature compact />
            </div>
          )}
        </div>
      </aside>

      {/* Main Content */}
      <main className="flex-1 overflow-y-auto px-7 py-6">
        {selectedAnimeId !== null ? (
          <AnimeDetailPage
            anilistId={selectedAnimeId}
            settings={settings}
            onBack={() => setSelectedAnimeId(null)}
            onSelectAnime={setSelectedAnimeId}
            onPlay={(req) => void handlePlay(req)}
          />
        ) : tab === "home" ? (
          <HomePage
            settings={settings}
            onSelectAnime={setSelectedAnimeId}
            onPlay={(req) => void handlePlay(req)}
            onNavigate={(next) => setTab(next as NavTab)}
          />
        ) : tab === "discover" ? (
          <DiscoverPage settings={settings} onSelectAnime={setSelectedAnimeId} />
        ) : tab === "library" ? (
          <LibraryPage
            settings={settings}
            onSelectAnime={setSelectedAnimeId}
            onPlay={(req) => void handlePlay(req)}
          />
        ) : tab === "local" ? (
          <LocalMediaPage settings={settings} onPlay={(req) => void handlePlay(req)} />
        ) : tab === "downloads" ? (
          <div className="space-y-4">
            <h1 className="text-2xl font-bold text-white">{t(lang, "nav.downloads")}</h1>
            {downloads.length === 0 ? (
              <div className="rounded-2xl border border-white/10 bg-[#12121f] p-8 text-center text-sm text-slate-400">
                No downloaded episodes yet. Authorized downloadable streams (e.g. Jellyfin / Internet Archive) appear here.
              </div>
            ) : (
              downloads.map((dl) => (
                <div
                  key={dl.id}
                  className="flex items-center justify-between rounded-2xl border border-white/10 bg-[#12121f] p-4"
                >
                  <div>
                    <p className="text-sm font-semibold text-white">
                      {dl.title} — Ep {dl.episode_number}
                    </p>
                    <p className="text-xs text-slate-400">
                      {dl.status} · {dl.quality} · {(dl.bytes_downloaded / (1024 * 1024)).toFixed(1)} MB
                      {dl.sha256 ? ` · SHA256 ${dl.sha256.slice(0, 12)}…` : ""}
                    </p>
                  </div>
                  <div className="flex items-center gap-2">
                    {dl.status === "completed" && (
                      <button
                        type="button"
                        onClick={() =>
                          void handlePlay({
                            media_key: dl.media_key,
                            title: dl.title,
                            cover_url: null,
                            episode_number: dl.episode_number,
                            episode_title: `Offline (${dl.quality})`,
                            source_kind: "local",
                            target: dl.target_path,
                            headers: {},
                            external_subtitles: [],
                            skip_intervals: [],
                            start_seconds: null,
                            preferred_audio: dl.audio_language,
                            preferred_subtitle: settings.languages.primary_subtitle,
                          })
                        }
                        className="rounded-xl bg-violet-600 px-3 py-1.5 text-xs font-semibold text-white"
                      >
                        Play Offline
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={async () => {
                        if (!window.confirm("Remove this download?")) return;
                        await api.removeDownload(dl.id, true);
                        setDownloads(await api.listDownloads());
                      }}
                      className="rounded-lg p-2 text-slate-400 hover:bg-rose-500/20 hover:text-rose-300"
                    >
                      <Trash2 className="h-4 w-4" />
                    </button>
                  </div>
                </div>
              ))
            )}
          </div>
        ) : tab === "settings" ? (
          <SettingsPage settings={settings} onSave={handleSaveSettings} />
        ) : (
          <AboutPage settings={settings} />
        )}
      </main>
    </div>
  );
}
