import { useEffect, useState } from "react";
import { Activity, Database, Download, RefreshCw, Shield, Upload } from "lucide-react";
import { api } from "../api";
import { t } from "../i18n";
import { CreatorSignature } from "../components/CreatorSignature";
import type {
  AppSettings,
  HwdecMode,
  LanguageFallbackPolicy,
  PlayerDiagnostics,
  PreferredSourcePolicy,
  PrivacyStats,
  ProviderHealth,
  ProviderPerfSnapshot,
  SkipActionMode,
  SourceBehavior,
} from "../types";

interface SettingsPageProps {
  settings: AppSettings;
  onSave: (next: AppSettings) => Promise<void>;
}

export function SettingsPage({ settings, onSave }: SettingsPageProps) {
  const lang = settings.languages.ui_language;
  const [draft, setDraft] = useState<AppSettings>(settings);
  const [stats, setStats] = useState<PrivacyStats | null>(null);
  const [diag, setDiag] = useState<PlayerDiagnostics | null>(null);
  const [health, setHealth] = useState<ProviderHealth[]>([]);
  const [perfStats, setPerfStats] = useState<ProviderPerfSnapshot[]>([]);
  const [checkingHealth, setCheckingHealth] = useState(false);

  const [jfUrl, setJfUrl] = useState(settings.jellyfin_server_url ?? "");
  const [jfUser, setJfUser] = useState(settings.jellyfin_username ?? "");
  const [jfPass, setJfPass] = useState("");
  const [statusMsg, setStatusMsg] = useState<string | null>(null);

  useEffect(() => {
    setDraft(settings);
    void Promise.all([
      api.getPrivacyStats().then(setStats).catch(() => null),
      api.playerDiagnostics().then(setDiag).catch(() => null),
      api.getProviderStats().then(setPerfStats).catch(() => []),
    ]);
  }, [settings]);

  const commit = async (next: AppSettings) => {
    setDraft(next);
    await onSave(next);
    setStats(await api.getPrivacyStats().catch(() => null));
  };

  const runHealthCheck = async () => {
    setCheckingHealth(true);
    try {
      setHealth(await api.healthCheckProviders());
    } finally {
      setCheckingHealth(false);
    }
  };

  const handleExportBackup = async () => {
    const data = await api.exportBackup();
    const blob = new Blob([JSON.stringify(data, null, 2)], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `astroAnime-backup-${new Date().toISOString().slice(0, 10)}.json`;
    a.click();
    URL.revokeObjectURL(url);
    setStatusMsg("Backup JSON exported locally.");
  };

  const handleExportSync = async () => {
    const data = await api.exportSyncPayload();
    const blob = new Blob([JSON.stringify(data, null, 2)], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `astroAnime-sync-${new Date().toISOString().slice(0, 10)}.json`;
    a.click();
    URL.revokeObjectURL(url);
    setStatusMsg("LAN Sync payload exported.");
  };

  const handleImportJson = async (e: React.ChangeEvent<HTMLInputElement>, mode: "backup" | "sync") => {
    const file = e.target.files?.[0];
    if (!file) return;
    try {
      const parsed = JSON.parse(await file.text());
      if (mode === "backup") {
        await api.importBackup(parsed);
        const reloaded = await api.getSettings();
        await onSave(reloaded);
        setStatusMsg("Backup restored successfully.");
      } else {
        const applied = await api.mergeSyncPayload(parsed);
        setStatusMsg(`Merged ${applied} newer watch-progress entries.`);
      }
    } catch (err) {
      setStatusMsg(`Import failed: ${String(err)}`);
    }
  };

  return (
    <div className="space-y-6 pb-16">
      <div className="flex items-center justify-between">
        <h1 className="text-2xl font-bold text-white">{t(lang, "settings.title")}</h1>
        {statusMsg && <span className="rounded-lg bg-sky-500/20 px-3 py-1 text-xs text-sky-200">{statusMsg}</span>}
      </div>

      {/* Privacy & Network */}
      <section className="glass-panel rounded-2xl p-5 space-y-4">
        <div className="flex items-center gap-2">
          <Shield className="h-5 w-5 text-sky-400" />
          <h2 className="text-base font-semibold text-white">{t(lang, "settings.privacy")}</h2>
        </div>

        <label className="flex items-center justify-between gap-4 rounded-xl border border-sky-500/25 bg-sky-500/10 p-4">
          <div>
            <p className="text-sm font-semibold text-white">{t(lang, "settings.offlineMode")}</p>
            <p className="text-xs text-slate-300">{t(lang, "settings.offlineDesc")}</p>
          </div>
          <input
            type="checkbox"
            checked={draft.privacy.offline_mode}
            onChange={(e) =>
              void commit({
                ...draft,
                privacy: { ...draft.privacy, offline_mode: e.target.checked },
              })
            }
            className="h-5 w-5 accent-sky-400"
          />
        </label>

        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 text-xs">
          {(
            [
              ["allow_metadata", "Online Metadata (AniList)"],
              ["allow_streaming", "Online Streaming Providers"],
              ["allow_skip_times", "Intro/Outro Timings (AniSkip)"],
              ["allow_remote_artwork", "Remote Poster & Banner Artwork"],
              ["allow_downloads", "Authorized Episode Downloads"],
            ] as const
          ).map(([key, label]) => (
            <label key={key} className="flex items-center justify-between rounded-xl bg-[#0b0b15] px-3.5 py-2.5">
              <span className="text-slate-200">{label}</span>
              <input
                type="checkbox"
                checked={draft.privacy[key]}
                onChange={(e) =>
                  void commit({
                    ...draft,
                    privacy: { ...draft.privacy, [key]: e.target.checked },
                  })
                }
                className="accent-violet-500"
              />
            </label>
          ))}
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl bg-[#0b0b15] px-4 py-3 text-xs text-slate-400">
          <span>
            Zero telemetry · Zero analytics · Blocked requests this session:{" "}
            <strong className="text-sky-300">{stats?.blocked_requests ?? 0}</strong>
          </span>
          <span className="font-mono text-[11px]">{stats?.db_path ?? ""}</span>
        </div>

        <div className="flex flex-wrap gap-2 text-xs">
          <button
            type="button"
            onClick={async () => {
              await api.clearSearchHistory();
              setStatusMsg("Search history cleared.");
            }}
            className="rounded-lg bg-white/5 px-3 py-1.5 hover:bg-white/10"
          >
            {t(lang, "settings.clearSearch")}
          </button>
          <button
            type="button"
            onClick={async () => {
              if (!window.confirm("Clear all watch history?")) return;
              await api.clearHistory();
              setStatusMsg("Watch history cleared.");
            }}
            className="rounded-lg bg-white/5 px-3 py-1.5 hover:bg-white/10"
          >
            {t(lang, "settings.clearHistory")}
          </button>
          <button
            type="button"
            onClick={async () => {
              await api.clearCache();
              setStatusMsg("Metadata cache cleared.");
            }}
            className="rounded-lg bg-white/5 px-3 py-1.5 hover:bg-white/10"
          >
            {t(lang, "settings.clearCache")}
          </button>
          <button
            type="button"
            onClick={async () => {
              if (!window.confirm("Delete ALL local library entries, history, settings, and credentials?")) return;
              await api.wipeAllData();
              const def = await api.resetSettings();
              await onSave(def);
              setStatusMsg("All local application data cleared.");
            }}
            className="rounded-lg bg-rose-500/20 px-3 py-1.5 text-rose-200 hover:bg-rose-500/35"
          >
            {t(lang, "settings.wipeAll")}
          </button>
        </div>
      </section>

      {/* Languages & Multilingual Preferences */}
      <section className="glass-panel rounded-2xl p-5 space-y-4">
        <h2 className="text-base font-semibold text-white">{t(lang, "settings.languages")}</h2>
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 text-xs">
          <label className="space-y-1">
            <span className="text-slate-400">Interface Language</span>
            <select
              value={draft.languages.ui_language}
              onChange={(e) =>
                void commit({
                  ...draft,
                  languages: { ...draft.languages, ui_language: e.target.value },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="en">English</option>
              <option value="ru">Русский</option>
            </select>
          </label>
          <label className="space-y-1">
            <span className="text-slate-400">Primary Audio</span>
            <select
              value={draft.languages.primary_audio}
              onChange={(e) =>
                void commit({
                  ...draft,
                  languages: { ...draft.languages, primary_audio: e.target.value },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="ja">Japanese (Original / SUB)</option>
              <option value="en">English (ENG DUB)</option>
              <option value="ru">Russian (RU DUB)</option>
              <option value="ask">Ask Every Time</option>
            </select>
          </label>
          <label className="space-y-1">
            <span className="text-slate-400">Primary Subtitles</span>
            <select
              value={draft.languages.primary_subtitle}
              onChange={(e) =>
                void commit({
                  ...draft,
                  languages: { ...draft.languages, primary_subtitle: e.target.value },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="en">English</option>
              <option value="ru">Russian</option>
              <option value="ja">Japanese</option>
              <option value="auto">Automatic</option>
              <option value="no">Disabled</option>
            </select>
          </label>
          <label className="space-y-1">
            <span className="text-slate-400">Preferred Video Quality</span>
            <select
              value={draft.languages.preferred_quality}
              onChange={(e) =>
                void commit({
                  ...draft,
                  languages: { ...draft.languages, preferred_quality: e.target.value },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="auto">Auto</option>
              <option value="highest">Highest Available</option>
              <option value="1080p">1080p</option>
              <option value="720p">720p</option>
              <option value="480p">480p</option>
              <option value="360p">360p</option>
              <option value="data_saver">Data Saver (Lowest)</option>
            </select>
          </label>
          <label className="space-y-1">
            <span className="text-slate-400">Video Decoding (libmpv)</span>
            <select
              value={draft.hwdec}
              onChange={(e) => void commit({ ...draft, hwdec: e.target.value as HwdecMode })}
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="auto_safe">Auto Safe (Mesa/Nouveau Aware)</option>
              <option value="software">Software Decoding</option>
              <option value="vaapi_copy">VAAPI Copy (H.264/HEVC)</option>
            </select>
          </label>
          <label className="flex items-center justify-between rounded-xl bg-[#0b0b15] px-3.5 py-2.5 self-end">
            <span className="text-slate-200">Reduced Motion</span>
            <input
              type="checkbox"
              checked={draft.reduced_motion}
              onChange={(e) => void commit({ ...draft, reduced_motion: e.target.checked })}
              className="accent-violet-500"
            />
          </label>
        </div>
        {diag && (
          <p className="text-[11px] font-mono text-slate-400">
            libmpv API {diag.libmpv_api} · hwdec={diag.hwdec_active} · GL: {diag.gl_renderer ?? "pending"}
          </p>
        )}
      </section>

      {/* Streaming & Playback Preferences (Phase A2 Feature Parity with Android v0.1.3) */}
      <section className="glass-panel rounded-2xl p-5 space-y-4">
        <div className="flex items-center justify-between">
          <h2 className="text-base font-semibold text-white">{t(lang, "settings.streaming")}</h2>
          {perfStats.length > 0 && (
            <button
              type="button"
              onClick={async () => {
                await api.resetProviderStats();
                setPerfStats([]);
                setStatusMsg("Local provider latency stats & caches reset.");
              }}
              className="rounded-lg bg-white/5 px-2.5 py-1 text-[11px] text-slate-300 hover:bg-white/10"
            >
              Reset Source Stats
            </button>
          )}
        </div>

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 text-xs">
          <label className="space-y-1">
            <span className="text-slate-400">Preferred Streaming Source</span>
            <select
              value={
                draft.streaming.preferred_source_policy === "specific" && draft.streaming.preferred_provider_id
                  ? `specific:${draft.streaming.preferred_provider_id}`
                  : draft.streaming.preferred_source_policy
              }
              onChange={(e) => {
                const v = e.target.value;
                if (v.startsWith("specific:")) {
                  const pid = v.slice("specific:".length);
                  void commit({
                    ...draft,
                    streaming: {
                      ...draft.streaming,
                      preferred_source_policy: "specific",
                      preferred_provider_id: pid,
                    },
                  });
                } else {
                  void commit({
                    ...draft,
                    streaming: {
                      ...draft.streaming,
                      preferred_source_policy: v as PreferredSourcePolicy,
                      preferred_provider_id: null,
                    },
                  });
                }
              }}
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="auto">Automatic</option>
              <option value="fastest">Fastest Compatible</option>
              <option value="most_reliable">Most Reliable Compatible</option>
              <option value="specific:anizone">Provider: AniZone (SUB & ENG DUB)</option>
              <option value="specific:zoko">Provider: Zoko (MAL SUB & ENG DUB)</option>
              <option value="specific:aniliberty">Provider: AniLiberty (RU DUB)</option>
              <option value="specific:animevost">Provider: AnimeVost (RU DUB MP4)</option>
              <option value="specific:jellyfin">Provider: Jellyfin (Self-Hosted)</option>
            </select>
          </label>

          <label className="space-y-1">
            <span className="text-slate-400">Source Behavior</span>
            <select
              value={draft.streaming.source_behavior}
              onChange={(e) =>
                void commit({
                  ...draft,
                  streaming: { ...draft.streaming, source_behavior: e.target.value as SourceBehavior },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="prefer_with_fallback">Prefer Selected, Allow Fallback</option>
              <option value="strict_only">Selected Source Only (Strict Lock)</option>
              <option value="auto_best">Automatic Best Source</option>
              <option value="ask_before_switch">Ask Before Switching</option>
            </select>
          </label>

          <label className="space-y-1">
            <span className="text-slate-400">Language Fallback Policy</span>
            <select
              value={draft.streaming.language_fallback_policy}
              onChange={(e) =>
                void commit({
                  ...draft,
                  streaming: {
                    ...draft.streaming,
                    language_fallback_policy: e.target.value as LanguageFallbackPolicy,
                  },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="never_change">Never Change Language Automatically</option>
              <option value="ask_before_changing">Ask Before Changing Language</option>
              <option value="use_secondary_language">Use Configured Secondary Language</option>
            </select>
          </label>

          <label className="space-y-1">
            <span className="text-slate-400">Preferred RU Dubbing Studio</span>
            <select
              value={draft.streaming.preferred_dub_studio ?? "any"}
              onChange={(e) =>
                void commit({
                  ...draft,
                  streaming: {
                    ...draft.streaming,
                    preferred_dub_studio: e.target.value === "any" ? null : e.target.value,
                  },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="any">Any Available Studio</option>
              <option value="AniLiberty">AniLiberty</option>
              <option value="AnimeVost">AnimeVost</option>
            </select>
          </label>

          <label className="space-y-1">
            <span className="text-slate-400">Skip Opening (OP)</span>
            <select
              value={draft.streaming.skip_opening_mode}
              onChange={(e) =>
                void commit({
                  ...draft,
                  auto_skip_intro: e.target.value === "auto_skip",
                  streaming: { ...draft.streaming, skip_opening_mode: e.target.value as SkipActionMode },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="disabled">Disabled</option>
              <option value="show_button">Show Skip Intro Button</option>
              <option value="auto_skip">Automatically Skip</option>
            </select>
          </label>

          <label className="space-y-1">
            <span className="text-slate-400">Skip Ending (ED)</span>
            <select
              value={draft.streaming.skip_ending_mode}
              onChange={(e) =>
                void commit({
                  ...draft,
                  streaming: { ...draft.streaming, skip_ending_mode: e.target.value as SkipActionMode },
                })
              }
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] px-3 py-2 text-white"
            >
              <option value="disabled">Disabled</option>
              <option value="show_button">Show Skip Outro Button</option>
              <option value="auto_skip">Automatically Skip</option>
            </select>
          </label>

          <label className="space-y-1">
            <span className="text-slate-400">
              Skip Countdown ({draft.streaming.skip_auto_countdown_seconds}s)
            </span>
            <input
              type="range"
              min={1}
              max={10}
              value={draft.streaming.skip_auto_countdown_seconds}
              onChange={(e) =>
                void commit({
                  ...draft,
                  streaming: { ...draft.streaming, skip_auto_countdown_seconds: Number(e.target.value) },
                })
              }
              className="mt-2 w-full accent-violet-500"
            />
          </label>

          <label className="space-y-1">
            <span className="text-slate-400">
              Next Ep Countdown ({draft.autoplay_countdown_secs}s)
            </span>
            <input
              type="range"
              min={3}
              max={15}
              value={draft.autoplay_countdown_secs}
              onChange={(e) =>
                void commit({ ...draft, autoplay_countdown_secs: Number(e.target.value) })
              }
              className="mt-2 w-full accent-sky-400"
            />
          </label>
        </div>

        <div className="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-3 text-xs">
          {(
            [
              ["autoplay_next", "Autoplay Next Episode"],
              ["preload_next_episode", "Preload Next Episode Near End"],
              ["quick_play_enabled", "Enable One-Click Quick Play"],
              ["remember_per_anime", "Remember Preferences Per Anime"],
              ["remember_playback_position", "Remember Playback Position"],
              ["remember_playback_speed", "Remember Playback Speed"],
            ] as const
          ).map(([key, label]) => {
            const checked =
              key === "autoplay_next"
                ? draft.autoplay_next
                : draft.streaming[key as keyof typeof draft.streaming];
            return (
              <label key={key} className="flex items-center justify-between rounded-xl bg-[#0b0b15] px-3.5 py-2.5">
                <span className="text-slate-200">{label}</span>
                <input
                  type="checkbox"
                  checked={Boolean(checked)}
                  onChange={(e) => {
                    if (key === "autoplay_next") {
                      void commit({ ...draft, autoplay_next: e.target.checked });
                    } else {
                      void commit({
                        ...draft,
                        streaming: { ...draft.streaming, [key]: e.target.checked },
                      });
                    }
                  }}
                  className="accent-violet-500"
                />
              </label>
            );
          })}
        </div>

        {/* Language-Specific Source Preferences (ja / en / ru) */}
        <div className="rounded-xl border border-white/10 bg-[#0b0b15] p-4 space-y-3 text-xs">
          <p className="font-semibold text-violet-300 uppercase tracking-wider text-[11px]">
            Language-Specific Source Overrides
          </p>
          <div className="grid grid-cols-1 gap-3 lg:grid-cols-3">
            {(
              [
                ["ja", "Japanese Original (SUB)", ["", "anizone", "zoko", "jellyfin"]],
                ["en", "English Dub (ENG DUB)", ["", "anizone", "zoko", "jellyfin"]],
                ["ru", "Russian Dub (RU DUB)", ["", "aniliberty", "animevost", "jellyfin"]],
              ] as const
            ).map(([code, title, choices]) => {
              const cur = draft.streaming.language_overrides[code] ?? {
                preferred_provider_id: null,
                source_behavior: "prefer_with_fallback" as SourceBehavior,
                preferred_subtitle: null,
                preferred_dub_studio: null,
              };
              const updateOverride = (patch: Partial<typeof cur>) => {
                const nextMap = { ...draft.streaming.language_overrides, [code]: { ...cur, ...patch } };
                void commit({
                  ...draft,
                  streaming: { ...draft.streaming, language_overrides: nextMap },
                });
              };
              return (
                <div key={code} className="space-y-2 rounded-xl border border-white/5 bg-[#121222] p-3">
                  <p className="font-semibold text-white">{title}</p>
                  <select
                    value={cur.preferred_provider_id ?? ""}
                    onChange={(e) => updateOverride({ preferred_provider_id: e.target.value || null })}
                    className="w-full rounded-lg border border-white/10 bg-[#0b0b15] px-2.5 py-1.5 text-white"
                  >
                    {choices.map((c) => (
                      <option key={c} value={c}>
                        {c ? c : "Use Global Provider"}
                      </option>
                    ))}
                  </select>
                  <select
                    value={cur.source_behavior}
                    onChange={(e) => updateOverride({ source_behavior: e.target.value as SourceBehavior })}
                    className="w-full rounded-lg border border-white/10 bg-[#0b0b15] px-2.5 py-1.5 text-white"
                  >
                    <option value="prefer_with_fallback">Prefer + Fallback</option>
                    <option value="strict_only">Strict Lock Only</option>
                    <option value="auto_best">Auto Best</option>
                  </select>
                  <select
                    value={cur.preferred_subtitle ?? ""}
                    onChange={(e) => updateOverride({ preferred_subtitle: e.target.value || null })}
                    className="w-full rounded-lg border border-white/10 bg-[#0b0b15] px-2.5 py-1.5 text-white"
                  >
                    <option value="">Subtitles: Use Global</option>
                    <option value="en">Subtitles: English</option>
                    <option value="ru">Subtitles: Russian</option>
                    <option value="ja">Subtitles: Japanese</option>
                    <option value="no">Subtitles: Disabled</option>
                  </select>
                </div>
              );
            })}
          </div>
        </div>

        {/* Saved Per-Anime Overrides */}
        {Object.keys(draft.per_anime_prefs).length > 0 && (
          <div className="rounded-xl border border-white/10 bg-[#0b0b15] p-3 text-xs space-y-2">
            <p className="font-semibold text-sky-300 uppercase tracking-wider text-[11px]">
              Saved Per-Anime Overrides ({Object.keys(draft.per_anime_prefs).length})
            </p>
            <div className="flex flex-wrap gap-2">
              {Object.entries(draft.per_anime_prefs).map(([mk, pref]) => (
                <div key={mk} className="flex items-center gap-2 rounded-lg bg-[#121222] px-2.5 py-1">
                  <span className="text-slate-300">
                    {mk} ({pref.preferred_audio_mode ?? "auto"}
                    {pref.preferred_provider_id ? ` · ${pref.preferred_provider_id}` : ""})
                  </span>
                  <button
                    type="button"
                    onClick={() => {
                      const next = { ...draft.per_anime_prefs };
                      delete next[mk];
                      void commit({ ...draft, per_anime_prefs: next });
                    }}
                    className="text-rose-300 hover:underline"
                  >
                    Clear
                  </button>
                </div>
              ))}
            </div>
          </div>
        )}

        {/* Local Provider Performance Stats */}
        {perfStats.length > 0 && (
          <div className="flex flex-wrap gap-2 text-[11px] font-mono text-slate-400">
            {perfStats.map((ps) => (
              <span key={ps.provider_id} className="rounded-lg bg-[#0b0b15] px-2.5 py-1">
                {ps.provider_id}: ~{ps.median_latency_ms}ms ({ps.success_count} ok / {ps.failure_count + ps.timeout_count} err)
              </span>
            ))}
          </div>
        )}
      </section>

      {/* Providers & Self-Hosted Jellyfin */}
      <section className="glass-panel rounded-2xl p-5 space-y-4">
        <div className="flex items-center justify-between">
          <h2 className="text-base font-semibold text-white">{t(lang, "settings.providers")}</h2>
          <button
            type="button"
            onClick={() => void runHealthCheck()}
            className="inline-flex items-center gap-1.5 rounded-xl bg-violet-600/25 px-3 py-1.5 text-xs font-medium text-violet-200 hover:bg-violet-600/45"
          >
            <Activity className={`h-3.5 w-3.5 ${checkingHealth ? "animate-spin" : ""}`} />
            {t(lang, "settings.healthCheck")}
          </button>
        </div>

        <div className="grid grid-cols-1 gap-2 sm:grid-cols-2 text-xs">
          {[
            ["anizone", "AniZone (SUB Japanese, ENG DUB & EN/RU Subtitles)"],
            ["zoko", "Zoko (Universal MAL SUB & ENG DUB — Naruto, One Piece, etc.)"],
            ["aniliberty", "AniLiberty (Official API v1 — RU DUB HLS)"],
            ["animevost", "AnimeVost (API v1 — RU DUB MP4 Archive, 3,600+ Titles)"],
            ["jellyfin", "Jellyfin (Self-Hosted Multi-Audio / Sub)"],
            ["direct_url", "Direct Authorized Stream URLs"],
          ].map(([pid, label]) => (
            <label key={pid} className="flex items-center justify-between rounded-xl bg-[#0b0b15] px-3.5 py-2.5">
              <span>{label}</span>
              <input
                type="checkbox"
                checked={draft.privacy.enabled_providers[pid] ?? false}
                onChange={(e) =>
                  void commit({
                    ...draft,
                    privacy: {
                      ...draft.privacy,
                      enabled_providers: { ...draft.privacy.enabled_providers, [pid]: e.target.checked },
                    },
                  })
                }
                className="accent-violet-500"
              />
            </label>
          ))}
        </div>

        {health.length > 0 && (
          <div className="space-y-1.5 text-xs">
            {health.map((h) => (
              <div key={h.provider_id} className="flex items-center justify-between rounded-lg bg-[#0b0b15] px-3 py-2">
                <span className="font-medium text-white">{h.name}</span>
                <span className={h.reachable ? "text-emerald-400" : "text-slate-400"}>
                  {h.reachable ? `Online (${h.latency_ms ?? 0}ms)` : h.note}
                </span>
              </div>
            ))}
          </div>
        )}

        {/* Jellyfin Self-Hosted Sign-in (stores token in Linux Secret Service) */}
        <div className="rounded-xl border border-white/10 bg-[#0b0b15] p-4 space-y-3">
          <div className="flex items-center justify-between">
            <h3 className="text-xs font-semibold uppercase tracking-wider text-violet-300">
              Self-Hosted Jellyfin Server (Linux Secret Service Keyring)
            </h3>
            {stats?.jellyfin_connected && (
              <button
                type="button"
                onClick={async () => {
                  await api.jellyfinLogout();
                  setStats(await api.getPrivacyStats());
                  setStatusMsg("Disconnected Jellyfin and removed credential from Secret Service.");
                }}
                className="text-xs text-rose-300 hover:underline"
              >
                Disconnect
              </button>
            )}
          </div>
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-4 text-xs">
            <input
              type="url"
              value={jfUrl}
              onChange={(e) => setJfUrl(e.target.value)}
              placeholder="http://192.168.1.10:8096"
              className="rounded-lg border border-white/10 bg-[#121222] px-3 py-2 text-white"
            />
            <input
              type="text"
              value={jfUser}
              onChange={(e) => setJfUser(e.target.value)}
              placeholder="Username"
              className="rounded-lg border border-white/10 bg-[#121222] px-3 py-2 text-white"
            />
            <input
              type="password"
              value={jfPass}
              onChange={(e) => setJfPass(e.target.value)}
              placeholder="Password"
              className="rounded-lg border border-white/10 bg-[#121222] px-3 py-2 text-white"
            />
            <button
              type="button"
              onClick={async () => {
                try {
                  await api.jellyfinLogin(jfUrl, jfUser, jfPass);
                  setJfPass("");
                  setStats(await api.getPrivacyStats());
                  setStatusMsg("Connected to Jellyfin (token stored securely in Secret Service).");
                } catch (e) {
                  setStatusMsg(`Jellyfin error: ${String(e)}`);
                }
              }}
              className="rounded-lg bg-violet-600 px-3 py-2 font-semibold text-white hover:bg-violet-500"
            >
              Connect
            </button>
          </div>
        </div>
      </section>

      {/* Backup, Restore & LAN Sync */}
      <section className="glass-panel rounded-2xl p-5 space-y-3">
        <div className="flex items-center gap-2">
          <Database className="h-5 w-5 text-violet-400" />
          <h2 className="text-base font-semibold text-white">{t(lang, "settings.backup")}</h2>
        </div>
        <div className="flex flex-wrap gap-2 text-xs">
          <button
            type="button"
            onClick={() => void handleExportBackup()}
            className="inline-flex items-center gap-1.5 rounded-xl bg-violet-600 px-3.5 py-2 font-semibold text-white hover:bg-violet-500"
          >
            <Download className="h-4 w-4" /> Export Library Backup JSON
          </button>
          <label className="inline-flex cursor-pointer items-center gap-1.5 rounded-xl border border-white/15 bg-white/5 px-3.5 py-2 hover:bg-white/10">
            <Upload className="h-4 w-4" /> Import Backup JSON
            <input type="file" accept=".json" className="hidden" onChange={(e) => void handleImportJson(e, "backup")} />
          </label>
          <button
            type="button"
            onClick={() => void handleExportSync()}
            className="inline-flex items-center gap-1.5 rounded-xl border border-sky-400/35 bg-sky-500/15 px-3.5 py-2 text-sky-200 hover:bg-sky-500/25"
          >
            <RefreshCw className="h-4 w-4" /> Export LAN Sync Payload
          </button>
          <label className="inline-flex cursor-pointer items-center gap-1.5 rounded-xl border border-sky-400/35 bg-sky-500/10 px-3.5 py-2 text-sky-200 hover:bg-sky-500/20">
            <Upload className="h-4 w-4" /> Merge LAN Sync Payload
            <input type="file" accept=".json" className="hidden" onChange={(e) => void handleImportJson(e, "sync")} />
          </label>
          <button
            type="button"
            onClick={async () => {
              if (!window.confirm("Reset all settings to defaults?")) return;
              const def = await api.resetSettings();
              await onSave(def);
              setStatusMsg("Settings reset to defaults.");
            }}
            className="ml-auto rounded-xl bg-white/5 px-3.5 py-2 text-slate-300 hover:bg-white/10"
          >
            {t(lang, "settings.resetDefaults")}
          </button>
        </div>
      </section>

      <footer className="flex justify-center pt-4">
        <CreatorSignature />
      </footer>
    </div>
  );
}
