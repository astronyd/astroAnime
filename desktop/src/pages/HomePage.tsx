import { useEffect, useState } from "react";
import { Film, HardDrive, Play, ShieldCheck, Sparkles, Star } from "lucide-react";
import { api } from "../api";
import { localizedAnimeTitle, t } from "../i18n";
import type {
  AnimeSummary,
  AppSettings,
  DownloadItem,
  LibraryEntry,
  LocalMediaItem,
  PlaybackLoadRequest,
  WatchHistoryEntry,
} from "../types";

interface HomePageProps {
  settings: AppSettings;
  onSelectAnime: (anilistId: number) => void;
  onPlay: (req: PlaybackLoadRequest) => void;
  onNavigate: (tab: string) => void;
}

export function HomePage({ settings, onSelectAnime, onPlay, onNavigate }: HomePageProps) {
  const lang = settings.languages.ui_language;
  const offline = settings.privacy.offline_mode;

  const [trending, setTrending] = useState<AnimeSummary[]>([]);
  const [seasonal, setSeasonal] = useState<AnimeSummary[]>([]);
  const [upcoming, setUpcoming] = useState<AnimeSummary[]>([]);
  const [continueWatching, setContinueWatching] = useState<WatchHistoryEntry[]>([]);
  const [favorites, setFavorites] = useState<LibraryEntry[]>([]);
  const [localMedia, setLocalMedia] = useState<LocalMediaItem[]>([]);
  const [downloads, setDownloads] = useState<DownloadItem[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let active = true;
    const load = async () => {
      setLoading(true);
      const [cw, favs, locals, dls] = await Promise.all([
        api.listContinueWatching(12).catch(() => []),
        api.listLibrary(null, true).catch(() => []),
        api.listLocalMedia().catch(() => []),
        api.listDownloads().catch(() => []),
      ]);
      if (!active) return;
      setContinueWatching(cw);
      setFavorites(favs);
      setLocalMedia(locals.slice(0, 12));
      setDownloads(dls.filter((d) => d.status === "completed").slice(0, 8));

      const [tr, se, up] = await Promise.all([
        api.discoverAnime("trending", 1, 14).catch(() => []),
        api.discoverAnime("seasonal", 1, 14).catch(() => []),
        api.discoverAnime("upcoming", 1, 10).catch(() => []),
      ]);
      if (!active) return;
      setTrending(tr);
      setSeasonal(se);
      setUpcoming(up);
      setLoading(false);
    };
    void load();
    return () => {
      active = false;
    };
  }, [offline]);

  const hero = trending[0] ?? seasonal[0] ?? null;
  const isSectionEnabled = (id: string) =>
    settings.home_sections.find((s) => s.id === id)?.enabled ?? true;

  const resumeItem = (h: WatchHistoryEntry) => {
    const startSeconds = settings.streaming.remember_playback_position ? h.position_seconds : null;
    const preserveSpeed = settings.streaming.remember_playback_speed ? settings.playback_speed : 1.0;
    onPlay({
      media_key: h.media_key,
      title: h.title,
      cover_url: h.cover_url,
      episode_number: h.episode_number,
      episode_title: h.episode_title,
      source_kind: h.source_kind,
      target: h.source_ref,
      headers: {},
      external_subtitles: [],
      skip_intervals: [],
      start_seconds: startSeconds,
      preserve_speed: preserveSpeed,
      preferred_audio: h.audio_language ?? settings.languages.primary_audio,
      preferred_subtitle: h.subtitle_language ?? settings.languages.primary_subtitle,
    });
  };

  const playLocal = (item: LocalMediaItem) => {
    onPlay({
      media_key: `local:${item.file_path}`,
      title: item.anime_title,
      cover_url: null,
      episode_number: item.episode_number,
      episode_title: `Season ${item.season_number}`,
      source_kind: "local",
      target: item.file_path,
      headers: {},
      external_subtitles: item.external_subtitles,
      skip_intervals: [],
      start_seconds: null,
      preferred_audio: settings.languages.primary_audio,
      preferred_subtitle: settings.languages.primary_subtitle,
    });
  };

  return (
    <div className="space-y-8 pb-12">
      {offline && (
        <div className="flex items-center gap-3 rounded-xl border border-sky-500/30 bg-sky-500/10 px-4 py-3 text-sm text-sky-200">
          <ShieldCheck className="h-5 w-5 shrink-0 text-sky-400" />
          <span>{t(lang, "home.offlineBanner")}</span>
        </div>
      )}

      {/* Hero Section */}
      {isSectionEnabled("hero") && (
        <section className="relative overflow-hidden rounded-3xl border border-white/10 bg-[#121222]">
          {hero?.banner_url && !offline && settings.privacy.allow_remote_artwork && (
            <img
              src={hero.banner_url}
              alt=""
              className="absolute inset-0 h-full w-full object-cover opacity-35"
            />
          )}
          <div className="relative flex flex-col justify-end gap-4 bg-gradient-to-r from-[#090913] via-[#090913]/85 to-transparent p-8 min-h-[260px]">
            <div className="inline-flex w-fit items-center gap-2 rounded-full border border-violet-400/30 bg-violet-500/15 px-3 py-1 text-xs font-medium text-violet-200">
              <Sparkles className="h-3.5 w-3.5" />
              <span>{hero ? "Featured Anime" : "astroAnime — Privacy-First Anime Hub"}</span>
            </div>
            <h1 className="max-w-2xl text-3xl font-bold tracking-tight text-white">
              {hero ? localizedAnimeTitle(hero, lang) : "Your Personal Cinematic Anime Library"}
            </h1>
            <p className="max-w-xl line-clamp-3 text-sm leading-relaxed text-slate-300">
              {hero?.description ??
                "Play local multi-audio/multi-subtitle collections, connect your self-hosted Jellyfin server, or stream online via documented providers — with zero telemetry and full offline support."}
            </p>
            <div className="flex flex-wrap gap-3 pt-1">
              {hero ? (
                <button
                  type="button"
                  onClick={() => onSelectAnime(hero.id)}
                  className="inline-flex items-center gap-2 rounded-xl bg-violet-600 px-5 py-2.5 text-sm font-semibold text-white shadow-lg shadow-violet-600/25 hover:bg-violet-500"
                >
                  <Play className="h-4 w-4" />
                  Open Details & Episodes
                </button>
              ) : (
                <button
                  type="button"
                  onClick={() => onNavigate("local")}
                  className="inline-flex items-center gap-2 rounded-xl bg-violet-600 px-5 py-2.5 text-sm font-semibold text-white hover:bg-violet-500"
                >
                  <HardDrive className="h-4 w-4" />
                  Open Local Media or Stream URL
                </button>
              )}
              <button
                type="button"
                onClick={() => onNavigate("discover")}
                className="rounded-xl border border-white/15 bg-white/5 px-5 py-2.5 text-sm font-medium text-slate-200 hover:bg-white/10"
              >
                Explore Catalogue
              </button>
            </div>
          </div>
        </section>
      )}

      {/* Continue Watching */}
      {isSectionEnabled("continue_watching") && continueWatching.length > 0 && (
        <section className="space-y-3">
          <h2 className="text-lg font-semibold text-white">{t(lang, "home.continue")}</h2>
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
            {continueWatching.map((item) => {
              const pct =
                item.duration_seconds > 0
                  ? Math.min(100, Math.round((item.position_seconds / item.duration_seconds) * 100))
                  : 0;
              return (
                <button
                  key={`${item.media_key}-${item.episode_number}`}
                  type="button"
                  onClick={() => resumeItem(item)}
                  className="poster-card group flex flex-col justify-between rounded-2xl border border-white/10 bg-[#12121f] p-4 text-left"
                >
                  <div>
                    <div className="flex items-center justify-between text-xs text-violet-300">
                      <span>Ep {item.episode_number}</span>
                      <span className="uppercase text-slate-400">{item.source_kind}</span>
                    </div>
                    <h3 className="mt-1 line-clamp-1 font-semibold text-white">{item.title}</h3>
                    {item.episode_title && (
                      <p className="line-clamp-1 text-xs text-slate-400">{item.episode_title}</p>
                    )}
                  </div>
                  <div className="mt-4">
                    <div className="h-1.5 w-full overflow-hidden rounded-full bg-white/10">
                      <div className="h-full bg-gradient-to-r from-violet-500 to-sky-400" style={{ width: `${pct}%` }} />
                    </div>
                    <p className="mt-1.5 text-[11px] text-slate-400">Resume at {Math.floor(item.position_seconds / 60)}m</p>
                  </div>
                </button>
              );
            })}
          </div>
        </section>
      )}

      {/* Local Media Quick Row */}
      {isSectionEnabled("local_media") && localMedia.length > 0 && (
        <section className="space-y-3">
          <div className="flex items-center justify-between">
            <h2 className="text-lg font-semibold text-white">{t(lang, "home.local")}</h2>
            <button type="button" onClick={() => onNavigate("local")} className="text-xs text-violet-300 hover:underline">
              View All
            </button>
          </div>
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
            {localMedia.map((item) => (
              <button
                key={item.id}
                type="button"
                onClick={() => playLocal(item)}
                className="poster-card rounded-xl border border-white/10 bg-[#12121f] p-3 text-left"
              >
                <div className="flex h-24 items-center justify-center rounded-lg bg-gradient-to-br from-violet-950/60 to-slate-900">
                  <Film className="h-7 w-7 text-violet-300/80" />
                </div>
                <p className="mt-2 line-clamp-1 text-xs font-semibold text-white">{item.anime_title}</p>
                <p className="text-[11px] text-slate-400">
                  S{item.season_number} · Ep {item.episode_number}
                </p>
              </button>
            ))}
          </div>
        </section>
      )}

      {/* Favorites */}
      {isSectionEnabled("favorites") && favorites.length > 0 && (
        <section className="space-y-3">
          <h2 className="text-lg font-semibold text-white">{t(lang, "home.favorites")}</h2>
          <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 lg:grid-cols-6">
            {favorites.map((fav) => (
              <button
                key={fav.media_key}
                type="button"
                onClick={() => fav.anilist_id && onSelectAnime(fav.anilist_id)}
                className="poster-card overflow-hidden rounded-xl border border-white/10 bg-[#12121f] text-left"
              >
                <div className="aspect-[2/3] w-full bg-slate-900">
                  {fav.cover_url && !offline && settings.privacy.allow_remote_artwork ? (
                    <img src={fav.cover_url} alt={fav.title} className="h-full w-full object-cover" loading="lazy" />
                  ) : (
                    <div className="flex h-full items-center justify-center text-violet-300">
                      <Star className="h-6 w-6" />
                    </div>
                  )}
                </div>
                <div className="p-2.5">
                  <p className="line-clamp-1 text-xs font-semibold text-white">{fav.title}</p>
                  <p className="text-[11px] text-slate-400">
                    Ep {fav.progress_episodes}
                    {fav.total_episodes ? ` / ${fav.total_episodes}` : ""}
                  </p>
                </div>
              </button>
            ))}
          </div>
        </section>
      )}

      {/* Trending & Seasonal Grids */}
      {[
        { id: "trending", title: t(lang, "home.trending"), items: trending },
        { id: "seasonal", title: t(lang, "home.seasonal"), items: seasonal },
        { id: "upcoming", title: t(lang, "home.upcoming"), items: upcoming },
      ].map(
        (row) =>
          isSectionEnabled(row.id) &&
          (loading || row.items.length > 0) && (
            <section key={row.id} className="space-y-3">
              <h2 className="text-lg font-semibold text-white">{row.title}</h2>
              {loading && row.items.length === 0 ? (
                <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 lg:grid-cols-6">
                  {Array.from({ length: 6 }).map((_, idx) => (
                    <div key={idx} className="aspect-[2/3] animate-pulse rounded-xl bg-white/5" />
                  ))}
                </div>
              ) : (
                <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 lg:grid-cols-6">
                  {row.items.map((anime) => (
                    <button
                      key={anime.id}
                      type="button"
                      onClick={() => onSelectAnime(anime.id)}
                      className="poster-card group overflow-hidden rounded-xl border border-white/10 bg-[#12121f] text-left"
                    >
                      <div className="relative aspect-[2/3] w-full bg-slate-900">
                        {anime.cover_url && !offline && settings.privacy.allow_remote_artwork ? (
                          <img
                            src={anime.cover_url}
                            alt={anime.title_romaji}
                            className="h-full w-full object-cover"
                            loading="lazy"
                          />
                        ) : (
                          <div className="flex h-full items-center justify-center p-3 text-center text-xs text-slate-400">
                            {anime.title_romaji}
                          </div>
                        )}
                        {anime.average_score && (
                          <span className="absolute right-2 top-2 rounded-md bg-black/75 px-1.5 py-0.5 text-[11px] font-semibold text-sky-300">
                            {anime.average_score}%
                          </span>
                        )}
                      </div>
                      <div className="p-2.5">
                        <p className="line-clamp-2 text-xs font-semibold text-white">
                          {localizedAnimeTitle(anime, lang)}
                        </p>
                        <p className="mt-1 text-[11px] text-slate-400">
                          {anime.format ?? "ANIME"}
                          {anime.episodes ? ` · ${anime.episodes} ep` : ""}
                        </p>
                      </div>
                    </button>
                  ))}
                </div>
              )}
            </section>
          ),
      )}

      {/* Completed Offline Downloads */}
      {isSectionEnabled("downloads") && downloads.length > 0 && (
        <section className="space-y-3">
          <h2 className="text-lg font-semibold text-white">Downloaded for Offline Viewing</h2>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
            {downloads.map((dl) => (
              <button
                key={dl.id}
                type="button"
                onClick={() =>
                  onPlay({
                    media_key: dl.media_key,
                    title: dl.title,
                    cover_url: null,
                    episode_number: dl.episode_number,
                    episode_title: `Downloaded (${dl.quality})`,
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
                className="poster-card rounded-xl border border-white/10 bg-[#12121f] p-3.5 text-left"
              >
                <p className="line-clamp-1 text-sm font-semibold text-white">{dl.title}</p>
                <p className="text-xs text-sky-300">
                  Ep {dl.episode_number} · {dl.quality} · {dl.audio_language.toUpperCase()}
                </p>
              </button>
            ))}
          </div>
        </section>
      )}
    </div>
  );
}
