import { useEffect, useMemo, useState } from "react";
import { ArrowLeft, BookmarkPlus, Download, Heart, Lock, Play, RefreshCw } from "lucide-react";
import { api } from "../api";
import { episodeLabel, localizedAnimeTitle, localizedEpisodeTitle, t } from "../i18n";
import type {
  AnimeDetail,
  AppSettings,
  AudioMode,
  LibraryStatus,
  PlaybackLoadRequest,
  ProviderEpisode,
  ResolvedServer,
} from "../types";

interface AnimeDetailPageProps {
  anilistId: number;
  settings: AppSettings;
  onBack: () => void;
  onSelectAnime: (id: number) => void;
  onPlay: (req: PlaybackLoadRequest) => void;
}

export function AnimeDetailPage({ anilistId, settings, onBack, onSelectAnime, onPlay }: AnimeDetailPageProps) {
  const lang = settings.languages.ui_language;
  const offline = settings.privacy.offline_mode;

  const [detail, setDetail] = useState<AnimeDetail | null>(null);
  const [episodes, setEpisodes] = useState<ProviderEpisode[]>([]);
  const [resolving, setResolving] = useState(false);
  const [loadingEpisode, setLoadingEpisode] = useState<number | null>(null);
  const [selectedMode, setSelectedMode] = useState<AudioMode>("sub");
  const [explicitModeChosen, setExplicitModeChosen] = useState(false);
  const [selectedQuality, setSelectedQuality] = useState(settings.languages.preferred_quality);
  const [explicitQualityChosen, setExplicitQualityChosen] = useState(false);
  const [selectedStudio, setSelectedStudio] = useState<string>("");
  const [libStatus, setLibStatus] = useState<LibraryStatus>("watching");
  const [favorite, setFavorite] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [strictError, setStrictError] = useState<{
    episode: ProviderEpisode;
    providerId: string;
    mode: AudioMode;
    reason: "unavailable" | "language_unavailable" | "no_source";
    fallbackServers: ResolvedServer[];
  } | null>(null);

  const mediaKey = `anilist:${anilistId}`;
  const effectiveAudioCanonical = (() => {
    const animePref = settings.streaming.remember_per_anime ? settings.per_anime_prefs[mediaKey] : undefined;
    if (animePref?.preferred_audio_mode) {
      return animePref.preferred_audio_mode === "ru_dub"
        ? "ru"
        : animePref.preferred_audio_mode === "dub"
          ? "en"
          : "ja";
    }
    return settings.languages.primary_audio;
  })();
  const langOverride = settings.streaming.language_overrides[effectiveAudioCanonical];
  const activeAnimePref = settings.streaming.remember_per_anime ? settings.per_anime_prefs[mediaKey] : undefined;
  const lockedProviderId = (() => {
    const prov =
      activeAnimePref?.preferred_provider_id ??
      langOverride?.preferred_provider_id ??
      settings.streaming.preferred_provider_id;
    const beh = activeAnimePref?.preferred_provider_id
      ? (langOverride?.source_behavior ?? settings.streaming.source_behavior)
      : langOverride?.preferred_provider_id
        ? langOverride.source_behavior
        : settings.streaming.source_behavior;
    return beh === "strict_only" && prov && prov !== "auto" ? prov : null;
  })();

  const animeTitles = useMemo(() => {
    if (!detail) return [];
    return [
      detail.summary.title_romaji,
      detail.summary.title_english ?? "",
      detail.summary.title_native ?? "",
      ...detail.summary.synonyms,
    ].filter(Boolean);
  }, [detail]);

  useEffect(() => {
    let active = true;
    const load = async () => {
      try {
        const d = await api.getAnimeDetail(anilistId);
        if (!active) return;
        setDetail(d);
        const existing = await api.listLibrary(null, false).catch(() => []);
        const found = existing.find((e) => e.media_key === `anilist:${anilistId}`);
        if (found) {
          setLibStatus(found.status);
          setFavorite(found.favorite);
        }
        // Automatically resolve available episodes & SUB / ENG DUB / RU DUB modes when online
        if (!settings.privacy.offline_mode && settings.privacy.allow_streaming) {
          setResolving(true);
          const titles = [
            d.summary.title_romaji,
            d.summary.title_english ?? "",
            d.summary.title_native ?? "",
            ...d.summary.synonyms,
          ].filter(Boolean);
          const knownCount =
            d.summary.episodes ??
            (d.summary.next_airing_episode ? Math.max(1, d.summary.next_airing_episode - 1) : null);
          const eps = await api
            .resolveEpisodes(
              d.summary.id,
              d.summary.mal_id,
              titles,
              knownCount,
              d.episode_titles_en,
              lockedProviderId,
            )
            .catch(() => []);
          if (!active) return;
          setEpisodes(eps);
          const modes = new Set<AudioMode>();
          eps.forEach((ep) => ep.available_modes.forEach((m) => modes.add(m)));
          const preferredMode: AudioMode =
            activeAnimePref?.preferred_audio_mode ??
            (settings.languages.primary_audio === "ru"
              ? "ru_dub"
              : settings.languages.primary_audio === "en"
                ? "dub"
                : "sub");
          if (lockedProviderId) {
            setSelectedMode(preferredMode);
          } else {
            const preferredOrder: AudioMode[] =
              preferredMode === "ru_dub"
                ? ["ru_dub", "sub", "dub"]
                : preferredMode === "dub"
                  ? ["dub", "sub", "ru_dub"]
                  : ["sub", "ru_dub", "dub"];
            const picked = preferredOrder.find((m) => modes.has(m)) ?? preferredMode;
            setSelectedMode(picked);
          }
          setExplicitModeChosen(false);
          setResolving(false);
        }
      } catch (e) {
        if (active) setNotice(String(e));
      }
    };
    void load();
    return () => {
      active = false;
    };
  }, [anilistId, settings.privacy.offline_mode, settings.privacy.allow_streaming, settings.languages.primary_audio, lockedProviderId, activeAnimePref?.preferred_audio_mode]);

  const availableModes = useMemo(() => {
    const set = new Set<AudioMode>();
    episodes.forEach((ep) => ep.available_modes.forEach((m) => set.add(m)));
    return set;
  }, [episodes]);

  const availableStudios = useMemo(() => {
    const set = new Set<string>();
    episodes.forEach((ep) => ep.dub_studios.forEach((s) => set.add(s)));
    return Array.from(set);
  }, [episodes]);

  const saveToLibrary = async (nextStatus: LibraryStatus, nextFav: boolean) => {
    if (!detail) return;
    setLibStatus(nextStatus);
    setFavorite(nextFav);
    await api.upsertLibrary({
      media_key: `anilist:${detail.summary.id}`,
      anilist_id: detail.summary.id,
      mal_id: detail.summary.mal_id,
      title: detail.summary.title_english ?? detail.summary.title_romaji,
      title_native: detail.summary.title_native,
      title_english: detail.summary.title_english,
      cover_url: detail.summary.cover_url,
      status: nextStatus,
      favorite: nextFav,
      progress_episodes: 0,
      total_episodes: detail.summary.episodes,
      rating: null,
      notes: "",
      rewatch_count: 0,
      completed_at: nextStatus === "completed" ? new Date().toISOString() : null,
      updated_at: new Date().toISOString(),
    });
    setNotice("Saved to personal library.");
  };

  const playEpisode = async (ep: ProviderEpisode, explicitProviderId?: string | null) => {
    if (!detail) return;
    setNotice(null);
    setStrictError(null);
    setLoadingEpisode(ep.episode_number);
    try {
      const result = await api.resolveEpisodeWithPrefs({
        mediaKey,
        anilistId: detail.summary.id,
        malId: detail.summary.mal_id,
        titles: animeTitles,
        episodeNumber: ep.episode_number,
        explicitAudioMode: explicitModeChosen ? selectedMode : null,
        explicitProviderId: explicitProviderId ?? null,
        explicitQuality: explicitQualityChosen ? selectedQuality : null,
        explicitStudio: selectedStudio || null,
      });

      if (result.outcome.status !== "selected") {
        const altMode = result.prefs.audio_mode;
        const altServers =
          explicitProviderId === undefined
            ? await api
                .resolveEpisodeServers(
                  detail.summary.id,
                  detail.summary.mal_id,
                  animeTitles,
                  ep.episode_number,
                  altMode,
                  selectedStudio || null,
                  null,
                )
                .catch(() => [])
            : [];
        if (result.outcome.status === "unavailable_from_preferred_source") {
          setStrictError({
            episode: ep,
            providerId: result.outcome.provider_id,
            mode: result.outcome.mode,
            reason: "unavailable",
            fallbackServers: altServers,
          });
        } else if (result.outcome.status === "language_unavailable_from_preferred_source") {
          setStrictError({
            episode: ep,
            providerId: result.outcome.provider_id,
            mode: result.outcome.mode,
            reason: "language_unavailable",
            fallbackServers: altServers,
          });
        } else {
          setNotice(`No compatible source found for Episode ${ep.episode_number} (${altMode.toUpperCase()}).`);
        }
        return;
      }

      const chosen = result.outcome.server;
      const stream = result.outcome.stream;

      let skips = chosen.skip_intervals;
      const skipOp = result.prefs.skip_opening_mode;
      const skipEd = result.prefs.skip_ending_mode;
      if (
        skips.length === 0 &&
        detail.summary.mal_id &&
        (skipOp !== "disabled" || skipEd !== "disabled")
      ) {
        skips = await api
          .getSkipTimes(detail.summary.mal_id, Math.round(ep.episode_number), ep.duration_seconds ?? 1440, mediaKey)
          .catch(() => []);
      }

      const animeRuTitle = episodes.find((e) => e.anime_title_ru)?.anime_title_ru ?? null;
      const displayAnimeTitle = localizedAnimeTitle(detail.summary, lang, animeRuTitle);
      const displayEpTitle = localizedEpisodeTitle(ep, lang);

      onPlay({
        media_key: mediaKey,
        title: displayAnimeTitle,
        cover_url: detail.summary.cover_url,
        episode_number: ep.episode_number,
        episode_title: displayEpTitle,
        source_kind: chosen.provider_id,
        target: stream.url,
        external_audio_url: stream.audio_url ?? null,
        headers: stream.headers,
        external_subtitles: chosen.subtitles,
        skip_intervals: skips,
        start_seconds: null,
        preferred_audio: chosen.audio_language,
        preferred_subtitle: result.prefs.preferred_subtitle,
        preserve_speed: settings.streaming.remember_playback_speed ? settings.playback_speed : 1.0,
        available_streams: chosen.streams,
        current_quality: stream.quality,
        episode_context: {
          anilistId: detail.summary.id,
          malId: detail.summary.mal_id,
          titles: animeTitles,
          animeTitleRu: animeRuTitle,
          episodes,
          currentEpisodeNumber: ep.episode_number,
          currentMode: chosen.audio_mode,
          currentStudio: chosen.dub_studio ?? (selectedStudio || null),
          availableServers: result.servers,
          effectivePrefs: result.prefs,
        },
      });
    } catch (e) {
      setNotice(`Episode ${ep.episode_number} (${selectedMode.replace("_", " ").toUpperCase()}) unavailable: ${String(e)}`);
    } finally {
      setLoadingEpisode(null);
    }
  };

  const downloadEpisode = async (ep: ProviderEpisode) => {
    if (!detail) return;
    const chosen = ep.servers.find((s) => s.audio_mode === selectedMode && s.downloadable);
    if (!chosen || chosen.streams.length === 0) return;
    const stream = chosen.streams[0];
    try {
      await api.startDownload({
        mediaKey: `anilist:${detail.summary.id}`,
        title: detail.summary.title_english ?? detail.summary.title_romaji,
        episodeNumber: ep.episode_number,
        providerId: chosen.provider_id,
        sourceUrl: stream.url,
        quality: stream.quality,
        audioLanguage: chosen.audio_language,
      });
      setNotice(`Downloaded Episode ${ep.episode_number} for offline playback.`);
    } catch (e) {
      setNotice(String(e));
    }
  };

  if (!detail) {
    return (
      <div className="space-y-4">
        <button type="button" onClick={onBack} className="inline-flex items-center gap-2 text-sm text-slate-300">
          <ArrowLeft className="h-4 w-4" /> Back
        </button>
        {notice ? (
          <div className="rounded-xl bg-amber-500/10 p-4 text-sm text-amber-200">{notice}</div>
        ) : (
          <div className="h-64 animate-pulse rounded-2xl bg-white/5" />
        )}
      </div>
    );
  }

  return (
    <div className="space-y-8 pb-14">
      <button
        type="button"
        onClick={onBack}
        className="inline-flex items-center gap-2 rounded-lg bg-white/5 px-3 py-1.5 text-sm text-slate-300 hover:bg-white/10"
      >
        <ArrowLeft className="h-4 w-4" /> Back
      </button>

      {/* Header */}
      <div className="flex flex-col gap-6 rounded-3xl border border-white/10 bg-[#121222] p-6 md:flex-row">
        <div className="w-44 shrink-0 overflow-hidden rounded-2xl bg-slate-900">
          {detail.summary.cover_url && !offline && settings.privacy.allow_remote_artwork ? (
            <img src={detail.summary.cover_url} alt={detail.summary.title_romaji} className="w-full object-cover" />
          ) : (
            <div className="flex aspect-[2/3] items-center justify-center p-3 text-center text-xs text-slate-400">
              {detail.summary.title_romaji}
            </div>
          )}
        </div>
        <div className="flex-1 space-y-3">
          <div className="flex flex-wrap items-center gap-2 text-xs text-sky-300">
            {detail.summary.format && <span className="rounded-md bg-sky-500/15 px-2 py-0.5">{detail.summary.format}</span>}
            {detail.summary.season_year && <span>{detail.summary.season} {detail.summary.season_year}</span>}
            {detail.summary.average_score && <span>★ {detail.summary.average_score}%</span>}
            {detail.from_cache && <span className="rounded-md bg-white/10 px-2 py-0.5 text-slate-300">Cached</span>}
          </div>
          <h1 className="text-2xl font-bold text-white">
            {localizedAnimeTitle(
              detail.summary,
              lang,
              episodes.find((e) => e.anime_title_ru)?.anime_title_ru ?? null,
            )}
          </h1>
          {detail.summary.title_native && (
            <p className="text-sm text-slate-400">
              {detail.summary.title_romaji} · {detail.summary.title_native}
            </p>
          )}
          <div className="flex flex-wrap gap-1.5">
            {detail.summary.genres.map((g) => (
              <span key={g} className="rounded-full bg-white/5 px-2.5 py-0.5 text-xs text-slate-300">
                {g}
              </span>
            ))}
          </div>
          {detail.summary.description && (
            <p className="max-w-3xl text-sm leading-relaxed text-slate-300">{detail.summary.description}</p>
          )}
          {detail.studios.length > 0 && (
            <p className="text-xs text-slate-400">Studios: {detail.studios.join(", ")}</p>
          )}

          <div className="flex flex-wrap items-center gap-2 pt-2">
            <select
              value={libStatus}
              onChange={(e) => void saveToLibrary(e.target.value as LibraryStatus, favorite)}
              className="rounded-xl border border-violet-500/40 bg-violet-600/20 px-3 py-2 text-xs font-medium text-white"
            >
              <option value="watching" className="bg-[#121222]">Watching</option>
              <option value="completed" className="bg-[#121222]">Completed</option>
              <option value="planning" className="bg-[#121222]">Planning</option>
              <option value="on_hold" className="bg-[#121222]">On Hold</option>
              <option value="dropped" className="bg-[#121222]">Dropped</option>
            </select>
            <button
              type="button"
              onClick={() => void saveToLibrary(libStatus, favorite)}
              className="inline-flex items-center gap-1.5 rounded-xl bg-violet-600 px-4 py-2 text-xs font-semibold text-white hover:bg-violet-500"
            >
              <BookmarkPlus className="h-4 w-4" />
              {t(lang, "detail.addToLibrary")}
            </button>
            <button
              type="button"
              onClick={() => void saveToLibrary(libStatus, !favorite)}
              className={`inline-flex items-center gap-1.5 rounded-xl border px-4 py-2 text-xs font-semibold ${
                favorite
                  ? "border-rose-400/50 bg-rose-500/20 text-rose-200"
                  : "border-white/15 bg-white/5 text-slate-200 hover:bg-white/10"
              }`}
            >
              <Heart className={`h-4 w-4 ${favorite ? "fill-rose-500 text-rose-500" : ""}`} />
              {t(lang, "detail.favorite")}
            </button>
          </div>
          {notice && <p className="text-xs text-sky-300">{notice}</p>}
        </div>
      </div>

      {/* Episodes & Multilingual SUB | DUB | RU DUB Selector */}
      <section className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-3">
            <h2 className="text-lg font-semibold text-white">{t(lang, "detail.episodes")}</h2>
            {lockedProviderId && (
              <span className="inline-flex items-center gap-1 rounded-full border border-violet-400/40 bg-violet-500/15 px-2.5 py-0.5 text-[11px] font-medium text-violet-200">
                <Lock className="h-3 w-3" /> Strict Lock: {lockedProviderId}
              </span>
            )}
            {activeAnimePref && (
              <span className="rounded-full border border-sky-400/40 bg-sky-500/15 px-2.5 py-0.5 text-[11px] font-medium text-sky-200">
                Per-Anime Override Active
              </span>
            )}
            {settings.streaming.quick_play_enabled && episodes.length > 0 && (
              <button
                type="button"
                onClick={() => void playEpisode(episodes[0])}
                className="inline-flex items-center gap-1.5 rounded-xl bg-violet-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-violet-500"
              >
                <Play className="h-3.5 w-3.5" /> Quick Play Ep {episodes[0].episode_number}
              </button>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {/* SUB | DUB | RU DUB — allow explicit selection */}
            <div className="inline-flex rounded-xl border border-white/10 bg-[#10101c] p-1 text-xs font-semibold">
              {(
                [
                  ["sub", "SUB"],
                  ["dub", "ENG DUB"],
                  ["ru_dub", "RU DUB"],
                ] as const
              ).map(([mode, label]) => {
                const exists = availableModes.has(mode) || lockedProviderId !== null;
                return (
                  <button
                    key={mode}
                    type="button"
                    disabled={!exists}
                    onClick={() => {
                      setSelectedMode(mode);
                      setExplicitModeChosen(true);
                    }}
                    className={`rounded-lg px-3 py-1.5 transition ${
                      selectedMode === mode && exists
                        ? "bg-violet-600 text-white"
                        : exists
                          ? "text-slate-300 hover:bg-white/10"
                          : "cursor-not-allowed text-slate-600"
                    }`}
                  >
                    {label}
                  </button>
                );
              })}
            </div>

            {availableStudios.length > 0 && selectedMode === "ru_dub" && (
              <select
                value={selectedStudio}
                onChange={(e) => setSelectedStudio(e.target.value)}
                className="rounded-xl border border-white/10 bg-[#10101c] px-3 py-1.5 text-xs text-slate-200"
              >
                <option value="">All RU Studios</option>
                {availableStudios.map((st) => (
                  <option key={st} value={st}>
                    {st}
                  </option>
                ))}
              </select>
            )}

            <select
              value={selectedQuality}
              onChange={(e) => {
                setSelectedQuality(e.target.value);
                setExplicitQualityChosen(true);
              }}
              className="rounded-xl border border-white/10 bg-[#10101c] px-3 py-1.5 text-xs text-slate-200"
            >
              <option value="auto">Auto</option>
              <option value="highest">Highest</option>
              <option value="1080p">1080p</option>
              <option value="720p">720p</option>
              <option value="480p">480p</option>
              <option value="360p">360p</option>
              <option value="data_saver">Data Saver</option>
            </select>
          </div>
        </div>

        {strictError && (
          <div className="rounded-2xl border border-amber-400/40 bg-amber-500/10 p-4 text-xs text-amber-100 space-y-3">
            <p className="font-semibold">
              {strictError.reason === "language_unavailable"
                ? `${strictError.mode.toUpperCase()} is unavailable on your locked source (${strictError.providerId}).`
                : `Episode ${strictError.episode.episode_number} is unavailable from your preferred source (${strictError.providerId}).`}
            </p>
            <div className="flex flex-wrap gap-2">
              <button
                type="button"
                onClick={() => void playEpisode(strictError.episode)}
                className="rounded-lg bg-violet-600 px-3 py-1.5 font-semibold text-white hover:bg-violet-500"
              >
                Retry Locked Source
              </button>
              {strictError.fallbackServers.map((srv) => (
                <button
                  key={`${srv.provider_id}-${srv.server_name}`}
                  type="button"
                  onClick={() => void playEpisode(strictError.episode, srv.provider_id)}
                  className="rounded-lg bg-white/10 px-3 py-1.5 font-medium text-white hover:bg-white/20"
                >
                  Use {srv.provider_name} for This Episode
                </button>
              ))}
              <button
                type="button"
                onClick={() => setStrictError(null)}
                className="rounded-lg bg-white/5 px-3 py-1.5 text-slate-300 hover:bg-white/10"
              >
                Dismiss
              </button>
            </div>
          </div>
        )}

        {resolving ? (
          <div className="flex items-center gap-2 text-sm text-slate-400">
            <RefreshCw className="h-4 w-4 animate-spin" /> Resolving streams from enabled providers...
          </div>
        ) : episodes.length === 0 ? (
          <div className="rounded-2xl border border-white/10 bg-[#12121f] p-5 text-sm text-slate-400">
            {t(lang, "detail.noStreams")}
          </div>
        ) : (
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {episodes.map((ep) => {
              const modeAvailable = ep.available_modes.includes(selectedMode) || lockedProviderId !== null;
              const downloadable = ep.servers.some((s) => s.audio_mode === selectedMode && s.downloadable);
              return (
                <div
                  key={`${ep.provider_id}-${ep.episode_number}`}
                  className="flex items-center justify-between gap-3 rounded-2xl border border-white/10 bg-[#12121f] p-3.5"
                >
                  <div className="min-w-0">
                    <div className="flex items-center gap-2">
                      <span className="text-sm font-semibold text-white">
                        {episodeLabel(ep.episode_number, lang)}
                      </span>
                      {ep.available_modes.map((m) => (
                        <span
                          key={m}
                          className="rounded bg-violet-500/20 px-1.5 py-0.5 text-[10px] font-semibold uppercase text-violet-200"
                        >
                          {m === "dub" ? "ENG DUB" : m.replace("_", " ")}
                        </span>
                      ))}
                    </div>
                    <p className="truncate text-xs text-slate-400">{localizedEpisodeTitle(ep, lang)}</p>
                    <p className="text-[11px] text-slate-500">{ep.provider_id}</p>
                  </div>
                  <div className="flex items-center gap-1.5 shrink-0">
                    {downloadable && (
                      <button
                        type="button"
                        onClick={() => void downloadEpisode(ep)}
                        className="rounded-lg bg-white/5 p-2 text-slate-300 hover:bg-white/15"
                        title="Download Authorized Stream"
                      >
                        <Download className="h-4 w-4" />
                      </button>
                    )}
                    <button
                      type="button"
                      disabled={!modeAvailable || loadingEpisode === ep.episode_number}
                      onClick={() => void playEpisode(ep)}
                      className={`inline-flex items-center gap-1 rounded-xl px-3 py-2 text-xs font-semibold ${
                        modeAvailable
                          ? "bg-violet-600 text-white hover:bg-violet-500"
                          : "cursor-not-allowed bg-white/5 text-slate-500"
                      }`}
                    >
                      {loadingEpisode === ep.episode_number ? (
                        <RefreshCw className="h-3.5 w-3.5 animate-spin" />
                      ) : (
                        <Play className="h-3.5 w-3.5" />
                      )}{" "}
                      {loadingEpisode === ep.episode_number ? "Loading" : "Play"}
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      {/* Related Anime */}
      {detail.relations.length > 0 && (
        <section className="space-y-3">
          <h2 className="text-lg font-semibold text-white">{t(lang, "detail.relations")}</h2>
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-4 lg:grid-cols-6">
            {detail.relations.slice(0, 12).map((rel) => (
              <button
                key={`${rel.id}-${rel.relation_type}`}
                type="button"
                onClick={() => onSelectAnime(rel.id)}
                className="poster-card rounded-xl border border-white/10 bg-[#12121f] p-3 text-left"
              >
                <span className="text-[10px] font-semibold uppercase text-sky-300">{rel.relation_type}</span>
                <p className="mt-1 line-clamp-2 text-xs font-semibold text-white">{rel.title}</p>
              </button>
            ))}
          </div>
        </section>
      )}
    </div>
  );
}
