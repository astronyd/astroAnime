import { useEffect, useState } from "react";
import { Search, Trash2 } from "lucide-react";
import { api } from "../api";
import { localizedAnimeTitle, t } from "../i18n";
import type { AnimeSummary, AppSettings } from "../types";

interface DiscoverPageProps {
  settings: AppSettings;
  onSelectAnime: (id: number) => void;
}

const GENRES = [
  "Action",
  "Adventure",
  "Comedy",
  "Drama",
  "Fantasy",
  "Mystery",
  "Psychological",
  "Romance",
  "Sci-Fi",
  "Slice of Life",
  "Supernatural",
  "Thriller",
];

export function DiscoverPage({ settings, onSelectAnime }: DiscoverPageProps) {
  const lang = settings.languages.ui_language;
  const offline = settings.privacy.offline_mode;

  const [query, setQuery] = useState("");
  const [genre, setGenre] = useState("");
  const [format, setFormat] = useState("");
  const [status, setStatus] = useState("");
  const [year, setYear] = useState("");
  const [sort, setSort] = useState("TRENDING_DESC");
  const [results, setResults] = useState<AnimeSummary[]>([]);
  const [history, setHistory] = useState<string[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const runSearch = async (overrideQuery?: string) => {
    setLoading(true);
    setError(null);
    try {
      const q = overrideQuery ?? query;
      const items = await api.searchAnime({
        query: q.trim() || null,
        genre: genre || null,
        format: format || null,
        status: status || null,
        year: year ? Number(year) : null,
        season: null,
        sort,
        page: 1,
        per_page: 24,
      });
      setResults(items);
      const hist = await api.listSearchHistory().catch(() => []);
      setHistory(hist);
    } catch (e) {
      setError(String(e));
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    void runSearch();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [genre, format, status, year, sort]);

  return (
    <div className="space-y-6 pb-12">
      <div className="glass-panel rounded-2xl p-4 space-y-3">
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void runSearch();
          }}
          className="flex gap-2"
        >
          <div className="relative flex-1">
            <Search className="pointer-events-none absolute left-3.5 top-3 h-4 w-4 text-slate-400" />
            <input
              id="discover-search-input"
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder={t(lang, "discover.searchPlaceholder")}
              className="w-full rounded-xl border border-white/10 bg-[#0b0b15] py-2.5 pl-10 pr-4 text-sm text-white placeholder-slate-500 outline-none focus:border-violet-500"
            />
          </div>
          <button
            type="submit"
            className="rounded-xl bg-violet-600 px-5 py-2.5 text-sm font-semibold text-white hover:bg-violet-500"
          >
            Search
          </button>
        </form>

        <div className="flex flex-wrap gap-2 text-xs">
          <select
            value={genre}
            onChange={(e) => setGenre(e.target.value)}
            className="rounded-lg border border-white/10 bg-[#0b0b15] px-3 py-1.5 text-slate-200"
          >
            <option value="">{t(lang, "discover.allGenres")}</option>
            {GENRES.map((g) => (
              <option key={g} value={g}>
                {g}
              </option>
            ))}
          </select>

          <select
            value={format}
            onChange={(e) => setFormat(e.target.value)}
            className="rounded-lg border border-white/10 bg-[#0b0b15] px-3 py-1.5 text-slate-200"
          >
            <option value="">{t(lang, "discover.allFormats")}</option>
            <option value="TV">TV</option>
            <option value="MOVIE">Movie</option>
            <option value="OVA">OVA</option>
            <option value="ONA">ONA</option>
          </select>

          <select
            value={status}
            onChange={(e) => setStatus(e.target.value)}
            className="rounded-lg border border-white/10 bg-[#0b0b15] px-3 py-1.5 text-slate-200"
          >
            <option value="">{t(lang, "discover.allStatuses")}</option>
            <option value="RELEASING">Airing</option>
            <option value="FINISHED">Finished</option>
            <option value="NOT_YET_RELEASED">Upcoming</option>
          </select>

          <input
            type="number"
            min={1960}
            max={2030}
            placeholder="Year"
            value={year}
            onChange={(e) => setYear(e.target.value)}
            className="w-24 rounded-lg border border-white/10 bg-[#0b0b15] px-3 py-1.5 text-slate-200"
          />

          <select
            value={sort}
            onChange={(e) => setSort(e.target.value)}
            className="rounded-lg border border-white/10 bg-[#0b0b15] px-3 py-1.5 text-slate-200"
          >
            <option value="TRENDING_DESC">Trending</option>
            <option value="POPULARITY_DESC">Popular</option>
            <option value="SCORE_DESC">Top Rated</option>
            <option value="START_DATE_DESC">Newest</option>
          </select>
        </div>

        {history.length > 0 && (
          <div className="flex flex-wrap items-center gap-2 pt-1 text-xs">
            <span className="text-slate-500">Recent:</span>
            {history.slice(0, 8).map((h) => (
              <button
                key={h}
                type="button"
                onClick={() => {
                  setQuery(h);
                  void runSearch(h);
                }}
                className="rounded-full bg-white/5 px-2.5 py-1 text-slate-300 hover:bg-violet-500/25"
              >
                {h}
              </button>
            ))}
            <button
              type="button"
              onClick={async () => {
                await api.clearSearchHistory();
                setHistory([]);
              }}
              className="ml-auto inline-flex items-center gap-1 text-slate-400 hover:text-rose-300"
            >
              <Trash2 className="h-3.5 w-3.5" />
              Clear
            </button>
          </div>
        )}
      </div>

      {error && (
        <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 p-4 text-sm text-amber-200">
          {error}
        </div>
      )}

      {loading ? (
        <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 lg:grid-cols-6">
          {Array.from({ length: 12 }).map((_, i) => (
            <div key={i} className="aspect-[2/3] animate-pulse rounded-xl bg-white/5" />
          ))}
        </div>
      ) : (
        <div className="grid grid-cols-2 gap-4 sm:grid-cols-4 lg:grid-cols-6">
          {results.map((anime) => (
            <button
              key={anime.id}
              type="button"
              onClick={() => onSelectAnime(anime.id)}
              className="poster-card overflow-hidden rounded-xl border border-white/10 bg-[#12121f] text-left"
            >
              <div className="relative aspect-[2/3] bg-slate-900">
                {anime.cover_url && !offline && settings.privacy.allow_remote_artwork ? (
                  <img src={anime.cover_url} alt={anime.title_romaji} className="h-full w-full object-cover" loading="lazy" />
                ) : (
                  <div className="flex h-full items-center justify-center p-2 text-center text-xs text-slate-400">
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
                  {anime.season_year ?? ""} {anime.format ?? ""}
                </p>
              </div>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
