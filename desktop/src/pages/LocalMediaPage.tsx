import { useEffect, useState } from "react";
import { AlertTriangle, FileVideo, FolderPlus, Globe, Play, RefreshCw, Trash2 } from "lucide-react";
import { api } from "../api";
import { t } from "../i18n";
import type { AppSettings, AudioMode, LocalMediaItem, PlaybackLoadRequest } from "../types";

interface LocalMediaPageProps {
  settings: AppSettings;
  onPlay: (req: PlaybackLoadRequest) => void;
}

export function LocalMediaPage({ settings, onPlay }: LocalMediaPageProps) {
  const lang = settings.languages.ui_language;
  const [folders, setFolders] = useState<string[]>([]);
  const [items, setItems] = useState<LocalMediaItem[]>([]);
  const [scanning, setScanning] = useState(false);

  const [directUrl, setDirectUrl] = useState("");
  const [directTitle, setDirectTitle] = useState("");
  const [directMode, setDirectMode] = useState<AudioMode>("sub");
  const [directError, setDirectError] = useState<string | null>(null);

  const loadData = async () => {
    const [f, m] = await Promise.all([
      api.listLocalFolders().catch(() => []),
      api.listLocalMedia().catch(() => []),
    ]);
    setFolders(f);
    setItems(m);
  };

  useEffect(() => {
    void loadData();
  }, []);

  const handleAddFolder = async () => {
    const dir = await api.pickFolder();
    if (!dir) return;
    setScanning(true);
    try {
      const updated = await api.addLocalFolder(dir);
      setItems(updated);
      setFolders(await api.listLocalFolders());
    } finally {
      setScanning(false);
    }
  };

  const handleRescan = async () => {
    setScanning(true);
    try {
      setItems(await api.scanLocalMedia());
    } finally {
      setScanning(false);
    }
  };

  const handleOpenFile = async () => {
    const path = await api.pickVideoFile();
    if (!path) return;
    const filename = path.split(/[\\/]/).pop() ?? "Local Video";
    onPlay({
      media_key: `local:${path}`,
      title: filename,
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
  };

  const handlePlayDirect = async (e: React.FormEvent) => {
    e.preventDefault();
    setDirectError(null);
    const trimmed = directUrl.trim();
    if (!trimmed) return;
    try {
      const langCode = directMode === "ru_dub" ? "ru" : directMode === "dub" ? "en" : "ja";
      const srv = await api.buildDirectStream(trimmed, directMode, langCode, [], {});
      onPlay({
        media_key: `direct:${trimmed}`,
        title: directTitle.trim() || srv.server_name,
        cover_url: null,
        episode_number: 1,
        episode_title: srv.streams[0]?.format.toUpperCase() ?? "Stream",
        source_kind: "direct_url",
        target: srv.streams[0].url,
        headers: srv.streams[0].headers,
        external_subtitles: [],
        skip_intervals: [],
        start_seconds: null,
        preferred_audio: langCode,
        preferred_subtitle: settings.languages.primary_subtitle,
      });
    } catch (err) {
      setDirectError(String(err));
    }
  };

  return (
    <div className="space-y-8 pb-12">
      {/* Local Actions */}
      <section className="glass-panel rounded-2xl p-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-lg font-semibold text-white">Local Anime Collection</h2>
            <p className="text-xs text-slate-400">
              astroAnime only accesses folders you explicitly select. Original media files are never modified or deleted.
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              onClick={() => void handleOpenFile()}
              className="inline-flex items-center gap-1.5 rounded-xl bg-violet-600 px-4 py-2 text-xs font-semibold text-white hover:bg-violet-500"
            >
              <FileVideo className="h-4 w-4" />
              {t(lang, "local.openFile")}
            </button>
            <button
              type="button"
              onClick={() => void handleAddFolder()}
              className="inline-flex items-center gap-1.5 rounded-xl border border-white/15 bg-white/5 px-4 py-2 text-xs font-semibold text-white hover:bg-white/10"
            >
              <FolderPlus className="h-4 w-4" />
              {t(lang, "local.addFolder")}
            </button>
            <button
              type="button"
              onClick={() => void handleRescan()}
              className="inline-flex items-center gap-1.5 rounded-xl border border-white/15 bg-white/5 px-3 py-2 text-xs text-slate-200 hover:bg-white/10"
            >
              <RefreshCw className={`h-4 w-4 ${scanning ? "animate-spin" : ""}`} />
              {t(lang, "local.rescan")}
            </button>
          </div>
        </div>

        {folders.length > 0 && (
          <div className="space-y-1.5">
            {folders.map((folder) => (
              <div
                key={folder}
                className="flex items-center justify-between rounded-xl bg-[#0b0b15] px-3.5 py-2 text-xs text-slate-300"
              >
                <span className="truncate font-mono">{folder}</span>
                <button
                  type="button"
                  onClick={async () => {
                    await api.removeLocalFolder(folder);
                    void loadData();
                  }}
                  className="text-slate-400 hover:text-rose-400"
                  title="Remove folder from index"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                </button>
              </div>
            ))}
          </div>
        )}
      </section>

      {/* Authorized Direct Stream URL */}
      <section className="glass-panel rounded-2xl p-5 space-y-3">
        <div className="flex items-center gap-2">
          <Globe className="h-5 w-5 text-sky-400" />
          <h2 className="text-base font-semibold text-white">{t(lang, "local.directStream")}</h2>
        </div>
        <form onSubmit={(e) => void handlePlayDirect(e)} className="grid grid-cols-1 gap-3 md:grid-cols-12">
          <input
            type="url"
            required
            value={directUrl}
            onChange={(e) => setDirectUrl(e.target.value)}
            placeholder={t(lang, "local.directHint")}
            className="md:col-span-6 rounded-xl border border-white/10 bg-[#0b0b15] px-3.5 py-2 text-sm text-white outline-none focus:border-sky-400"
          />
          <input
            type="text"
            value={directTitle}
            onChange={(e) => setDirectTitle(e.target.value)}
            placeholder="Optional Title"
            className="md:col-span-3 rounded-xl border border-white/10 bg-[#0b0b15] px-3.5 py-2 text-sm text-white outline-none focus:border-sky-400"
          />
          <select
            value={directMode}
            onChange={(e) => setDirectMode(e.target.value as AudioMode)}
            className="md:col-span-1 rounded-xl border border-white/10 bg-[#0b0b15] px-2 py-2 text-xs text-white"
          >
            <option value="sub">SUB</option>
            <option value="dub">DUB</option>
            <option value="ru_dub">RU DUB</option>
          </select>
          <button
            type="submit"
            className="md:col-span-2 inline-flex items-center justify-center gap-1.5 rounded-xl bg-sky-600 px-4 py-2 text-xs font-semibold text-white hover:bg-sky-500"
          >
            <Play className="h-4 w-4" /> Play Stream
          </button>
        </form>
        {directError && <p className="text-xs text-rose-300">{directError}</p>}
      </section>

      {/* Indexed Local Media Grid */}
      <section className="space-y-3">
        <h3 className="text-base font-semibold text-white">Indexed Videos ({items.length})</h3>
        {items.length === 0 ? (
          <div className="rounded-2xl border border-white/10 bg-[#12121f] p-8 text-center text-sm text-slate-400">
            No local videos indexed yet. Add a folder or open any MKV/MP4/WebM file directly.
          </div>
        ) : (
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {items.map((item) => (
              <div
                key={item.id}
                className="flex items-center justify-between gap-3 rounded-2xl border border-white/10 bg-[#12121f] p-4"
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-2">
                    <p className="truncate text-sm font-semibold text-white">{item.anime_title}</p>
                    {item.missing && (
                      <span className="inline-flex items-center gap-1 rounded bg-rose-500/20 px-1.5 py-0.5 text-[10px] text-rose-300">
                        <AlertTriangle className="h-3 w-3" /> Missing
                      </span>
                    )}
                    {item.duplicate_group && (
                      <span className="rounded bg-amber-500/20 px-1.5 py-0.5 text-[10px] text-amber-300">
                        Duplicate
                      </span>
                    )}
                  </div>
                  <p className="text-xs text-slate-400">
                    S{item.season_number} · Ep {item.episode_number} · {item.external_subtitles.length} ext. subs
                  </p>
                </div>
                <button
                  type="button"
                  disabled={item.missing}
                  onClick={() =>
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
                    })
                  }
                  className="rounded-xl bg-violet-600 px-3 py-2 text-xs font-semibold text-white hover:bg-violet-500 disabled:bg-white/10 disabled:text-slate-500"
                >
                  Play
                </button>
              </div>
            ))}
          </div>
        )}
      </section>
    </div>
  );
}
