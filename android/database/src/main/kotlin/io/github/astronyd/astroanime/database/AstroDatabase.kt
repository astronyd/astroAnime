package io.github.astronyd.astroanime.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import io.github.astronyd.astroanime.core.AppSettings
import io.github.astronyd.astroanime.core.AstroBackupHistoryItem
import io.github.astronyd.astroanime.core.AstroBackupLibraryItem
import io.github.astronyd.astroanime.core.AstroBackupPayload
import io.github.astronyd.astroanime.core.BackupRestoreResult
import io.github.astronyd.astroanime.core.CreatorBranding
import io.github.astronyd.astroanime.core.LibraryStatus
import io.github.astronyd.astroanime.core.SyncPayload
import io.github.astronyd.astroanime.core.SyncProgressEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID

@Entity(tableName = "library_entries")
data class LibraryEntity(
    @PrimaryKey val mediaKey: String,
    val anilistId: Long? = null,
    val malId: Long? = null,
    val title: String,
    val coverUrl: String? = null,
    val status: String = "WATCHING",
    val favorite: Boolean = false,
    val progressEpisodes: Int = 0,
    val totalEpisodes: Int? = null,
    val rating: Double? = null,
    val notes: String = "",
    val rewatchCount: Int = 0,
    val updatedAt: String = Instant.now().toString(),
)

@Entity(tableName = "watch_history", primaryKeys = ["mediaKey", "episodeNumber"])
data class WatchHistoryEntity(
    val mediaKey: String,
    val episodeNumber: Double,
    val title: String,
    val coverUrl: String? = null,
    val episodeTitle: String? = null,
    val sourceKind: String,
    val sourceRef: String,
    val positionSeconds: Double,
    val durationSeconds: Double,
    val audioLanguage: String? = null,
    val subtitleLanguage: String? = null,
    val watchedAt: String = Instant.now().toString(),
)

@Entity(tableName = "metadata_cache")
data class MetadataCacheEntity(
    @PrimaryKey val cacheKey: String,
    val payloadJson: String,
    val expiresAtEpochSec: Long,
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey val query: String,
    val searchedAt: String = Instant.now().toString(),
)

@Entity(tableName = "kv_settings")
data class KvSettingEntity(
    @PrimaryKey val key: String,
    val valueJson: String,
)

@Dao
interface AstroDao {
    @Query("SELECT * FROM library_entries ORDER BY updatedAt DESC")
    fun observeLibrary(): Flow<List<LibraryEntity>>

    @Query("SELECT * FROM library_entries ORDER BY updatedAt DESC")
    suspend fun listLibrary(): List<LibraryEntity>

    @Query("SELECT * FROM library_entries WHERE favorite = 1 ORDER BY updatedAt DESC")
    fun observeFavorites(): Flow<List<LibraryEntity>>

    @Query("SELECT * FROM library_entries WHERE status = :status ORDER BY updatedAt DESC")
    suspend fun getLibraryByStatus(status: String): List<LibraryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLibrary(entry: LibraryEntity)

    @Query("DELETE FROM library_entries WHERE mediaKey = :mediaKey")
    suspend fun deleteLibrary(mediaKey: String)

    @Query("SELECT * FROM watch_history ORDER BY watchedAt DESC LIMIT :limit")
    fun observeHistory(limit: Int = 50): Flow<List<WatchHistoryEntity>>

    @Query("SELECT * FROM watch_history ORDER BY watchedAt DESC LIMIT :limit")
    suspend fun listHistory(limit: Int = 50): List<WatchHistoryEntity>

    @Query("SELECT * FROM watch_history WHERE mediaKey = :mediaKey AND episodeNumber = :ep LIMIT 1")
    suspend fun getProgress(mediaKey: String, ep: Double): WatchHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistory(entry: WatchHistoryEntity)

    @Query("DELETE FROM watch_history")
    suspend fun clearHistory()

    @Query("SELECT * FROM metadata_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun getCache(key: String): MetadataCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCache(entry: MetadataCacheEntity)

    @Query("DELETE FROM metadata_cache")
    suspend fun clearCache()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun recordSearch(entry: SearchHistoryEntity)

    @Query("SELECT `query` FROM search_history ORDER BY searchedAt DESC LIMIT 20")
    suspend fun listSearchHistory(): List<String>

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()

    @Query("SELECT valueJson FROM kv_settings WHERE `key` = 'app_settings' LIMIT 1")
    suspend fun getRawSettings(): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRawSetting(entry: KvSettingEntity)

    @Query("DELETE FROM library_entries")
    suspend fun wipeLibrary()

    @Query("DELETE FROM kv_settings")
    suspend fun wipeSettings()
}

@Database(
    entities = [
        LibraryEntity::class,
        WatchHistoryEntity::class,
        MetadataCacheEntity::class,
        SearchHistoryEntity::class,
        KvSettingEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AstroDatabase : RoomDatabase() {
    abstract fun dao(): AstroDao

    companion object {
        @Volatile
        private var INSTANCE: AstroDatabase? = null

        fun getInstance(context: Context): AstroDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AstroDatabase::class.java,
                    "astroanime.db",
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
        }
    }
}

class AstroRepository(private val db: AstroDatabase) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val dao: AstroDao get() = db.dao()

    suspend fun loadSettings(): AppSettings {
        val raw = dao.getRawSettings() ?: return AppSettings()
        return runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
    }

    suspend fun saveSettings(settings: AppSettings) {
        dao.putRawSetting(KvSettingEntity("app_settings", json.encodeToString(settings)))
    }

    suspend fun exportSyncJson(): String {
        val history = dao.listHistory(250)
        val payload = SyncPayload(
            schemaVersion = 1,
            exportedAt = Instant.now().toString(),
            ephemeralSessionId = UUID.randomUUID().toString(),
            progressEntries = history.map {
                SyncProgressEntry(
                    mediaKey = it.mediaKey,
                    title = it.title,
                    episodeNumber = it.episodeNumber,
                    positionSeconds = it.positionSeconds,
                    durationSeconds = it.durationSeconds,
                    audioLanguage = it.audioLanguage,
                    subtitleLanguage = it.subtitleLanguage,
                    updatedAt = it.watchedAt,
                )
            },
        )
        return json.encodeToString(payload)
    }

    suspend fun exportBackupJson(appVersion: String = CreatorBranding.APP_VERSION): String =
        exportBackupJsonFromDao(dao, appVersion)

    suspend fun importBackupJson(rawJson: String): BackupRestoreResult =
        importBackupJsonIntoDao(dao, rawJson) { block -> db.withTransaction { block() } }

    suspend fun wipeAllData() {
        dao.wipeLibrary()
        dao.clearHistory()
        dao.clearCache()
        dao.clearSearchHistory()
        dao.wipeSettings()
    }

    companion object {
        private val backupJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        suspend fun exportBackupJsonFromDao(
            dao: AstroDao,
            appVersion: String = CreatorBranding.APP_VERSION,
        ): String {
            val libs = dao.listLibrary()
            val history = dao.listHistory(500)
            val currentSettings = dao.getRawSettings()?.let {
                runCatching { backupJson.decodeFromString<AppSettings>(it) }.getOrNull()
            } ?: AppSettings()
            val settings = AstroBackupPayload.sanitizeSettingsForExport(currentSettings)
            val payload = AstroBackupPayload(
                schemaVersion = AstroBackupPayload.CURRENT_BACKUP_SCHEMA,
                appVersion = appVersion,
                exportedAt = Instant.now().toString(),
                library = libs.map {
                    AstroBackupLibraryItem(
                        mediaKey = it.mediaKey,
                        anilistId = it.anilistId,
                        malId = it.malId,
                        title = it.title,
                        coverUrl = it.coverUrl,
                        status = it.status,
                        favorite = it.favorite,
                        progressEpisodes = it.progressEpisodes,
                        totalEpisodes = it.totalEpisodes,
                        rating = it.rating,
                        notes = it.notes,
                        rewatchCount = it.rewatchCount,
                        updatedAt = it.updatedAt,
                    )
                },
                watchHistory = history.map {
                    AstroBackupHistoryItem(
                        mediaKey = it.mediaKey,
                        episodeNumber = it.episodeNumber,
                        title = it.title,
                        coverUrl = it.coverUrl,
                        episodeTitle = it.episodeTitle,
                        sourceKind = it.sourceKind,
                        sourceRef = AstroBackupPayload.sanitizeSourceRef(it.sourceKind, it.sourceRef),
                        positionSeconds = it.positionSeconds,
                        durationSeconds = it.durationSeconds,
                        audioLanguage = it.audioLanguage,
                        subtitleLanguage = it.subtitleLanguage,
                        watchedAt = it.watchedAt,
                    )
                },
                settings = settings,
            )
            return backupJson.encodeToString(payload)
        }

        suspend fun importBackupJsonIntoDao(
            dao: AstroDao,
            rawJson: String,
            runInTx: suspend (suspend () -> Unit) -> Unit = { it() },
        ): BackupRestoreResult {
            require(rawJson.toByteArray(Charsets.UTF_8).size <= AstroBackupPayload.MAX_BACKUP_BYTES) {
                "Backup file exceeds maximum supported size"
            }
            val payload = backupJson.decodeFromString<AstroBackupPayload>(rawJson)
            require(payload.schemaVersion == AstroBackupPayload.CURRENT_BACKUP_SCHEMA) {
                "Unsupported backup schema version: ${payload.schemaVersion}"
            }
            payload.library.forEach { item ->
                require(item.mediaKey.isNotBlank() && item.title.isNotBlank()) {
                    "Invalid library entry in backup"
                }
                require(runCatching { LibraryStatus.valueOf(item.status) }.isSuccess) {
                    "Invalid library status: ${item.status}"
                }
            }
            payload.watchHistory.forEach { h ->
                require(h.mediaKey.isNotBlank() && h.title.isNotBlank()) {
                    "Invalid watch history entry in backup"
                }
                require(h.episodeNumber >= 0.0 && h.positionSeconds >= 0.0 && h.durationSeconds >= 0.0) {
                    "Negative timestamp in watch history backup"
                }
            }

            val currentSettings = dao.getRawSettings()?.let {
                runCatching { backupJson.decodeFromString<AppSettings>(it) }.getOrNull()
            } ?: AppSettings()
            // Never overwrite local Jellyfin connection identity from backup JSON
            val sanitizedSettings = payload.settings.copy(
                jellyfinServerUrl = currentSettings.jellyfinServerUrl,
                jellyfinUsername = currentSettings.jellyfinUsername,
                jellyfinUserId = currentSettings.jellyfinUserId,
            )

            runInTx {
                payload.library.forEach { item ->
                    dao.upsertLibrary(
                        LibraryEntity(
                            mediaKey = item.mediaKey,
                            anilistId = item.anilistId,
                            malId = item.malId,
                            title = item.title,
                            coverUrl = item.coverUrl,
                            status = item.status,
                            favorite = item.favorite,
                            progressEpisodes = item.progressEpisodes.coerceAtLeast(0),
                            totalEpisodes = item.totalEpisodes,
                            rating = item.rating,
                            notes = item.notes,
                            rewatchCount = item.rewatchCount.coerceAtLeast(0),
                            updatedAt = item.updatedAt.ifBlank { Instant.now().toString() },
                        ),
                    )
                }
                payload.watchHistory.forEach { h ->
                    dao.upsertHistory(
                        WatchHistoryEntity(
                            mediaKey = h.mediaKey,
                            episodeNumber = h.episodeNumber,
                            title = h.title,
                            coverUrl = h.coverUrl,
                            episodeTitle = h.episodeTitle,
                            sourceKind = h.sourceKind,
                            sourceRef = AstroBackupPayload.sanitizeSourceRef(h.sourceKind, h.sourceRef),
                            positionSeconds = h.positionSeconds,
                            durationSeconds = h.durationSeconds,
                            audioLanguage = h.audioLanguage,
                            subtitleLanguage = h.subtitleLanguage,
                            watchedAt = h.watchedAt.ifBlank { Instant.now().toString() },
                        ),
                    )
                }
                dao.putRawSetting(
                    KvSettingEntity("app_settings", backupJson.encodeToString(sanitizedSettings)),
                )
            }
            return BackupRestoreResult(
                libraryRestored = payload.library.size,
                historyRestored = payload.watchHistory.size,
                settingsRestored = true,
            )
        }
    }
}
