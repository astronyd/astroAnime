package io.github.astronyd.astroanime.core

import kotlinx.serialization.Serializable

@Serializable
enum class LibraryStatus {
    WATCHING,
    COMPLETED,
    PLANNING,
    ON_HOLD,
    DROPPED,
}

@Serializable
enum class AudioMode {
    SUB,
    DUB,
    RU_DUB,
}

@Serializable
data class PrivacyPolicy(
    val offlineMode: Boolean = false,
    val allowMetadata: Boolean = true,
    val allowStreaming: Boolean = true,
    val allowSkipTimes: Boolean = true,
    val allowRemoteArtwork: Boolean = true,
    val allowDownloads: Boolean = true,
    val enabledProviders: Map<String, Boolean> = mapOf(
        "anizone" to true,
        "zoko" to true,
        "aniliberty" to true,
        "animevost" to true,
        "jellyfin" to true,
        "direct_url" to true,
        "local" to true,
    ),
)

@Serializable
enum class PreferredSourcePolicy {
    AUTOMATIC,
    FASTEST,
    MOST_RELIABLE,
    SPECIFIC,
}

@Serializable
enum class SourceBehavior {
    STRICT_ONLY,
    PREFER_WITH_FALLBACK,
    AUTOMATIC_BEST,
    ASK_BEFORE_SWITCH,
}

@Serializable
enum class LanguageFallbackPolicy {
    NEVER_CHANGE,
    ASK_BEFORE_CHANGE,
    USE_SECONDARY,
}

@Serializable
enum class SkipActionMode {
    DISABLED,
    SHOW_BUTTON,
    AUTO_SKIP,
}

@Serializable
data class LanguageSourceOverride(
    val preferredProviderId: String? = null,
    val sourceBehavior: SourceBehavior = SourceBehavior.PREFER_WITH_FALLBACK,
    val preferredSubtitle: String? = null,
    val preferredDubStudio: String? = null,
)

@Serializable
data class PerAnimePlaybackPrefs(
    val anilistId: Long,
    val preferredAudioMode: AudioMode? = null,
    val preferredProviderId: String? = null,
    val preferredDubStudio: String? = null,
    val preferredSubtitle: String? = null,
    val preferredQuality: String? = null,
    val skipOpeningMode: SkipActionMode? = null,
    val skipEndingMode: SkipActionMode? = null,
)

@Serializable
data class StreamingPlaybackPreferences(
    val preferredSourcePolicy: PreferredSourcePolicy = PreferredSourcePolicy.AUTOMATIC,
    val preferredProviderId: String? = null,
    val sourceBehavior: SourceBehavior = SourceBehavior.PREFER_WITH_FALLBACK,
    val languageFallbackPolicy: LanguageFallbackPolicy = LanguageFallbackPolicy.NEVER_CHANGE,
    val preferredDubStudio: String? = null,
    val languageOverrides: Map<String, LanguageSourceOverride> = emptyMap(),
    val skipOpeningMode: SkipActionMode = SkipActionMode.SHOW_BUTTON,
    val skipEndingMode: SkipActionMode = SkipActionMode.SHOW_BUTTON,
    val skipAutoCountdownSeconds: Int = 3,
    val nextEpisodeCountdownSeconds: Int = 10,
    val rememberPosition: Boolean = true,
    val rememberSpeed: Boolean = true,
    val autoResume: Boolean = true,
    val preloadNextEpisode: Boolean = true,
    val preloadWifiOnly: Boolean = false,
    val rememberPerAnime: Boolean = true,
    val enableLocalRanking: Boolean = true,
    val quickPlayEnabled: Boolean = true,
    val askAudioEveryTime: Boolean = false,
)

enum class ErrorCategory {
    PROVIDER_UNAVAILABLE,
    REQUESTED_AUDIO_UNAVAILABLE,
    REQUESTED_STUDIO_UNAVAILABLE,
    NO_COMPATIBLE_SOURCE,
    EPISODE_NOT_AIRED,
    NETWORK_TIMEOUT,
    PLAYBACK_INIT_FAILED,
    UNSUPPORTED_CODEC,
    INVALID_RESPONSE,
    SOURCE_EXPIRED,
    OFFLINE_MODE,
}

@Serializable
data class SubtitleStyleConfig(
    val fontSizeSp: Float = 20f,
    val textColorHex: String = "#FFFFFF",
    val outlineColorHex: String = "#000000",
    val backgroundOpacity: Float = 0f,
    val timingOffsetMs: Long = 0L,
)

@Serializable
data class LanguagePreferences(
    val uiLanguage: String = "en",
    val primaryAudio: String = "ja",
    val primarySubtitle: String = "en",
    val secondaryAudio: String = "en",
    val alternativeAudio: String = "ru",
    val preferredQuality: String = "1080p",
    val autoFallback: Boolean = true,
)

@Serializable
enum class TvDensity {
    COMPACT,
    STANDARD,
    COMFORTABLE,
}

@Serializable
data class AppSettings(
    val privacy: PrivacyPolicy = PrivacyPolicy(),
    val languages: LanguagePreferences = LanguagePreferences(),
    val subtitles: SubtitleStyleConfig = SubtitleStyleConfig(),
    val streaming: StreamingPlaybackPreferences = StreamingPlaybackPreferences(),
    val perAnimePrefs: Map<Long, PerAnimePlaybackPrefs> = emptyMap(),
    val tvDensity: TvDensity = TvDensity.COMPACT,
    val autoplayNext: Boolean = true,
    val skipIntervalSeconds: Int = 10,
    val reducedMotion: Boolean = false,
    val languageLearningMode: Boolean = false,
    val savedPlaybackSpeed: Float = 1.0f,
    val jellyfinServerUrl: String? = null,
    val jellyfinUsername: String? = null,
    val jellyfinUserId: String? = null,
)

@Serializable
data class AnimeSummary(
    val id: Long,
    val malId: Long? = null,
    val titleRomaji: String,
    val titleEnglish: String? = null,
    val titleNative: String? = null,
    val titleRu: String? = null,
    val synonyms: List<String> = emptyList(),
    val coverUrl: String? = null,
    val bannerUrl: String? = null,
    val format: String? = null,
    val status: String? = null,
    val episodes: Int? = null,
    val season: String? = null,
    val seasonYear: Int? = null,
    val averageScore: Int? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
) {
    val displayTitle: String get() = titleEnglish?.takeIf { it.isNotBlank() } ?: titleRomaji

    fun localizedTitle(uiLang: String, extraRu: String? = null): String {
        if (uiLang == "ru") {
            return extraRu?.takeIf { it.isNotBlank() }
                ?: titleRu?.takeIf { it.isNotBlank() }
                ?: displayTitle
        }
        return displayTitle
    }
}

@Serializable
data class EpisodeStream(
    val url: String,
    val format: String,
    val quality: String,
    val height: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val isDemuxedMaster: Boolean = false,
    val maxHeight: Int? = null,
)

@Serializable
data class ExternalSubtitle(
    val url: String,
    val label: String,
    val language: String,
    val format: String,
)

@Serializable
data class SkipInterval(
    val kind: String,
    val startSeconds: Double,
    val endSeconds: Double,
)

@Serializable
data class ResolvedServer(
    val providerId: String,
    val providerName: String,
    val serverName: String,
    val audioMode: AudioMode,
    val audioLanguage: String,
    val dubStudio: String? = null,
    val streams: List<EpisodeStream>,
    val subtitles: List<ExternalSubtitle> = emptyList(),
    val skipIntervals: List<SkipInterval> = emptyList(),
    val downloadable: Boolean = false,
    val streamFormat: String = "HLS",
    val availableLanguages: List<String> = emptyList(),
    val availableQualities: List<String> = emptyList(),
)

@Serializable
data class ProviderEpisode(
    val providerId: String,
    val releaseId: String,
    val episodeNumber: Double,
    val title: String? = null,
    val titleEn: String? = null,
    val titleRu: String? = null,
    val animeTitleRu: String? = null,
    val durationSeconds: Double? = null,
    val availableModes: List<AudioMode>,
    val dubStudios: List<String> = emptyList(),
    val servers: List<ResolvedServer>,
) {
    fun localizedTitle(uiLang: String): String {
        val epNum = episodeNumber.toInt()
        return if (uiLang == "ru") {
            titleRu?.takeIf { it.isNotBlank() } ?: "Серия $epNum"
        } else {
            titleEn?.takeIf { it.isNotBlank() } ?: "Episode $epNum"
        }
    }
}

@Serializable
data class PlaybackRequest(
    val mediaKey: String,
    val title: String,
    val coverUrl: String? = null,
    val episodeNumber: Double = 1.0,
    val episodeTitle: String? = null,
    val sourceKind: String,
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
    val externalSubtitles: List<ExternalSubtitle> = emptyList(),
    val skipIntervals: List<SkipInterval> = emptyList(),
    val startPositionMs: Long = 0L,
    val preferredAudio: String? = "ja",
    val preferredSubtitle: String? = "en",
    val availableStreams: List<EpisodeStream> = emptyList(),
    val availableServers: List<ResolvedServer> = emptyList(),
    val activeServerName: String? = null,
    val currentQuality: String = "auto",
    val maxVideoHeight: Int? = null,
    val isDemuxedMaster: Boolean = false,
    val anilistId: Long? = null,
    val malId: Long? = null,
    val animeTitles: List<String> = emptyList(),
    val seasonYear: Int? = null,
    val audioMode: AudioMode = AudioMode.SUB,
    val dubStudio: String? = null,
    val episodes: List<ProviderEpisode> = emptyList(),
    val startPaused: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val aspectRatioMode: String = "fit",
    val strictSourceOnly: Boolean = false,
    val strictProviderId: String? = null,
    val skipOpeningMode: SkipActionMode = SkipActionMode.SHOW_BUTTON,
    val skipEndingMode: SkipActionMode = SkipActionMode.SHOW_BUTTON,
    val skipAutoCountdownSeconds: Int = 3,
    val autoplayNext: Boolean = true,
    val nextEpisodeCountdownSeconds: Int = 10,
) {
    /** Key identifying the underlying media asset, independent of track/UI state toggles. */
    fun streamReloadKey(): String = "$mediaKey|$episodeNumber|$sourceKind|$uri"
}

sealed class ResolutionState<out T> {
    data object Idle : ResolutionState<Nothing>()
    data object LoadingMetadata : ResolutionState<Nothing>()
    data class ResolvingSources(val stage: String = "") : ResolutionState<Nothing>()
    data class Ready<T>(val data: T) : ResolutionState<T>()
    data class Unreleased(val releaseInfo: String? = null) : ResolutionState<Nothing>()
    data object NoEpisodes : ResolutionState<Nothing>()
    data class NoCompatibleSource(val requestedLanguage: String) : ResolutionState<Nothing>()
    data object Offline : ResolutionState<Nothing>()
    data class Timeout(val message: String) : ResolutionState<Nothing>()
    data class RecoverableError(val message: String, val diagnosticSummary: String? = null) : ResolutionState<Nothing>()
}

fun formatPlaybackTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hrs > 0L) {
        "%d:%02d:%02d".format(hrs, mins, secs)
    } else {
        "%02d:%02d".format(mins, secs)
    }
}

@Serializable
data class SyncProgressEntry(
    val mediaKey: String,
    val title: String,
    val episodeNumber: Double,
    val positionSeconds: Double,
    val durationSeconds: Double,
    val audioLanguage: String? = null,
    val subtitleLanguage: String? = null,
    val updatedAt: String,
)

@Serializable
data class SyncPayload(
    val schemaVersion: Int = 1,
    val exportedAt: String,
    val ephemeralSessionId: String,
    val progressEntries: List<SyncProgressEntry>,
)

@Serializable
data class AstroBackupLibraryItem(
    val mediaKey: String,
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
    val updatedAt: String,
)

@Serializable
data class AstroBackupHistoryItem(
    val mediaKey: String,
    val episodeNumber: Double,
    val title: String,
    val coverUrl: String? = null,
    val episodeTitle: String? = null,
    val sourceKind: String,
    val sourceRef: String = "",
    val positionSeconds: Double,
    val durationSeconds: Double,
    val audioLanguage: String? = null,
    val subtitleLanguage: String? = null,
    val watchedAt: String,
)

@Serializable
data class AstroBackupPayload(
    val schemaVersion: Int = CURRENT_BACKUP_SCHEMA,
    val appVersion: String,
    val exportedAt: String,
    val library: List<AstroBackupLibraryItem> = emptyList(),
    val watchHistory: List<AstroBackupHistoryItem> = emptyList(),
    val settings: AppSettings = AppSettings(),
) {
    companion object {
        const val CURRENT_BACKUP_SCHEMA = 1
        const val MAX_BACKUP_BYTES = 10 * 1024 * 1024

        fun sanitizeSourceRef(sourceKind: String, sourceRef: String): String {
            if (sourceKind.equals("local", ignoreCase = true) || sourceKind.equals("saf", ignoreCase = true)) {
                return sourceRef
            }
            // Never export remote signed stream URLs or embedded query tokens
            return ""
        }

        fun sanitizeSettingsForExport(s: AppSettings): AppSettings =
            s.copy(
                jellyfinServerUrl = null,
                jellyfinUsername = null,
                jellyfinUserId = null,
            )
    }
}

data class BackupRestoreResult(
    val libraryRestored: Int,
    val historyRestored: Int,
    val settingsRestored: Boolean,
)

object CreatorBranding {
    const val SIGNATURE_PREFIX = "Made with "
    const val HEART = "❤️"
    const val SIGNATURE_MIDDLE = " by "
    const val CREATOR_NAME = "Justin"
    const val FULL_SIGNATURE = "Made with ❤️ by Justin"
    const val GITHUB_URL = "https://github.com/astronyd"
    const val APP_NAME = "astroAnime"
    const val APP_VERSION = "0.1.4"
}
