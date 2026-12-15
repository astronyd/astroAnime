import { useEffect, useState } from "react";
import { Heart, History, Plus, Star, Trash2 } from "lucide-react";
import { api } from "../api";
import { t } from "../i18n";
import type {
  AppSettings,
  CustomCollection,
  LibraryEntry,
  LibraryStatus,
  PlaybackLoadRequest,
  WatchHistoryEntry,
} from "../types";

interface LibraryPageProps {
  settings: AppSettings;
  onSelectAnime: (id: number) => void;
  onPlay: (req: PlaybackLoadRequest) => void;
}

const TABS: { id: LibraryStatus | "favorites" | "history" | "collections"; labelKey: string }[] = [
  { id: "watching", labelKey: "library.watching" },
  { id: "completed", labelKey: "library.completed" },
  { id: "planning", labelKey: "library.planning" },
  { id: "on_hold", labelKey: "library.on_hold" },
  { id: "dropped", labelKey: "library.dropped" },
  { id: "favorites", labelKey: "library.favorites" },
  { id: "history", labelKey: "library.history" },
  { id: "collections", labelKey: "Custom Lists" },
];

export function LibraryPage({ settings, onSelectAnime, onPlay }: LibraryPageProps) {
  const lang = settings.languages.ui_language;
  const [tab, setTab] = useState<LibraryStatus | "favorites" | "history" | "collections">("watching");
  const [entries, setEntries] = useState<LibraryEntry[]>([]);
  const [history, setHistory] = useState<WatchHistoryEntry[]>([]);
  const [collections, setCollections] = useState<CustomCollection[]>([]);
  const [filter, setFilter] = useState("");
  const [newColName, setNewColName] = useState("");

  const refresh = async () => {
    if (tab === "history") {
      setHistory(await api.listHistory(100).catch(() => []));
    } else if (tab === "collections") {
      setCollections(await api.listCollections().catch(() => []));
    } else if (tab === "favorites") {
      setEntries(await api.listLibrary(null, true).catch(() => []));
    } else {
      setEntries(await api.listLibrary(tab, false).catch(() => []));
    }
  };

  useEffect(() => {
    void refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tab]);

  const filtered = entries.filter((e) => e.title.toLowerCase().includes(filter.toLowerCase()));

  const handleDelete = async (mediaKey: string, title: string) => {
    if (!window.confirm(`Remove "${title}" from your personal library?`)) return;
    await api.deleteLibrary(mediaKey);
    void refresh();
  };

  const handleIncrementProgress = async (entry: LibraryEntry) => {
    const nextEp = entry.progress_episodes + 1;
    const completed = entry.total_episodes != null && nextEp >= entry.total_episodes;
    await api.upsertLibrary({
      ...entry,
      progress_episodes: nextEp,
      status: completed ? "completed" : entry.status,
      completed_at: completed ? new Date().toISOString() : entry.completed_at,
      updated_at: new Date().toISOString(),
    });
    void refresh();
  };

  const handleCreateCollection = async () => {
    const trimmed = newColName.trim();
    if (!trimmed) return;
    await api.upsertCollection({
      id: `col-${Date.now()}`,
      name: trimmed,
      description: "",
      media_keys: [],
    });
    setNewColName("");
    void refresh();
  };

  return (
    <div className="space-y-6 pb-12">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap gap-1.5 rounded-2xl border border-white/10 bg-[#10101c] p-1">
          {TABS.map((item) => (
            <button
              key={item.id}
              type="button"
              onClick={() => setTab(item.id)}
              className={`rounded-xl px-3 py-1.5 text-xs font-medium transition ${
                tab === item.id ? "bg-violet-600 text-white" : "text-slate-300 hover:bg-white/10"
              }`}
            >
              {item.labelKey.startsWith("library.") ? t(lang, item.labelKey) : item.labelKey}
            </button>
          ))}
        </div>

        {tab !== "history" && tab !== "collections" && (
          <input
            type="text"
            value={filter}
            onChange={(e) => setFilter(e.target.value)}
            placeholder="Filter library..."
            className="rounded-xl border border-white/10 bg-[#10101c] px-3 py-1.5 text-xs text-white placeholder-slate-500 outline-none focus:border-violet-500"
          />
        )}
      </div>

      {tab === "history" ? (
        <div className="space-y-3">
          {history.length === 0 ? (
            <div className="rounded-2xl border border-white/10 bg-[#12121f] p-8 text-center text-sm text-slate-400">
              <History className="mx-auto mb-2 h-8 w-8 text-slate-600" />
              No watch history yet. Play any local file or stream to track progress locally.
            </div>
          ) : (
            history.map((h) => (
              <div
                key={h.id}
                className="flex items-center justify-between gap-4 rounded-2xl border border-white/10 bg-[#12121f] p-4"
              >
                <div>
                  <h3 className="text-sm font-semibold text-white">
                    {h.title} — Ep {h.episode_number}
                  </h3>
                  <p className="text-xs text-slate-400">
                    {h.source_kind} · {Math.floor(h.position_seconds / 60)}m / {Math.floor(h.duration_seconds / 60)}m ·{" "}
                    {new Date(h.watched_at).toLocaleString()}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() =>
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
                      start_seconds: settings.streaming.remember_playback_position ? h.position_seconds : null,
                      preserve_speed: settings.streaming.remember_playback_speed ? settings.playback_speed : 1.0,
                      preferred_audio: h.audio_language,
                      preferred_subtitle: h.subtitle_language,
                    })
                  }
                  className="rounded-xl bg-violet-600 px-3.5 py-2 text-xs font-semibold text-white hover:bg-violet-500"
                >
                  Resume
                </button>
              </div>
            ))
          )}
        </div>
      ) : tab === "collections" ? (
        <div className="space-y-4">
          <div className="flex gap-2">
            <input
              type="text"
              value={newColName}
              onChange={(e) => setNewColName(e.target.value)}
              placeholder="New custom collection name..."
              className="flex-1 rounded-xl border border-white/10 bg-[#10101c] px-3.5 py-2 text-sm text-white outline-none focus:border-violet-500"
            />
            <button
              type="button"
              onClick={() => void handleCreateCollection()}
              className="inline-flex items-center gap-1.5 rounded-xl bg-violet-600 px-4 py-2 text-xs font-semibold text-white hover:bg-violet-500"
            >
              <Plus className="h-4 w-4" /> Create
            </button>
          </div>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {collections.map((c) => (
              <div key={c.id} className="rounded-2xl border border-white/10 bg-[#12121f] p-4">
                <h3 className="font-semibold text-white">{c.name}</h3>
                <p className="text-xs text-slate-400">{c.media_keys.length} anime</p>
              </div>
            ))}
          </div>
        </div>
      ) : filtered.length === 0 ? (
        <div className="rounded-2xl border border-white/10 bg-[#12121f] p-8 text-center text-sm text-slate-400">
          No entries in this category yet.
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 lg:grid-cols-3">
          {filtered.map((entry) => (
            <div
              key={entry.media_key}
              className="flex gap-4 rounded-2xl border border-white/10 bg-[#12121f] p-4"
            >
              <button
                type="button"
                onClick={() => entry.anilist_id && onSelectAnime(entry.anilist_id)}
                className="h-28 w-20 shrink-0 overflow-hidden rounded-xl bg-slate-900"
              >
                {entry.cover_url && !settings.privacy.offline_mode && settings.privacy.allow_remote_artwork ? (
                  <img src={entry.cover_url} alt={entry.title} className="h-full w-full object-cover" />
                ) : (
                  <div className="flex h-full items-center justify-center text-violet-300">
                    <Star className="h-5 w-5" />
                  </div>
                )}
              </button>
              <div className="flex flex-1 flex-col justify-between min-w-0">
                <div>
                  <div className="flex items-start justify-between gap-2">
                    <button
                      type="button"
                      onClick={() => entry.anilist_id && onSelectAnime(entry.anilist_id)}
                      className="line-clamp-2 text-left text-sm font-semibold text-white hover:text-violet-300"
                    >
                      {entry.title}
                    </button>
                    {entry.favorite && <Heart className="h-4 w-4 shrink-0 fill-rose-500 text-rose-500" />}
                  </div>
                  <p className="mt-1 text-xs text-slate-400">
                    Progress: {entry.progress_episodes}
                    {entry.total_episodes ? ` / ${entry.total_episodes}` : ""}
                    {entry.rating ? ` · ★ ${entry.rating}` : ""}
                  </p>
                </div>
                <div className="flex items-center gap-2 pt-2">
                  <button
                    type="button"
                    onClick={() => void handleIncrementProgress(entry)}
                    className="rounded-lg bg-violet-600/25 px-2.5 py-1 text-xs font-medium text-violet-200 hover:bg-violet-600/45"
                  >
                    +1 Ep
                  </button>
                  <button
                    type="button"
                    onClick={() => void handleDelete(entry.media_key, entry.title)}
                    className="ml-auto rounded-lg p-1.5 text-slate-400 hover:bg-rose-500/20 hover:text-rose-300"
                    title="Delete from library"
                  >
                    <Trash2 className="h-4 w-4" />
                  </button>
                </div>
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
