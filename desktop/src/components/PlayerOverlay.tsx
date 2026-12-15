import { useEffect, useRef, useState } from "react";
import { getCurrentWindow } from "@tauri-apps/api/window";
import {
  ArrowLeft,
  BookOpen,
  Captions,
  FastForward,
  Headphones,
  List,
  Maximize2,
  Minimize2,
  Pause,
  Play,
  Rewind,
  Server,
  SkipBack,
  SkipForward,
  Sliders,
  Volume2,
  VolumeX,
} from "lucide-react";
import { api } from "../api";
import { localizedEpisodeTitle, t } from "../i18n";
import type {
  AppSettings,
  AudioMode,
  EpisodeStream,
  PlaybackEpisodeContext,
  PlayerSnapshot,
  ProviderEpisode,
  ResolvedServer,
  SubtitleAppearance,
} from "../types";

interface PlayerOverlayProps {
  snapshot: PlayerSnapshot;
  settings: AppSettings;
  mediaKey: string | null;
  availableStreams: EpisodeStream[];
  currentQuality: string;
  episodeContext: PlaybackEpisodeContext | null;
  switchingAudio: boolean;
  playerNotice: string | null;
  unavailablePrompt: { episode: ProviderEpisode; missingMode: AudioMode } | null;
  onDismissUnavailable: () => void;
  onPickEpisodeWithMode: (episode: ProviderEpisode, mode: AudioMode) => void;
  onSelectServer: (server: ResolvedServer) => void;
  onSelectQuality: (stream: EpisodeStream) => void;
  onSelectAudioMode: (mode: AudioMode, studio?: string | null) => void;
  onSelectEmbeddedAudio: (trackId: number, language: string | null) => void;
  onSelectSubtitleTrack: (trackId: string, language: string | null) => void;
  onStepEpisode: (delta: -1 | 1) => void;
  onPreloadNext: () => void;
  onRememberForAnime: () => void;
  onUseGlobalPrefs: () => void;
  onSetGlobalDefaults: () => void;
  onClose: () => void;
  onUpdateSettings: (s: AppSettings) => void;
}

const MODE_LABELS: Record<AudioMode, string> = {
  sub: "SUB",
  dub: "ENG DUB",
  ru_dub: "RU DUB",
};

function formatTime(secs: number): string {
  if (!Number.isFinite(secs) || secs < 0) return "0:00";
  const total = Math.floor(secs);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  if (h > 0) {
    return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
  }
  return `${m}:${String(s).padStart(2, "0")}`;
}

export function PlayerOverlay({
  snapshot,
  settings,
  mediaKey,
  availableStreams,
  currentQuality,
  episodeContext,
  switchingAudio,
  playerNotice,
  unavailablePrompt,
  onDismissUnavailable,
  onPickEpisodeWithMode,
  onSelectServer,
  onSelectQuality,
  onSelectAudioMode,
  onSelectEmbeddedAudio,
  onSelectSubtitleTrack,
  onStepEpisode,
  onPreloadNext,
  onRememberForAnime,
  onUseGlobalPrefs,
  onSetGlobalDefaults,
  onClose,
  onUpdateSettings,
}: PlayerOverlayProps) {
  const lang = settings.languages.ui_language;
  const [controlsVisible, setControlsVisible] = useState(true);
  const [fullscreen, setFullscreen] = useState(false);
  const [drawer, setDrawer] = useState<
    "none" | "audio" | "sources" | "episodes" | "subtitles" | "substyle" | "learning"
  >("none");
  const hideTimer = useRef<number | null>(null);
  const [subStyle, setSubStyle] = useState<SubtitleAppearance>(settings.subtitles);
  const [audioDelay, setAudioDelay] = useState(0);

  // OP/ED auto-skip state, loop prevention, and 5-second Undo Skip
  const skippedKeysRef = useRef<Set<string>>(new Set());
  const [autoSkipState, setAutoSkipState] = useState<{ key: string; kind: string; end: number; remaining: number } | null>(null);
  const [undoSkipState, setUndoSkipState] = useState<{ returnPos: number; kind: string } | null>(null);

  // Lazy-fetched servers for the in-player Sources drawer
  const [fetchedServers, setFetchedServers] = useState<ResolvedServer[]>([]);
  const [loadingServers, setLoadingServers] = useState(false);

  // Autoplay next-episode countdown
  const autoplayCancelledRef = useRef<string | null>(null);
  const [autoplayRemaining, setAutoplayRemaining] = useState<number | null>(null);

  const scheduleHide = () => {
    setControlsVisible(true);
    if (hideTimer.current) window.clearTimeout(hideTimer.current);
    hideTimer.current = window.setTimeout(() => {
      if (!snapshot.paused && drawer === "none" && !unavailablePrompt) {
        setControlsVisible(false);
      }
    }, 3000);
  };

  useEffect(() => {
    scheduleHide();
    return () => {
      if (hideTimer.current) window.clearTimeout(hideTimer.current);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [snapshot.paused, drawer, unavailablePrompt]);

  const toggleFullscreen = async () => {
    const win = getCurrentWindow();
    const next = !(await win.isFullscreen());
    await win.setFullscreen(next);
    setFullscreen(next);
  };

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement || e.target instanceof HTMLSelectElement) return;
      if (e.code === "Space") {
        e.preventDefault();
        void api.playerControl({ action: "toggle_pause" });
      } else if (e.key === "f" || e.key === "F") {
        e.preventDefault();
        void toggleFullscreen();
      } else if (e.key === "Escape") {
        if (unavailablePrompt) {
          onDismissUnavailable();
        } else if (drawer !== "none") {
          setDrawer("none");
        } else if (fullscreen) {
          void toggleFullscreen();
        } else {
          onClose();
        }
      } else if (e.key === "ArrowLeft") {
        e.preventDefault();
        void api.playerControl({ action: "seek_relative", seconds: -settings.skip_interval_secs });
      } else if (e.key === "ArrowRight") {
        e.preventDefault();
        void api.playerControl({ action: "seek_relative", seconds: settings.skip_interval_secs });
      } else if (e.key === "ArrowUp") {
        e.preventDefault();
        void api.playerControl({ action: "set_volume", volume: Math.min(150, snapshot.volume + 5) });
      } else if (e.key === "ArrowDown") {
        e.preventDefault();
        void api.playerControl({ action: "set_volume", volume: Math.max(0, snapshot.volume - 5) });
      } else if (e.key === "m" || e.key === "M") {
        e.preventDefault();
        void api.playerControl({ action: "set_mute", muted: !snapshot.muted });
      } else if (e.key === "a" || e.key === "A") {
        e.preventDefault();
        setDrawer((prev) => (prev === "audio" ? "none" : "audio"));
      } else if (e.key === "s" || e.key === "S") {
        e.preventDefault();
        setDrawer((prev) => (prev === "subtitles" ? "none" : "subtitles"));
      }
      scheduleHide();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [snapshot.volume, snapshot.muted, fullscreen, drawer, unavailablePrompt, settings.skip_interval_secs]);

  // Reset per-episode timers & lazy server list when episode/load generation changes
  useEffect(() => {
    skippedKeysRef.current.clear();
    setAutoSkipState(null);
    setUndoSkipState(null);
    setAutoplayRemaining(null);
    autoplayCancelledRef.current = null;
    setFetchedServers(episodeContext?.availableServers ?? []);
  }, [snapshot.load_generation, snapshot.episode_number, episodeContext?.availableServers]);

  const animePref = mediaKey && settings.streaming.remember_per_anime ? settings.per_anime_prefs[mediaKey] : undefined;
  const skipOpMode = animePref?.skip_opening_mode ?? settings.streaming.skip_opening_mode;
  const skipEdMode = animePref?.skip_ending_mode ?? settings.streaming.skip_ending_mode;

  const activeSkip = snapshot.skip_intervals.find((iv) => {
    const mode = iv.kind === "op" ? skipOpMode : skipEdMode;
    if (mode === "disabled") return false;
    // Post-credit preservation: never auto-cut or force skip an ending near true end
    if (iv.kind === "ed" && snapshot.duration > 30 && snapshot.duration - iv.end_seconds <= 12) {
      return mode === "show_button" && snapshot.position >= iv.start_seconds && snapshot.position < iv.end_seconds - 0.5;
    }
    return snapshot.position >= iv.start_seconds && snapshot.position < iv.end_seconds - 0.5;
  });

  // Trigger OP/ED auto-skip countdown once per interval without looping after manual seek
  useEffect(() => {
    if (!activeSkip || snapshot.paused) {
      setAutoSkipState(null);
      return;
    }
    const mode = activeSkip.kind === "op" ? skipOpMode : skipEdMode;
    const key = `${snapshot.episode_number ?? 0}:${activeSkip.kind}:${Math.round(activeSkip.start_seconds)}`;
    if (mode !== "auto_skip" || skippedKeysRef.current.has(key)) return;
    if (autoSkipState?.key === key) return;
    setAutoSkipState({
      key,
      kind: activeSkip.kind,
      end: activeSkip.end_seconds,
      remaining: settings.streaming.skip_auto_countdown_seconds,
    });
  }, [activeSkip, snapshot.paused, snapshot.episode_number, skipOpMode, skipEdMode, settings.streaming.skip_auto_countdown_seconds, autoSkipState?.key]);

  useEffect(() => {
    if (!autoSkipState || snapshot.paused) return;
    if (autoSkipState.remaining <= 0) {
      const returnPos = snapshot.position;
      skippedKeysRef.current.add(autoSkipState.key);
      void api.playerControl({ action: "seek_absolute", seconds: autoSkipState.end });
      setUndoSkipState({ returnPos, kind: autoSkipState.kind });
      setAutoSkipState(null);
      return;
    }
    const id = window.setTimeout(() => {
      setAutoSkipState((cur) => (cur ? { ...cur, remaining: cur.remaining - 1 } : null));
    }, 1000);
    return () => window.clearTimeout(id);
  }, [autoSkipState, snapshot.paused, snapshot.position]);

  useEffect(() => {
    if (!undoSkipState) return;
    const id = window.setTimeout(() => setUndoSkipState(null), 5000);
    return () => window.clearTimeout(id);
  }, [undoSkipState]);

  const audioTracks = snapshot.tracks.filter((tr) => tr.type === "audio");
  const subTracks = snapshot.tracks.filter((tr) => tr.type === "sub");
  const anySubSelected = subTracks.some((tr) => tr.selected);

  const currentEp = episodeContext?.episodes.find(
    (e) => Math.abs(e.episode_number - episodeContext.currentEpisodeNumber) < 0.05,
  );
  const currentEpIdx = episodeContext
    ? episodeContext.episodes.findIndex(
        (e) => Math.abs(e.episode_number - episodeContext.currentEpisodeNumber) < 0.05,
      )
    : -1;
  const hasPrevEp = currentEpIdx > 0;
  const hasNextEp = currentEpIdx >= 0 && episodeContext != null && currentEpIdx < episodeContext.episodes.length - 1;

  // Next episode preloading near last 45s + autoplay countdown near EOF
  useEffect(() => {
    if (!hasNextEp || snapshot.duration <= 30) return;
    const rem = snapshot.duration - snapshot.position;
    if (rem <= 45 && rem > 0) {
      onPreloadNext();
    }
    const epKey = `${snapshot.episode_number ?? 0}`;
    if (
      settings.autoplay_next &&
      !snapshot.paused &&
      rem <= 1.2 &&
      autoplayRemaining === null &&
      autoplayCancelledRef.current !== epKey
    ) {
      setAutoplayRemaining(settings.autoplay_countdown_secs);
    }
  }, [hasNextEp, snapshot.duration, snapshot.position, snapshot.paused, snapshot.episode_number, settings.autoplay_next, settings.autoplay_countdown_secs, autoplayRemaining, onPreloadNext]);

  useEffect(() => {
    if (autoplayRemaining === null) return;
    if (autoplayRemaining <= 0) {
      setAutoplayRemaining(null);
      onStepEpisode(1);
      return;
    }
    const id = window.setTimeout(() => {
      setAutoplayRemaining((c) => (c !== null ? c - 1 : null));
    }, 1000);
    return () => window.clearTimeout(id);
  }, [autoplayRemaining, onStepEpisode]);

  const activeAudioLabel = episodeContext
    ? MODE_LABELS[episodeContext.currentMode]
    : (snapshot.actual_audio_language?.toUpperCase() ?? audioTracks.find((tr) => tr.selected)?.lang?.toUpperCase() ?? t(lang, "player.audio"));

  const honestQualityLabel = (q: string) => {
    if (q.toLowerCase() === "auto" && snapshot.video_height && snapshot.video_height > 0) {
      return `AUTO (${snapshot.video_height}p)`;
    }
    return q.toUpperCase();
  };

  const openSourcesDrawer = async () => {
    if (drawer === "sources") {
      setDrawer("none");
      return;
    }
    setDrawer("sources");
    if (episodeContext && fetchedServers.length === 0) {
      setLoadingServers(true);
      try {
        const srvs = await api.resolveEpisodeServers(
          episodeContext.anilistId,
          episodeContext.malId,
          episodeContext.titles,
          episodeContext.currentEpisodeNumber,
          episodeContext.currentMode,
          episodeContext.currentStudio,
          null,
        );
        setFetchedServers(srvs);
      } catch {
        // ignore network error; user keeps current stream
      } finally {
        setLoadingServers(false);
      }
    }
  };

  const applyStyle = (next: SubtitleAppearance) => {
    setSubStyle(next);
    void api.playerApplySubtitles(next);
    onUpdateSettings({ ...settings, subtitles: next });
  };

  const handleLoadSubFile = async () => {
    const path = await api.pickSubtitleFile();
    if (path) {
      await api.playerControl({ action: "add_external_subtitle", path });
    }
  };

  return (
    <div
      className={`fixed inset-0 z-50 flex flex-col justify-between bg-transparent select-none ${
        !controlsVisible && fullscreen ? "cursor-none" : ""
      }`}
      onMouseMove={scheduleHide}
      onDoubleClick={() => void toggleFullscreen()}
    >
      {/* Top gradient bar (transparent in center so GtkGLArea libmpv video shines through) */}
      <div
        className={`flex items-center justify-between bg-gradient-to-b from-black/80 via-black/40 to-transparent px-6 py-4 transition-opacity duration-200 ${
          controlsVisible ? "opacity-100" : "opacity-0 pointer-events-none"
        }`}
      >
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={onClose}
            className="flex items-center gap-2 rounded-lg bg-white/10 px-3 py-1.5 text-sm font-medium text-white hover:bg-violet-500/40"
          >
            <ArrowLeft className="h-4 w-4" />
            <span>Back</span>
          </button>
          <div>
            <h2 className="text-base font-semibold text-white">
              {snapshot.title ?? "Now Playing"}
              {snapshot.episode_number != null ? ` — Ep ${snapshot.episode_number}` : ""}
            </h2>
            {snapshot.episode_title && <p className="text-xs text-slate-300">{snapshot.episode_title}</p>}
          </div>
        </div>

        <div className="flex items-center gap-2 text-xs">
          {switchingAudio && (
            <span className="rounded-full bg-violet-500/30 px-3 py-1 text-violet-100">
              {t(lang, "player.switching")}
            </span>
          )}
          {(playerNotice || snapshot.audio_mismatch_warning) && (
            <span className="rounded-full bg-amber-500/25 px-3 py-1 text-amber-200">
              {playerNotice ?? snapshot.audio_mismatch_warning}
            </span>
          )}
          {snapshot.source_kind && (
            <span className="rounded-md bg-violet-500/20 px-2.5 py-1 text-violet-200 uppercase">
              {snapshot.source_kind} · {honestQualityLabel(currentQuality)}
            </span>
          )}
          {(snapshot.buffering && !switchingAudio) && (
            <span className="rounded-full bg-sky-500/20 px-3 py-1 text-sky-300">Buffering...</span>
          )}
          {snapshot.last_error && (
            <span className="rounded-full bg-rose-500/25 px-3 py-1 text-rose-200">{snapshot.last_error}</span>
          )}
          <span className="rounded-md bg-white/10 px-2.5 py-1 text-slate-300">
            hwdec: {snapshot.hwdec_current || "sw"}
          </span>
        </div>
      </div>

      {/* Explicit alternative selector when next/prev episode lacks user's preferred audio language */}
      {unavailablePrompt && (
        <div className="pointer-events-auto mx-auto max-w-md rounded-2xl border border-amber-400/40 bg-[#121222]/95 p-5 text-center shadow-2xl">
          <h3 className="text-sm font-bold text-white">{t(lang, "player.unavailableTitle")}</h3>
          <p className="mt-1 text-xs text-slate-300">
            Ep {unavailablePrompt.episode.episode_number}: {MODE_LABELS[unavailablePrompt.missingMode]} is unavailable. Select an available audio language:
          </p>
          <div className="mt-3 flex flex-wrap justify-center gap-2">
            {unavailablePrompt.episode.available_modes.map((m) => (
              <button
                key={m}
                type="button"
                onClick={() => onPickEpisodeWithMode(unavailablePrompt.episode, m)}
                className="rounded-xl bg-violet-600 px-3.5 py-1.5 text-xs font-semibold text-white hover:bg-violet-500"
              >
                {MODE_LABELS[m]}
              </button>
            ))}
            <button
              type="button"
              onClick={onDismissUnavailable}
              className="rounded-xl bg-white/10 px-3.5 py-1.5 text-xs text-slate-300 hover:bg-white/20"
            >
              Stay
            </button>
          </div>
        </div>
      )}

      {/* Auto-Skip Countdown / Manual Skip OP & ED / 5s Undo Skip */}
      <div className="pointer-events-auto self-end px-8 flex flex-col items-end gap-2">
        {autoSkipState && (
          <div className="flex items-center gap-3 rounded-xl border border-violet-400/50 bg-[#121222]/95 px-4 py-2 text-xs text-white shadow-lg">
            <span>
              Auto-skipping {autoSkipState.kind === "op" ? "Opening" : "Ending"} in {autoSkipState.remaining}s...
            </span>
            <button
              type="button"
              onClick={() => {
                skippedKeysRef.current.add(autoSkipState.key);
                setAutoSkipState(null);
              }}
              className="rounded-lg bg-white/15 px-2.5 py-1 hover:bg-white/25"
            >
              Cancel
            </button>
          </div>
        )}
        {activeSkip && !autoSkipState && (
          <button
            type="button"
            onClick={() => {
              const returnPos = snapshot.position;
              skippedKeysRef.current.add(
                `${snapshot.episode_number ?? 0}:${activeSkip.kind}:${Math.round(activeSkip.start_seconds)}`,
              );
              void api.playerControl({ action: "seek_absolute", seconds: activeSkip.end_seconds });
              setUndoSkipState({ returnPos, kind: activeSkip.kind });
            }}
            className="rounded-xl border border-violet-400/50 bg-[#121222]/90 px-4 py-2 text-sm font-semibold text-white shadow-lg hover:bg-violet-600"
          >
            {activeSkip.kind === "op" ? t(lang, "player.skipOp") : t(lang, "player.skipEd")} →
          </button>
        )}
        {undoSkipState && (
          <button
            type="button"
            onClick={() => {
              void api.playerControl({ action: "seek_absolute", seconds: undoSkipState.returnPos });
              setUndoSkipState(null);
            }}
            className="rounded-xl border border-sky-400/40 bg-[#121222]/95 px-3.5 py-1.5 text-xs font-semibold text-sky-200 shadow-lg hover:bg-sky-600 hover:text-white"
          >
            ↺ {t(lang, "player.undoSkip")}
          </button>
        )}
        {autoplayRemaining !== null && (
          <div className="flex items-center gap-3 rounded-xl border border-violet-400/50 bg-[#121222]/95 px-4 py-2.5 text-xs text-white shadow-2xl">
            <span>
              {t(lang, "player.nextEpIn")} {autoplayRemaining}s
            </span>
            <button
              type="button"
              onClick={() => {
                setAutoplayRemaining(null);
                onStepEpisode(1);
              }}
              className="rounded-lg bg-violet-600 px-3 py-1 font-semibold hover:bg-violet-500"
            >
              {t(lang, "player.playNow")}
            </button>
            <button
              type="button"
              onClick={() => {
                autoplayCancelledRef.current = `${snapshot.episode_number ?? 0}`;
                setAutoplayRemaining(null);
              }}
              className="rounded-lg bg-white/10 px-2.5 py-1 hover:bg-white/20"
            >
              {t(lang, "player.cancelAutoplay")}
            </button>
          </div>
        )}
      </div>

      {/* Side Drawers: Dedicated Audio & Language, Subtitles, Styling, and Language Learning */}
      {drawer !== "none" && (
        <div className="pointer-events-auto absolute right-6 top-20 bottom-28 w-84 overflow-y-auto rounded-2xl glass-panel p-4 text-sm text-slate-200 shadow-2xl">
          {drawer === "audio" && (
            <div className="space-y-4">
              <div className="flex items-center justify-between">
                <h3 className="text-xs font-semibold uppercase tracking-wider text-violet-300">
                  {t(lang, "player.audioMenu")}
                </h3>
                <span className="rounded bg-white/10 px-1.5 py-0.5 text-[10px] text-slate-300">Shortcut: A</span>
              </div>

              {/* Provider Stream Audio Versions (SUB | ENG DUB | RU DUB) */}
              {currentEp && episodeContext && (
                <div className="space-y-2">
                  <p className="text-[11px] font-medium uppercase tracking-wide text-slate-400">
                    {t(lang, "player.streamVersions")}
                  </p>
                  <div className="space-y-1.5">
                    {currentEp.available_modes.map((m) => {
                      const active = episodeContext.currentMode === m;
                      return (
                        <button
                          key={m}
                          type="button"
                          disabled={switchingAudio}
                          onClick={() => onSelectAudioMode(m, m === "ru_dub" ? episodeContext.currentStudio : null)}
                          className={`flex w-full items-center justify-between rounded-xl px-3 py-2 text-xs font-semibold transition ${
                            active
                              ? "bg-violet-600 text-white shadow-md shadow-violet-600/25"
                              : "bg-white/5 text-slate-200 hover:bg-white/15"
                          } disabled:opacity-50`}
                        >
                          <span>{MODE_LABELS[m]}</span>
                          <span className="text-[10px] opacity-80">
                            {m === "sub" ? "Japanese · Stream" : m === "dub" ? "English · Stream" : "Russian · Stream"}
                          </span>
                        </button>
                      );
                    })}
                  </div>

                  {/* Multiple Russian Dub Studios when genuinely available */}
                  {currentEp.dub_studios.length > 1 && episodeContext.currentMode === "ru_dub" && (
                    <div className="space-y-1 pt-1">
                      <p className="text-[11px] font-medium text-sky-300">{t(lang, "player.dubStudio")}</p>
                      {currentEp.dub_studios.map((st) => (
                        <button
                          key={st}
                          type="button"
                          disabled={switchingAudio}
                          onClick={() => onSelectAudioMode("ru_dub", st)}
                          className={`w-full rounded-lg px-3 py-1.5 text-left text-xs ${
                            episodeContext.currentStudio === st
                              ? "bg-sky-600 text-white"
                              : "bg-white/5 hover:bg-white/10"
                          }`}
                        >
                          {st}
                        </button>
                      ))}
                    </div>
                  )}
                </div>
              )}

              {/* Embedded Audio Tracks (Instant local/container track switch without rebuffering) */}
              <div className="space-y-1.5">
                <p className="text-[11px] font-medium uppercase tracking-wide text-slate-400">
                  {t(lang, "player.embeddedAudio")}
                </p>
                {audioTracks.length === 0 && <p className="text-xs text-slate-400">Default stream audio</p>}
                {audioTracks.map((tr) => (
                  <button
                    key={tr.id}
                    type="button"
                    onClick={() => onSelectEmbeddedAudio(tr.id, tr.lang ?? null)}
                    className={`flex w-full items-center justify-between rounded-lg px-3 py-1.5 text-left text-xs ${
                      tr.selected ? "bg-violet-600 text-white" : "bg-white/5 hover:bg-white/10"
                    }`}
                  >
                    <span className="truncate">
                      #{tr.id} {tr.title ?? tr.lang?.toUpperCase() ?? "Track"} ({tr.codec ?? "audio"})
                    </span>
                    <span className="ml-2 shrink-0 rounded bg-black/30 px-1.5 py-0.5 text-[10px] text-sky-300">
                      {tr.external ? "Stream" : "Embedded"}
                    </span>
                  </button>
                ))}
              </div>

              {/* Actual Playback State & Per-Anime / Global Preference Actions */}
              <div className="space-y-2 border-t border-white/10 pt-3">
                <p className="text-[11px] font-medium uppercase tracking-wide text-sky-300">
                  {t(lang, "player.prefs")}
                </p>
                <div className="rounded-xl bg-[#0b0b15] p-2.5 text-[11px] space-y-1 text-slate-300">
                  <div>Source: <strong className="text-white">{snapshot.source_kind ?? "local"}</strong></div>
                  <div>
                    Audio: <strong className="text-white">{snapshot.actual_audio_language?.toUpperCase() ?? activeAudioLabel}</strong>
                    {episodeContext?.effectivePrefs && (
                      <span className="text-slate-400"> (pref: {episodeContext.effectivePrefs.audio_language.toUpperCase()})</span>
                    )}
                  </div>
                  <div>Quality: <strong className="text-white">{honestQualityLabel(currentQuality)}</strong></div>
                </div>
                <div className="flex flex-col gap-1.5 text-xs">
                  <button
                    type="button"
                    onClick={onRememberForAnime}
                    className="w-full rounded-lg bg-violet-600/80 py-1.5 font-medium text-white hover:bg-violet-500"
                  >
                    {t(lang, "player.rememberAnime")}
                  </button>
                  <button
                    type="button"
                    onClick={onSetGlobalDefaults}
                    className="w-full rounded-lg bg-white/10 py-1.5 text-slate-200 hover:bg-white/20"
                  >
                    {t(lang, "player.setGlobalDefault")}
                  </button>
                  {animePref && (
                    <button
                      type="button"
                      onClick={onUseGlobalPrefs}
                      className="w-full rounded-lg bg-white/5 py-1.5 text-slate-300 hover:bg-white/15"
                    >
                      {t(lang, "player.useGlobalPrefs")}
                    </button>
                  )}
                </div>
              </div>
            </div>
          )}

          {drawer === "sources" && (
            <div className="space-y-3">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-violet-300">
                {t(lang, "player.sources")}
              </h3>
              {loadingServers ? (
                <p className="text-xs text-slate-400">Resolving compatible sources...</p>
              ) : fetchedServers.length === 0 ? (
                <p className="text-xs text-slate-400">Active stream: {snapshot.source_kind ?? "local"}</p>
              ) : (
                <div className="space-y-1.5">
                  {fetchedServers.map((srv) => {
                    const isActive =
                      srv.provider_id === snapshot.source_kind &&
                      srv.audio_mode === episodeContext?.currentMode &&
                      (!episodeContext?.currentStudio || srv.dub_studio === episodeContext.currentStudio);
                    return (
                      <button
                        key={`${srv.provider_id}-${srv.server_name}-${srv.audio_language}`}
                        type="button"
                        disabled={switchingAudio}
                        onClick={() => onSelectServer(srv)}
                        className={`w-full rounded-xl p-2.5 text-left text-xs transition ${
                          isActive
                            ? "bg-violet-600 text-white"
                            : "bg-white/5 text-slate-200 hover:bg-white/15"
                        }`}
                      >
                        <div className="flex items-center justify-between font-semibold">
                          <span>{srv.provider_name}</span>
                          <span className="text-[10px] uppercase">{srv.audio_language}</span>
                        </div>
                        <p className="text-[11px] opacity-80">
                          {srv.server_name}
                          {srv.dub_studio ? ` · ${srv.dub_studio}` : ""}
                          {` · ${srv.streams.map((s) => s.quality).join("/")}`}
                        </p>
                      </button>
                    );
                  })}
                </div>
              )}
            </div>
          )}

          {drawer === "episodes" && episodeContext && (
            <div className="space-y-2">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-violet-300">
                {t(lang, "player.episodes")}
              </h3>
              <div className="space-y-1">
                {episodeContext.episodes.map((ep) => {
                  const active = Math.abs(ep.episode_number - episodeContext.currentEpisodeNumber) < 0.05;
                  return (
                    <button
                      key={`${ep.provider_id}-${ep.episode_number}`}
                      type="button"
                      onClick={() => {
                        setDrawer("none");
                        onPickEpisodeWithMode(ep, episodeContext.currentMode);
                      }}
                      className={`w-full rounded-lg px-3 py-2 text-left text-xs ${
                        active ? "bg-violet-600 text-white font-semibold" : "bg-white/5 hover:bg-white/15"
                      }`}
                    >
                      Ep {ep.episode_number} — {localizedEpisodeTitle(ep, lang)}
                    </button>
                  );
                })}
              </div>
            </div>
          )}

          {drawer === "subtitles" && (
            <div className="space-y-3">
              <div className="flex items-center justify-between">
                <h3 className="text-xs font-semibold uppercase tracking-wider text-sky-300">
                  {t(lang, "player.subtitles")}
                </h3>
                <button
                  type="button"
                  onClick={() => void handleLoadSubFile()}
                  className="rounded-md bg-sky-500/20 px-2 py-0.5 text-[11px] text-sky-300 hover:bg-sky-500/35"
                >
                  + {t(lang, "player.loadExternalSub")}
                </button>
              </div>
              <div className="space-y-1">
                <button
                  type="button"
                  onClick={() => onSelectSubtitleTrack("no", "no")}
                  className={`w-full rounded-lg px-3 py-1.5 text-left text-xs ${
                    !anySubSelected ? "bg-sky-600 text-white" : "bg-white/5 hover:bg-white/10"
                  }`}
                >
                  Off
                </button>
                {subTracks.map((tr) => (
                  <button
                    key={tr.id}
                    type="button"
                    onClick={() => onSelectSubtitleTrack(String(tr.id), tr.lang ?? null)}
                    className={`w-full rounded-lg px-3 py-1.5 text-left text-xs ${
                      tr.selected ? "bg-sky-600 text-white" : "bg-white/5 hover:bg-white/10"
                    }`}
                  >
                    #{tr.id} {tr.title ?? tr.lang?.toUpperCase() ?? "Sub"} {tr.external ? "(External)" : "(Embedded)"}
                  </button>
                ))}
              </div>
            </div>
          )}

          {drawer === "substyle" && (
            <div className="space-y-3">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-violet-300">
                Subtitle & Audio Sync
              </h3>
              <label className="block text-xs">
                Font Size: {subStyle.font_size}px
                <input
                  type="range"
                  min={20}
                  max={84}
                  value={subStyle.font_size}
                  onChange={(e) => applyStyle({ ...subStyle, font_size: Number(e.target.value) })}
                  className="mt-1 w-full accent-violet-500"
                />
              </label>
              <label className="block text-xs">
                Outline Thickness: {subStyle.outline_thickness.toFixed(1)}
                <input
                  type="range"
                  min={0}
                  max={6}
                  step={0.2}
                  value={subStyle.outline_thickness}
                  onChange={(e) => applyStyle({ ...subStyle, outline_thickness: Number(e.target.value) })}
                  className="mt-1 w-full accent-violet-500"
                />
              </label>
              <label className="block text-xs">
                Background Opacity: {Math.round(subStyle.background_opacity * 100)}%
                <input
                  type="range"
                  min={0}
                  max={1}
                  step={0.05}
                  value={subStyle.background_opacity}
                  onChange={(e) => applyStyle({ ...subStyle, background_opacity: Number(e.target.value) })}
                  className="mt-1 w-full accent-violet-500"
                />
              </label>
              <label className="block text-xs">
                Vertical Margin (Y): {subStyle.margin_y}
                <input
                  type="range"
                  min={0}
                  max={300}
                  value={subStyle.margin_y}
                  onChange={(e) => applyStyle({ ...subStyle, margin_y: Number(e.target.value) })}
                  className="mt-1 w-full accent-violet-500"
                />
              </label>
              <label className="block text-xs">
                Horizontal Margin (X): {subStyle.margin_x}
                <input
                  type="range"
                  min={0}
                  max={250}
                  value={subStyle.margin_x}
                  onChange={(e) => applyStyle({ ...subStyle, margin_x: Number(e.target.value) })}
                  className="mt-1 w-full accent-violet-500"
                />
              </label>
              <label className="block text-xs">
                Subtitle Delay: {subStyle.timing_offset.toFixed(1)}s
                <input
                  type="range"
                  min={-10}
                  max={10}
                  step={0.1}
                  value={subStyle.timing_offset}
                  onChange={(e) => applyStyle({ ...subStyle, timing_offset: Number(e.target.value) })}
                  className="mt-1 w-full accent-sky-400"
                />
              </label>
              <label className="block text-xs">
                Audio Delay: {audioDelay.toFixed(1)}s
                <input
                  type="range"
                  min={-5}
                  max={5}
                  step={0.1}
                  value={audioDelay}
                  onChange={(e) => {
                    const v = Number(e.target.value);
                    setAudioDelay(v);
                    void api.playerControl({ action: "set_audio_delay", seconds: v });
                  }}
                  className="mt-1 w-full accent-sky-400"
                />
              </label>
              <div className="flex gap-2">
                <label className="flex-1 text-xs">
                  Text
                  <input
                    type="color"
                    value={subStyle.color}
                    onChange={(e) => applyStyle({ ...subStyle, color: e.target.value })}
                    className="mt-1 h-7 w-full rounded bg-transparent"
                  />
                </label>
                <label className="flex-1 text-xs">
                  Outline
                  <input
                    type="color"
                    value={subStyle.outline_color}
                    onChange={(e) => applyStyle({ ...subStyle, outline_color: e.target.value })}
                    className="mt-1 h-7 w-full rounded bg-transparent"
                  />
                </label>
              </div>
              <button
                type="button"
                onClick={() =>
                  applyStyle({
                    font: "sans-serif",
                    font_size: 46,
                    color: "#FFFFFF",
                    outline_color: "#000000",
                    outline_thickness: 2.2,
                    background_opacity: 0,
                    margin_y: 36,
                    margin_x: 24,
                    timing_offset: 0,
                  })
                }
                className="w-full rounded-lg bg-white/10 py-1.5 text-xs hover:bg-white/20"
              >
                Reset Subtitle Defaults
              </button>
            </div>
          )}

          {drawer === "learning" && (
            <div className="space-y-3">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-sky-300">
                {t(lang, "player.learning")} (Dual Subtitles)
              </h3>
              <p className="text-xs text-slate-400">
                Display a simultaneous secondary subtitle track (e.g. Japanese + English or Japanese + Russian) at the top of the frame.
              </p>
              <div className="space-y-1">
                <button
                  type="button"
                  onClick={() => void api.playerControl({ action: "set_secondary_subtitle_track", id: "no" })}
                  className="w-full rounded-lg bg-white/5 px-3 py-1.5 text-left text-xs hover:bg-white/10"
                >
                  Secondary Track: Off
                </button>
                {subTracks.map((tr) => (
                  <button
                    key={tr.id}
                    type="button"
                    onClick={() => void api.playerControl({ action: "set_secondary_subtitle_track", id: String(tr.id) })}
                    className="w-full rounded-lg bg-white/5 px-3 py-1.5 text-left text-xs hover:bg-violet-500/30"
                  >
                    Top Track #{tr.id}: {tr.title ?? tr.lang?.toUpperCase() ?? "Subtitle"}
                  </button>
                ))}
              </div>
              <div className="flex gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => void api.playerControl({ action: "seek_relative", seconds: -4 })}
                  className="flex-1 rounded-lg bg-violet-600/80 py-1.5 text-xs font-medium hover:bg-violet-500"
                >
                  ↺ Repeat Line (-4s)
                </button>
                <button
                  type="button"
                  onClick={() => void api.playerControl({ action: "toggle_pause" })}
                  className="flex-1 rounded-lg bg-white/10 py-1.5 text-xs hover:bg-white/20"
                >
                  Pause / Study
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      {/* Bottom Playback Controls Bar (No creator signature over playing video!) */}
      <div
        className={`bg-gradient-to-t from-black/85 via-black/55 to-transparent px-6 pb-5 pt-8 transition-opacity duration-200 ${
          controlsVisible ? "opacity-100" : "opacity-0 pointer-events-none"
        }`}
      >
        <div className="mb-3 flex items-center gap-3">
          <span className="w-12 text-right font-mono text-xs text-slate-300">{formatTime(snapshot.position)}</span>
          <input
            type="range"
            min={0}
            max={Math.max(1, snapshot.duration)}
            step={0.5}
            value={Math.min(snapshot.position, Math.max(1, snapshot.duration))}
            onChange={(e) => void api.playerControl({ action: "seek_absolute", seconds: Number(e.target.value) })}
            className="h-1.5 flex-1 cursor-pointer accent-violet-500"
          />
          <span className="w-12 font-mono text-xs text-slate-300">{formatTime(snapshot.duration)}</span>
        </div>

        <div className="flex items-center justify-between gap-4">
          <div className="flex items-center gap-2">
            {hasPrevEp && (
              <button
                type="button"
                onClick={() => onStepEpisode(-1)}
                className="rounded-lg p-2 text-slate-200 hover:bg-white/15"
                title={t(lang, "player.prevEp")}
              >
                <SkipBack className="h-4 w-4" />
              </button>
            )}
            <button
              type="button"
              onClick={() => void api.playerControl({ action: "seek_relative", seconds: -settings.skip_interval_secs })}
              className="rounded-lg p-2 text-slate-200 hover:bg-white/15"
              title={`-${settings.skip_interval_secs}s`}
            >
              <Rewind className="h-5 w-5" />
            </button>
            <button
              type="button"
              onClick={() => void api.playerControl({ action: "toggle_pause" })}
              className="rounded-full bg-violet-600 p-2.5 text-white hover:bg-violet-500"
            >
              {snapshot.paused ? <Play className="h-5 w-5" /> : <Pause className="h-5 w-5" />}
            </button>
            <button
              type="button"
              onClick={() => void api.playerControl({ action: "seek_relative", seconds: settings.skip_interval_secs })}
              className="rounded-lg p-2 text-slate-200 hover:bg-white/15"
              title={`+${settings.skip_interval_secs}s`}
            >
              <FastForward className="h-5 w-5" />
            </button>
            {hasNextEp && (
              <button
                type="button"
                onClick={() => onStepEpisode(1)}
                className="rounded-lg p-2 text-slate-200 hover:bg-white/15"
                title={t(lang, "player.nextEp")}
              >
                <SkipForward className="h-4 w-4" />
              </button>
            )}

            <button
              type="button"
              onClick={() => void api.playerControl({ action: "set_mute", muted: !snapshot.muted })}
              className="ml-2 rounded-lg p-2 text-slate-200 hover:bg-white/15"
            >
              {snapshot.muted || snapshot.volume === 0 ? <VolumeX className="h-4 w-4" /> : <Volume2 className="h-4 w-4" />}
            </button>
            <input
              type="range"
              min={0}
              max={150}
              value={snapshot.muted ? 0 : snapshot.volume}
              onChange={(e) => void api.playerControl({ action: "set_volume", volume: Number(e.target.value) })}
              className="w-24 accent-sky-400"
            />
          </div>

          <div className="flex items-center gap-2">
            {/* In-Player Sources Button */}
            {episodeContext && (
              <button
                type="button"
                onClick={() => void openSourcesDrawer()}
                className={`inline-flex items-center gap-1 rounded-lg px-2.5 py-1.5 text-xs font-semibold ${
                  drawer === "sources" ? "bg-violet-600 text-white" : "bg-white/10 text-slate-100 hover:bg-white/20"
                }`}
                title={t(lang, "player.sources")}
              >
                <Server className="h-3.5 w-3.5" />
                <span>{t(lang, "player.sources")}</span>
              </button>
            )}

            {/* In-Player Episodes Drawer Button */}
            {episodeContext && episodeContext.episodes.length > 1 && (
              <button
                type="button"
                onClick={() => setDrawer((d) => (d === "episodes" ? "none" : "episodes"))}
                className={`rounded-lg p-2 ${
                  drawer === "episodes" ? "bg-violet-600 text-white" : "bg-white/10 text-slate-200 hover:bg-white/20"
                }`}
                title={t(lang, "player.episodes")}
              >
                <List className="h-4 w-4" />
              </button>
            )}

            {/* Dedicated In-Player Audio & Language Button (Shortcut: A) */}
            <button
              type="button"
              onClick={() => setDrawer((d) => (d === "audio" ? "none" : "audio"))}
              className={`inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-xs font-semibold ${
                drawer === "audio" ? "bg-violet-600 text-white" : "bg-white/10 text-slate-100 hover:bg-white/20"
              }`}
              title={`${t(lang, "player.audioMenu")} (A)`}
            >
              <Headphones className="h-3.5 w-3.5" />
              <span>{activeAudioLabel}</span>
            </button>

            {availableStreams.length > 0 && (
              <select
                value={currentQuality}
                onChange={(e) => {
                  const chosen = availableStreams.find((s) => s.quality === e.target.value);
                  if (chosen) onSelectQuality(chosen);
                }}
                className="rounded-lg border border-white/15 bg-[#16162a] px-2.5 py-1 text-xs font-semibold text-white outline-none"
                aria-label={t(lang, "player.quality")}
                title={t(lang, "player.quality")}
              >
                {availableStreams.map((st) => (
                  <option key={`${st.quality}-${st.url}`} value={st.quality} className="bg-[#121222]">
                    {honestQualityLabel(st.quality)}
                  </option>
                ))}
              </select>
            )}

            <select
              value={snapshot.speed}
              onChange={(e) => void api.playerControl({ action: "set_speed", speed: Number(e.target.value) })}
              className="rounded-lg border border-white/15 bg-[#16162a] px-2 py-1 text-xs text-white outline-none"
              aria-label="Playback Speed"
            >
              {[0.5, 0.75, 1, 1.25, 1.5, 2].map((sp) => (
                <option key={sp} value={sp} className="bg-[#121222]">
                  {sp}x
                </option>
              ))}
            </select>

            <select
              value={snapshot.aspect_mode}
              onChange={(e) => void api.playerControl({ action: "set_aspect_mode", mode: e.target.value })}
              className="rounded-lg border border-white/15 bg-[#16162a] px-2 py-1 text-xs text-white outline-none"
              aria-label="Aspect Ratio"
            >
              <option value="fit" className="bg-[#121222]">Fit</option>
              <option value="fill" className="bg-[#121222]">Fill</option>
              <option value="stretch" className="bg-[#121222]">Stretch</option>
            </select>

            <button
              type="button"
              onClick={() => setDrawer((d) => (d === "subtitles" ? "none" : "subtitles"))}
              className={`rounded-lg p-2 ${drawer === "subtitles" ? "bg-sky-600 text-white" : "bg-white/10 text-slate-200 hover:bg-white/20"}`}
              title={`${t(lang, "player.subtitles")} (S)`}
            >
              <Captions className="h-4 w-4" />
            </button>
            <button
              type="button"
              onClick={() => setDrawer((d) => (d === "substyle" ? "none" : "substyle"))}
              className={`rounded-lg p-2 ${drawer === "substyle" ? "bg-violet-600 text-white" : "bg-white/10 text-slate-200 hover:bg-white/20"}`}
              title="Subtitle Styling & Sync"
            >
              <Sliders className="h-4 w-4" />
            </button>
            <button
              type="button"
              onClick={() => setDrawer((d) => (d === "learning" ? "none" : "learning"))}
              className={`rounded-lg p-2 ${drawer === "learning" ? "bg-sky-600 text-white" : "bg-white/10 text-slate-200 hover:bg-white/20"}`}
              title="Language Learning Mode"
            >
              <BookOpen className="h-4 w-4" />
            </button>
            <button
              type="button"
              onClick={() => void toggleFullscreen()}
              className="rounded-lg bg-white/10 p-2 text-slate-200 hover:bg-white/20"
              title="Fullscreen (F)"
            >
              {fullscreen ? <Minimize2 className="h-4 w-4" /> : <Maximize2 className="h-4 w-4" />}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
