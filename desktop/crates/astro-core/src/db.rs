//! Transactional local SQLite storage with versioned schema migrations.

use std::path::Path;
use std::sync::{Arc, Mutex};

use chrono::Utc;
use rusqlite::{Connection, OptionalExtension, params};
use thiserror::Error;
use uuid::Uuid;

use crate::models::{
    AppSettings, BackupPayload, CustomCollection, DownloadItem, ExternalSubtitle, LibraryEntry,
    LibraryStatus, LocalMediaItem, SyncPayload, SyncProgressEntry, WatchHistoryEntry,
};

#[derive(Debug, Error)]
pub enum DbError {
    #[error("sqlite error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("serialization error: {0}")]
    Json(#[from] serde_json::Error),
    #[error("unsupported backup schema version: {0}")]
    UnsupportedSchema(u32),
}

pub type DbResult<T> = Result<T, DbError>;

#[derive(Clone)]
pub struct Database {
    conn: Arc<Mutex<Connection>>,
}

impl Database {
    pub fn open(path: &Path) -> DbResult<Self> {
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let conn = Connection::open(path)?;
        let db = Self {
            conn: Arc::new(Mutex::new(conn)),
        };
        db.migrate()?;
        Ok(db)
    }

    pub fn open_in_memory() -> DbResult<Self> {
        let conn = Connection::open_in_memory()?;
        let db = Self {
            conn: Arc::new(Mutex::new(conn)),
        };
        db.migrate()?;
        Ok(db)
    }

    fn migrate(&self) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA foreign_keys = ON;
             PRAGMA busy_timeout = 5000;",
        )?;

        let version: i32 = conn.query_row("PRAGMA user_version", [], |r| r.get(0))?;
        if version < 1 {
            conn.execute_batch(
                "BEGIN;
                CREATE TABLE IF NOT EXISTS library_entries (
                    media_key TEXT PRIMARY KEY,
                    anilist_id INTEGER,
                    mal_id INTEGER,
                    title TEXT NOT NULL,
                    title_native TEXT,
                    title_english TEXT,
                    cover_url TEXT,
                    status TEXT NOT NULL,
                    favorite INTEGER NOT NULL DEFAULT 0,
                    progress_episodes INTEGER NOT NULL DEFAULT 0,
                    total_episodes INTEGER,
                    rating REAL,
                    notes TEXT NOT NULL DEFAULT '',
                    rewatch_count INTEGER NOT NULL DEFAULT 0,
                    completed_at TEXT,
                    updated_at TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_library_status ON library_entries(status);
                CREATE INDEX IF NOT EXISTS idx_library_updated ON library_entries(updated_at DESC);

                CREATE TABLE IF NOT EXISTS watch_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    media_key TEXT NOT NULL,
                    title TEXT NOT NULL,
                    cover_url TEXT,
                    episode_number REAL NOT NULL,
                    episode_title TEXT,
                    source_kind TEXT NOT NULL,
                    source_ref TEXT NOT NULL,
                    position_seconds REAL NOT NULL DEFAULT 0,
                    duration_seconds REAL NOT NULL DEFAULT 0,
                    audio_language TEXT,
                    subtitle_language TEXT,
                    watched_at TEXT NOT NULL,
                    UNIQUE(media_key, episode_number)
                );
                CREATE INDEX IF NOT EXISTS idx_history_watched ON watch_history(watched_at DESC);

                CREATE TABLE IF NOT EXISTS custom_collections (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    description TEXT NOT NULL DEFAULT ''
                );

                CREATE TABLE IF NOT EXISTS collection_items (
                    collection_id TEXT NOT NULL REFERENCES custom_collections(id) ON DELETE CASCADE,
                    media_key TEXT NOT NULL,
                    PRIMARY KEY (collection_id, media_key)
                );

                CREATE TABLE IF NOT EXISTS local_folders (
                    folder_path TEXT PRIMARY KEY,
                    added_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS local_media (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    file_path TEXT NOT NULL UNIQUE,
                    folder_root TEXT NOT NULL,
                    anime_title TEXT NOT NULL,
                    season_number INTEGER NOT NULL DEFAULT 1,
                    episode_number REAL NOT NULL DEFAULT 1,
                    file_size_bytes INTEGER NOT NULL DEFAULT 0,
                    poster_path TEXT,
                    external_subtitles_json TEXT NOT NULL DEFAULT '[]',
                    missing INTEGER NOT NULL DEFAULT 0,
                    duplicate_group TEXT,
                    updated_at TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_local_title ON local_media(anime_title);

                CREATE TABLE IF NOT EXISTS metadata_cache (
                    cache_key TEXT PRIMARY KEY,
                    payload_json TEXT NOT NULL,
                    expires_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS search_history (
                    query TEXT PRIMARY KEY,
                    searched_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS downloads (
                    id TEXT PRIMARY KEY,
                    media_key TEXT NOT NULL,
                    title TEXT NOT NULL,
                    episode_number REAL NOT NULL,
                    provider_id TEXT NOT NULL,
                    source_url TEXT NOT NULL,
                    quality TEXT NOT NULL,
                    audio_language TEXT NOT NULL,
                    target_path TEXT NOT NULL,
                    status TEXT NOT NULL,
                    bytes_downloaded INTEGER NOT NULL DEFAULT 0,
                    total_bytes INTEGER,
                    sha256 TEXT,
                    error TEXT,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS kv_settings (
                    key TEXT PRIMARY KEY,
                    value_json TEXT NOT NULL
                );

                PRAGMA user_version = 1;
                COMMIT;",
            )?;
        }
        Ok(())
    }

    pub fn get_settings(&self) -> DbResult<AppSettings> {
        let conn = self.conn.lock().unwrap();
        let raw: Option<String> = conn
            .query_row("SELECT value_json FROM kv_settings WHERE key = 'app_settings'", [], |r| r.get(0))
            .optional()?;
        match raw {
            Some(s) => {
                let mut settings: AppSettings = serde_json::from_str(&s).unwrap_or_default();
                settings.privacy.enabled_providers.entry("anizone".into()).or_insert(true);
                settings.privacy.enabled_providers.entry("zoko".into()).or_insert(true);
                settings.privacy.enabled_providers.entry("aniliberty".into()).or_insert(true);
                settings.privacy.enabled_providers.entry("animevost".into()).or_insert(true);
                settings.privacy.enabled_providers.entry("jellyfin".into()).or_insert(true);
                settings.privacy.enabled_providers.entry("direct_url".into()).or_insert(true);
                settings.privacy.enabled_providers.entry("local".into()).or_insert(true);
                Ok(settings)
            }
            None => Ok(AppSettings::default()),
        }
    }

    pub fn save_settings(&self, settings: &AppSettings) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        let json = serde_json::to_string(settings)?;
        conn.execute(
            "INSERT INTO kv_settings(key, value_json) VALUES('app_settings', ?1)
             ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json",
            params![json],
        )?;
        Ok(())
    }

    pub fn upsert_library_entry(&self, entry: &LibraryEntry) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO library_entries (
                media_key, anilist_id, mal_id, title, title_native, title_english, cover_url,
                status, favorite, progress_episodes, total_episodes, rating, notes,
                rewatch_count, completed_at, updated_at
             ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16)
             ON CONFLICT(media_key) DO UPDATE SET
                anilist_id = COALESCE(excluded.anilist_id, library_entries.anilist_id),
                mal_id = COALESCE(excluded.mal_id, library_entries.mal_id),
                title = excluded.title,
                title_native = COALESCE(excluded.title_native, library_entries.title_native),
                title_english = COALESCE(excluded.title_english, library_entries.title_english),
                cover_url = COALESCE(excluded.cover_url, library_entries.cover_url),
                status = excluded.status,
                favorite = excluded.favorite,
                progress_episodes = excluded.progress_episodes,
                total_episodes = COALESCE(excluded.total_episodes, library_entries.total_episodes),
                rating = excluded.rating,
                notes = excluded.notes,
                rewatch_count = excluded.rewatch_count,
                completed_at = excluded.completed_at,
                updated_at = excluded.updated_at",
            params![
                entry.media_key,
                entry.anilist_id,
                entry.mal_id,
                entry.title,
                entry.title_native,
                entry.title_english,
                entry.cover_url,
                entry.status.as_str(),
                if entry.favorite { 1 } else { 0 },
                entry.progress_episodes,
                entry.total_episodes,
                entry.rating,
                entry.notes,
                entry.rewatch_count,
                entry.completed_at,
                entry.updated_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_library(&self, status_filter: Option<LibraryStatus>, favorites_only: bool) -> DbResult<Vec<LibraryEntry>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT media_key, anilist_id, mal_id, title, title_native, title_english, cover_url,
                    status, favorite, progress_episodes, total_episodes, rating, notes,
                    rewatch_count, completed_at, updated_at
             FROM library_entries
             WHERE (?1 IS NULL OR status = ?1)
               AND (?2 = 0 OR favorite = 1)
             ORDER BY updated_at DESC",
        )?;
        let rows = stmt.query_map(
            params![status_filter.map(|s| s.as_str()), if favorites_only { 1 } else { 0 }],
            |r| {
                let st: String = r.get(7)?;
                Ok(LibraryEntry {
                    media_key: r.get(0)?,
                    anilist_id: r.get(1)?,
                    mal_id: r.get(2)?,
                    title: r.get(3)?,
                    title_native: r.get(4)?,
                    title_english: r.get(5)?,
                    cover_url: r.get(6)?,
                    status: LibraryStatus::from_db(&st),
                    favorite: r.get::<_, i32>(8)? != 0,
                    progress_episodes: r.get(9)?,
                    total_episodes: r.get(10)?,
                    rating: r.get(11)?,
                    notes: r.get(12)?,
                    rewatch_count: r.get(13)?,
                    completed_at: r.get(14)?,
                    updated_at: r.get(15)?,
                })
            },
        )?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn delete_library_entry(&self, media_key: &str) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM library_entries WHERE media_key = ?1", params![media_key])?;
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn record_watch_progress(
        &self,
        media_key: &str,
        title: &str,
        cover_url: Option<&str>,
        episode_number: f64,
        episode_title: Option<&str>,
        source_kind: &str,
        source_ref: &str,
        position_seconds: f64,
        duration_seconds: f64,
        audio_language: Option<&str>,
        subtitle_language: Option<&str>,
    ) -> DbResult<()> {
        let now = Utc::now().to_rfc3339();
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO watch_history (
                media_key, title, cover_url, episode_number, episode_title,
                source_kind, source_ref, position_seconds, duration_seconds,
                audio_language, subtitle_language, watched_at
             ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12)
             ON CONFLICT(media_key, episode_number) DO UPDATE SET
                title = excluded.title,
                cover_url = COALESCE(excluded.cover_url, watch_history.cover_url),
                episode_title = COALESCE(excluded.episode_title, watch_history.episode_title),
                source_kind = excluded.source_kind,
                source_ref = excluded.source_ref,
                position_seconds = excluded.position_seconds,
                duration_seconds = excluded.duration_seconds,
                audio_language = COALESCE(excluded.audio_language, watch_history.audio_language),
                subtitle_language = COALESCE(excluded.subtitle_language, watch_history.subtitle_language),
                watched_at = excluded.watched_at",
            params![
                media_key,
                title,
                cover_url,
                episode_number,
                episode_title,
                source_kind,
                source_ref,
                position_seconds.max(0.0),
                duration_seconds.max(0.0),
                audio_language,
                subtitle_language,
                now,
            ],
        )?;
        Ok(())
    }

    pub fn get_episode_progress(&self, media_key: &str, episode_number: f64) -> DbResult<Option<WatchHistoryEntry>> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT id, media_key, title, cover_url, episode_number, episode_title,
                    source_kind, source_ref, position_seconds, duration_seconds,
                    audio_language, subtitle_language, watched_at
             FROM watch_history WHERE media_key = ?1 AND episode_number = ?2",
            params![media_key, episode_number],
            Self::map_history_row,
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn list_watch_history(&self, limit: usize) -> DbResult<Vec<WatchHistoryEntry>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, media_key, title, cover_url, episode_number, episode_title,
                    source_kind, source_ref, position_seconds, duration_seconds,
                    audio_language, subtitle_language, watched_at
             FROM watch_history ORDER BY watched_at DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], Self::map_history_row)?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    /// Continue watching: most recently watched entries that are > 5s in and < 95% complete.
    pub fn list_continue_watching(&self, limit: usize) -> DbResult<Vec<WatchHistoryEntry>> {
        let all = self.list_watch_history(limit * 3)?;
        Ok(all
            .into_iter()
            .filter(|e| {
                e.position_seconds >= 5.0
                    && (e.duration_seconds <= 0.0 || (e.position_seconds / e.duration_seconds) < 0.95)
            })
            .take(limit)
            .collect())
    }

    pub fn clear_watch_history(&self) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM watch_history", [])?;
        Ok(())
    }

    pub fn list_collections(&self) -> DbResult<Vec<CustomCollection>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare("SELECT id, name, description FROM custom_collections ORDER BY name ASC")?;
        let cols: Vec<(String, String, String)> = stmt
            .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
            .collect::<Result<_, _>>()?;
        let mut out = Vec::new();
        for (id, name, description) in cols {
            let mut item_stmt = conn.prepare("SELECT media_key FROM collection_items WHERE collection_id = ?1")?;
            let keys: Vec<String> = item_stmt
                .query_map(params![id], |r| r.get(0))?
                .collect::<Result<_, _>>()?;
            out.push(CustomCollection {
                id,
                name,
                description,
                media_keys: keys,
            });
        }
        Ok(out)
    }

    pub fn upsert_collection(&self, col: &CustomCollection) -> DbResult<()> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        tx.execute(
            "INSERT INTO custom_collections(id, name, description) VALUES(?1,?2,?3)
             ON CONFLICT(id) DO UPDATE SET name = excluded.name, description = excluded.description",
            params![col.id, col.name, col.description],
        )?;
        tx.execute("DELETE FROM collection_items WHERE collection_id = ?1", params![col.id])?;
        for mk in &col.media_keys {
            tx.execute(
                "INSERT OR IGNORE INTO collection_items(collection_id, media_key) VALUES(?1,?2)",
                params![col.id, mk],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn add_local_folder(&self, folder_path: &str) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT OR IGNORE INTO local_folders(folder_path, added_at) VALUES(?1, ?2)",
            params![folder_path, Utc::now().to_rfc3339()],
        )?;
        Ok(())
    }

    pub fn list_local_folders(&self) -> DbResult<Vec<String>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare("SELECT folder_path FROM local_folders ORDER BY folder_path ASC")?;
        let out = stmt.query_map([], |r| r.get(0))?.collect::<Result<Vec<String>, _>>()?;
        Ok(out)
    }

    pub fn remove_local_folder(&self, folder_path: &str) -> DbResult<()> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM local_folders WHERE folder_path = ?1", params![folder_path])?;
        tx.execute("DELETE FROM local_media WHERE folder_root = ?1", params![folder_path])?;
        tx.commit()?;
        Ok(())
    }

    pub fn upsert_local_media(&self, item: &LocalMediaItem) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        let subs_json = serde_json::to_string(&item.external_subtitles)?;
        conn.execute(
            "INSERT INTO local_media (
                file_path, folder_root, anime_title, season_number, episode_number,
                file_size_bytes, poster_path, external_subtitles_json, missing, duplicate_group, updated_at
             ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11)
             ON CONFLICT(file_path) DO UPDATE SET
                anime_title = excluded.anime_title,
                season_number = excluded.season_number,
                episode_number = excluded.episode_number,
                file_size_bytes = excluded.file_size_bytes,
                poster_path = excluded.poster_path,
                external_subtitles_json = excluded.external_subtitles_json,
                missing = excluded.missing,
                duplicate_group = excluded.duplicate_group,
                updated_at = excluded.updated_at",
            params![
                item.file_path,
                item.folder_root,
                item.anime_title,
                item.season_number,
                item.episode_number,
                item.file_size_bytes,
                item.poster_path,
                subs_json,
                if item.missing { 1 } else { 0 },
                item.duplicate_group,
                item.updated_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_local_media(&self) -> DbResult<Vec<LocalMediaItem>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, file_path, folder_root, anime_title, season_number, episode_number,
                    file_size_bytes, poster_path, external_subtitles_json, missing, duplicate_group, updated_at
             FROM local_media ORDER BY anime_title ASC, season_number ASC, episode_number ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            let subs_raw: String = r.get(8)?;
            let external_subtitles: Vec<ExternalSubtitle> = serde_json::from_str(&subs_raw).unwrap_or_default();
            Ok(LocalMediaItem {
                id: r.get(0)?,
                file_path: r.get(1)?,
                folder_root: r.get(2)?,
                anime_title: r.get(3)?,
                season_number: r.get(4)?,
                episode_number: r.get(5)?,
                file_size_bytes: r.get(6)?,
                poster_path: r.get(7)?,
                external_subtitles,
                missing: r.get::<_, i32>(9)? != 0,
                duplicate_group: r.get(10)?,
                updated_at: r.get(11)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn record_search_query(&self, query: &str) -> DbResult<()> {
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(());
        }
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO search_history(query, searched_at) VALUES(?1, ?2)
             ON CONFLICT(query) DO UPDATE SET searched_at = excluded.searched_at",
            params![trimmed, Utc::now().to_rfc3339()],
        )?;
        Ok(())
    }

    pub fn list_search_history(&self, limit: usize) -> DbResult<Vec<String>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare("SELECT query FROM search_history ORDER BY searched_at DESC LIMIT ?1")?;
        let out = stmt.query_map(params![limit as i64], |r| r.get(0))?.collect::<Result<Vec<String>, _>>()?;
        Ok(out)
    }

    pub fn clear_search_history(&self) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM search_history", [])?;
        Ok(())
    }

    pub fn cache_get(&self, key: &str, allow_stale: bool) -> DbResult<Option<String>> {
        let now = Utc::now().timestamp();
        let conn = self.conn.lock().unwrap();
        let row: Option<(String, i64)> = conn
            .query_row(
                "SELECT payload_json, expires_at FROM metadata_cache WHERE cache_key = ?1",
                params![key],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        match row {
            Some((payload, exp)) if allow_stale || exp >= now => Ok(Some(payload)),
            _ => Ok(None),
        }
    }

    pub fn cache_set(&self, key: &str, payload_json: &str, ttl_secs: i64) -> DbResult<()> {
        let exp = Utc::now().timestamp() + ttl_secs;
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO metadata_cache(cache_key, payload_json, expires_at) VALUES(?1,?2,?3)
             ON CONFLICT(cache_key) DO UPDATE SET payload_json = excluded.payload_json, expires_at = excluded.expires_at",
            params![key, payload_json, exp],
        )?;
        // Keep cache bounded to 500 most recently expiring entries
        conn.execute(
            "DELETE FROM metadata_cache WHERE cache_key NOT IN (
                SELECT cache_key FROM metadata_cache ORDER BY expires_at DESC LIMIT 500
             )",
            [],
        )?;
        Ok(())
    }

    pub fn clear_cache(&self) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM metadata_cache", [])?;
        Ok(())
    }

    pub fn upsert_download(&self, item: &DownloadItem) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO downloads (
                id, media_key, title, episode_number, provider_id, source_url,
                quality, audio_language, target_path, status, bytes_downloaded,
                total_bytes, sha256, error, created_at
             ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)
             ON CONFLICT(id) DO UPDATE SET
                status = excluded.status,
                bytes_downloaded = excluded.bytes_downloaded,
                total_bytes = excluded.total_bytes,
                sha256 = excluded.sha256,
                error = excluded.error",
            params![
                item.id,
                item.media_key,
                item.title,
                item.episode_number,
                item.provider_id,
                item.source_url,
                item.quality,
                item.audio_language,
                item.target_path,
                item.status,
                item.bytes_downloaded as i64,
                item.total_bytes.map(|b| b as i64),
                item.sha256,
                item.error,
                item.created_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_downloads(&self) -> DbResult<Vec<DownloadItem>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, media_key, title, episode_number, provider_id, source_url,
                    quality, audio_language, target_path, status, bytes_downloaded,
                    total_bytes, sha256, error, created_at
             FROM downloads ORDER BY created_at DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(DownloadItem {
                id: r.get(0)?,
                media_key: r.get(1)?,
                title: r.get(2)?,
                episode_number: r.get(3)?,
                provider_id: r.get(4)?,
                source_url: r.get(5)?,
                quality: r.get(6)?,
                audio_language: r.get(7)?,
                target_path: r.get(8)?,
                status: r.get(9)?,
                bytes_downloaded: r.get::<_, i64>(10)?.max(0) as u64,
                total_bytes: r.get::<_, Option<i64>>(11)?.map(|v| v.max(0) as u64),
                sha256: r.get(12)?,
                error: r.get(13)?,
                created_at: r.get(14)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn delete_download(&self, id: &str) -> DbResult<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM downloads WHERE id = ?1", params![id])?;
        Ok(())
    }

    pub fn export_backup(&self) -> DbResult<BackupPayload> {
        Ok(BackupPayload {
            schema_version: 1,
            exported_at: Utc::now().to_rfc3339(),
            app_version: env!("CARGO_PKG_VERSION").to_owned(),
            library: self.list_library(None, false)?,
            history: self.list_watch_history(10_000)?,
            collections: self.list_collections()?,
            settings: self.get_settings()?,
        })
    }

    pub fn import_backup(&self, payload: &BackupPayload) -> DbResult<()> {
        if payload.schema_version != 1 {
            return Err(DbError::UnsupportedSchema(payload.schema_version));
        }
        for entry in &payload.library {
            self.upsert_library_entry(entry)?;
        }
        for h in &payload.history {
            self.record_watch_progress(
                &h.media_key,
                &h.title,
                h.cover_url.as_deref(),
                h.episode_number,
                h.episode_title.as_deref(),
                &h.source_kind,
                &h.source_ref,
                h.position_seconds,
                h.duration_seconds,
                h.audio_language.as_deref(),
                h.subtitle_language.as_deref(),
            )?;
        }
        for col in &payload.collections {
            self.upsert_collection(col)?;
        }
        self.save_settings(&payload.settings)?;
        Ok(())
    }

    pub fn export_sync_payload(&self) -> DbResult<SyncPayload> {
        let history = self.list_watch_history(500)?;
        Ok(SyncPayload {
            schema_version: 1,
            exported_at: Utc::now().to_rfc3339(),
            ephemeral_session_id: Uuid::new_v4().to_string(),
            progress_entries: history
                .into_iter()
                .map(|h| SyncProgressEntry {
                    media_key: h.media_key,
                    title: h.title,
                    episode_number: h.episode_number,
                    position_seconds: h.position_seconds,
                    duration_seconds: h.duration_seconds,
                    audio_language: h.audio_language,
                    subtitle_language: h.subtitle_language,
                    updated_at: h.watched_at,
                })
                .collect(),
        })
    }

    /// Merge incoming LAN sync payload using deterministic latest-timestamp-wins conflict resolution.
    pub fn merge_sync_payload(&self, incoming: &SyncPayload) -> DbResult<usize> {
        if incoming.schema_version != 1 {
            return Err(DbError::UnsupportedSchema(incoming.schema_version));
        }
        let mut applied = 0usize;
        for entry in &incoming.progress_entries {
            let existing = self.get_episode_progress(&entry.media_key, entry.episode_number)?;
            let should_apply = match existing {
                None => true,
                Some(ref cur) => entry.updated_at > cur.watched_at,
            };
            if should_apply {
                self.record_watch_progress(
                    &entry.media_key,
                    &entry.title,
                    None,
                    entry.episode_number,
                    None,
                    "sync",
                    &entry.media_key,
                    entry.position_seconds,
                    entry.duration_seconds,
                    entry.audio_language.as_deref(),
                    entry.subtitle_language.as_deref(),
                )?;
                applied += 1;
            }
        }
        Ok(applied)
    }

    pub fn wipe_all_user_data(&self) -> DbResult<()> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        for table in [
            "library_entries",
            "watch_history",
            "collection_items",
            "custom_collections",
            "local_folders",
            "local_media",
            "metadata_cache",
            "search_history",
            "downloads",
            "kv_settings",
        ] {
            tx.execute(&format!("DELETE FROM {table}"), [])?;
        }
        tx.commit()?;
        Ok(())
    }

    fn map_history_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<WatchHistoryEntry> {
        Ok(WatchHistoryEntry {
            id: r.get(0)?,
            media_key: r.get(1)?,
            title: r.get(2)?,
            cover_url: r.get(3)?,
            episode_number: r.get(4)?,
            episode_title: r.get(5)?,
            source_kind: r.get(6)?,
            source_ref: r.get(7)?,
            position_seconds: r.get(8)?,
            duration_seconds: r.get(9)?,
            audio_language: r.get(10)?,
            subtitle_language: r.get(11)?,
            watched_at: r.get(12)?,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn library_history_backup_and_restart_persistence() {
        let tmp = tempfile::tempdir().unwrap();
        let db_path = tmp.path().join("astroanime.db");

        {
            let db = Database::open(&db_path).unwrap();
            db.upsert_library_entry(&LibraryEntry {
                media_key: "anilist:154587".into(),
                anilist_id: Some(154587),
                mal_id: Some(52991),
                title: "Frieren: Beyond Journey's End".into(),
                title_native: Some("葬送のフリーレン".into()),
                title_english: Some("Frieren: Beyond Journey's End".into()),
                cover_url: None,
                status: LibraryStatus::Watching,
                favorite: true,
                progress_episodes: 3,
                total_episodes: Some(28),
                rating: Some(9.5),
                notes: "Masterpiece".into(),
                rewatch_count: 0,
                completed_at: None,
                updated_at: Utc::now().to_rfc3339(),
            })
            .unwrap();

            db.record_watch_progress(
                "anilist:154587",
                "Frieren: Beyond Journey's End",
                None,
                4.0,
                Some("The Land Where Souls Rest"),
                "local",
                "/media/frieren_04.mkv",
                755.0,
                1440.0,
                Some("ja"),
                Some("en"),
            )
            .unwrap();
        }

        // Simulate app restart by reopening DB from disk
        let db2 = Database::open(&db_path).unwrap();
        let watching = db2.list_library(Some(LibraryStatus::Watching), false).unwrap();
        assert_eq!(watching.len(), 1);
        assert!(watching[0].favorite);

        let resume = db2.get_episode_progress("anilist:154587", 4.0).unwrap().unwrap();
        assert!((resume.position_seconds - 755.0).abs() < 0.01);
        assert_eq!(resume.audio_language.as_deref(), Some("ja"));

        let cw = db2.list_continue_watching(10).unwrap();
        assert_eq!(cw.len(), 1);

        // Export & restore into clean DB
        let backup = db2.export_backup().unwrap();
        let db3 = Database::open_in_memory().unwrap();
        db3.import_backup(&backup).unwrap();
        assert_eq!(db3.list_library(None, false).unwrap().len(), 1);
        assert_eq!(db3.list_watch_history(10).unwrap().len(), 1);
    }

    #[test]
    fn sync_payload_conflict_resolution_prefers_newer_timestamp() {
        let db = Database::open_in_memory().unwrap();
        db.record_watch_progress(
            "anilist:1",
            "Cowboy Bebop",
            None,
            1.0,
            None,
            "local",
            "/ep1.mkv",
            120.0,
            1440.0,
            Some("ja"),
            Some("en"),
        )
        .unwrap();

        let incoming = SyncPayload {
            schema_version: 1,
            exported_at: "2099-01-01T00:00:00Z".into(),
            ephemeral_session_id: "test-session".into(),
            progress_entries: vec![SyncProgressEntry {
                media_key: "anilist:1".into(),
                title: "Cowboy Bebop".into(),
                episode_number: 1.0,
                position_seconds: 755.0,
                duration_seconds: 1440.0,
                audio_language: Some("ja".into()),
                subtitle_language: Some("en".into()),
                updated_at: "2099-01-01T00:00:00Z".into(),
            }],
        };

        let applied = db.merge_sync_payload(&incoming).unwrap();
        assert_eq!(applied, 1);
        let prog = db.get_episode_progress("anilist:1", 1.0).unwrap().unwrap();
        assert!((prog.position_seconds - 755.0).abs() < 0.01);
    }
}
