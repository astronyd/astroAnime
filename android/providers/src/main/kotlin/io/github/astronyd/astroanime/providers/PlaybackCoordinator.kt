package io.github.astronyd.astroanime.providers

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.astronyd.astroanime.core.AnimeSummary
import io.github.astronyd.astroanime.core.AppSettings
import io.github.astronyd.astroanime.core.AudioLanguageNormalizer
import io.github.astronyd.astroanime.core.AudioMode
import io.github.astronyd.astroanime.core.EffectivePlaybackPreferences
import io.github.astronyd.astroanime.core.PerAnimePlaybackPrefs
import io.github.astronyd.astroanime.core.PlaybackRequest
import io.github.astronyd.astroanime.core.PreferenceResolver
import io.github.astronyd.astroanime.core.ProviderEpisode
import io.github.astronyd.astroanime.core.ServerSelectionOutcome
import io.github.astronyd.astroanime.core.SkipActionMode
import io.github.astronyd.astroanime.core.SourceBehavior
import io.github.astronyd.astroanime.database.WatchHistoryEntity

/**
 * Shared Android playback orchestration helpers reused by Mobile, Tablet, and TV.
 * Prevents duplicating preference hierarchy, Quick Play selection, and resume restoration.
 */
object PlaybackCoordinator {
    fun buildPlaybackRequest(
        anime: AnimeSummary,
        episodes: List<ProviderEpisode>,
        targetEpisode: ProviderEpisode,
        resolved: PlayResolveResult.Success,
        prefs: EffectivePlaybackPreferences,
        settings: AppSettings,
        uiLang: String,
        resumeFromMs: Long = 0L,
    ): PlaybackRequest {
        val extraRuTitle = episodes.firstNotNullOfOrNull { it.animeTitleRu }
        val localizedTitle = anime.localizedTitle(uiLang, extraRuTitle)
        val titles = listOfNotNull(anime.titleRomaji, anime.titleEnglish, anime.titleNative) + anime.synonyms
        val speed = if (settings.streaming.rememberSpeed) settings.savedPlaybackSpeed.coerceIn(0.5f, 2.5f) else 1.0f
        return PlaybackRequest(
            mediaKey = "anilist:${anime.id}",
            title = localizedTitle,
            coverUrl = anime.coverUrl,
            episodeNumber = targetEpisode.episodeNumber,
            episodeTitle = targetEpisode.localizedTitle(uiLang),
            sourceKind = resolved.server.providerId,
            uri = resolved.stream.url,
            headers = resolved.stream.headers,
            externalSubtitles = resolved.server.subtitles,
            skipIntervals = resolved.skipIntervals,
            startPositionMs = if (settings.streaming.rememberPosition) resumeFromMs.coerceAtLeast(0L) else 0L,
            preferredAudio = AudioLanguageNormalizer.canonicalForMode(resolved.server.audioMode),
            preferredSubtitle = prefs.preferredSubtitle,
            availableStreams = resolved.server.streams,
            availableServers = (resolved.allServers + resolved.server)
                .distinctBy { "${it.providerId}|${it.serverName}|${it.audioMode}|${it.audioLanguage}|${it.dubStudio.orEmpty()}" },
            activeServerName = resolved.server.serverName,
            currentQuality = resolved.stream.quality,
            maxVideoHeight = resolved.stream.maxHeight,
            isDemuxedMaster = resolved.stream.isDemuxedMaster,
            anilistId = anime.id,
            malId = anime.malId,
            animeTitles = titles,
            seasonYear = anime.seasonYear,
            audioMode = resolved.server.audioMode,
            dubStudio = resolved.server.dubStudio ?: prefs.preferredDubStudio,
            episodes = episodes,
            playbackSpeed = speed,
            strictSourceOnly = prefs.isStrictProviderLock,
            strictProviderId = if (prefs.isStrictProviderLock) prefs.preferredProviderId else null,
            skipOpeningMode = prefs.skipOpeningMode,
            skipEndingMode = prefs.skipEndingMode,
            skipAutoCountdownSeconds = prefs.skipAutoCountdownSeconds,
            autoplayNext = settings.autoplayNext,
            nextEpisodeCountdownSeconds = settings.streaming.nextEpisodeCountdownSeconds,
        )
    }

    fun resumeHistoryRequest(
        entry: WatchHistoryEntity,
        settings: AppSettings,
        episodes: List<ProviderEpisode> = emptyList(),
    ): PlaybackRequest {
        val canon = AudioLanguageNormalizer.normalize(entry.audioLanguage)
        val mode = AudioLanguageNormalizer.modeForCanonical(canon ?: settings.languages.primaryAudio)
        val prefs = PreferenceResolver.resolveEffective(settings, explicitAudioMode = mode)
        val posMs = if (settings.streaming.rememberPosition && settings.streaming.autoResume) {
            (entry.positionSeconds * 1000.0).toLong().coerceAtLeast(0L)
        } else {
            0L
        }
        val speed = if (settings.streaming.rememberSpeed) settings.savedPlaybackSpeed.coerceIn(0.5f, 2.5f) else 1.0f
        return PlaybackRequest(
            mediaKey = entry.mediaKey,
            title = entry.title,
            coverUrl = entry.coverUrl,
            episodeNumber = entry.episodeNumber,
            episodeTitle = entry.episodeTitle,
            sourceKind = entry.sourceKind,
            uri = entry.sourceRef,
            startPositionMs = posMs,
            preferredAudio = AudioLanguageNormalizer.canonicalForMode(mode),
            preferredSubtitle = entry.subtitleLanguage ?: prefs.preferredSubtitle,
            audioMode = mode,
            episodes = episodes,
            playbackSpeed = speed,
            strictSourceOnly = prefs.isStrictProviderLock,
            strictProviderId = if (prefs.isStrictProviderLock) prefs.preferredProviderId else null,
            skipOpeningMode = prefs.skipOpeningMode,
            skipEndingMode = prefs.skipEndingMode,
            skipAutoCountdownSeconds = prefs.skipAutoCountdownSeconds,
            autoplayNext = settings.autoplayNext,
            nextEpisodeCountdownSeconds = settings.streaming.nextEpisodeCountdownSeconds,
        )
    }

    /**
     * Quick Play: selects unfinished episode (>30s and <90% done), advances to next episode if >=90% watched,
     * otherwise starts at first available episode matching preferred audio mode (or Ep 1).
     */
    fun pickQuickPlayTarget(
        animeId: Long,
        episodes: List<ProviderEpisode>,
        history: List<WatchHistoryEntity>,
        preferredMode: AudioMode,
    ): Pair<ProviderEpisode, Long>? {
        if (episodes.isEmpty()) return null
        val mediaKey = "anilist:$animeId"
        val animeHist = history.filter { it.mediaKey == mediaKey }
        val latest = animeHist.firstOrNull()
        if (latest != null) {
            val idx = episodes.indexOfFirst { kotlin.math.abs(it.episodeNumber - latest.episodeNumber) < 0.05 }
            if (idx >= 0) {
                val ratio = if (latest.durationSeconds > 60.0) latest.positionSeconds / latest.durationSeconds else 0.0
                if (ratio >= 0.90 && idx + 1 < episodes.size) {
                    return episodes[idx + 1] to 0L
                }
                val resumeMs = (latest.positionSeconds * 1000.0).toLong().coerceAtLeast(0L)
                return episodes[idx] to resumeMs
            }
        }
        val firstMatch = episodes.firstOrNull { preferredMode in it.availableModes } ?: episodes.first()
        return firstMatch to 0L
    }

    fun withPerAnimeOverride(
        settings: AppSettings,
        anilistId: Long,
        mode: AudioMode,
        providerId: String,
        dubStudio: String?,
        subtitlePref: String?,
        quality: String,
    ): AppSettings {
        val nextPref = PerAnimePlaybackPrefs(
            anilistId = anilistId,
            preferredAudioMode = mode,
            preferredProviderId = providerId,
            preferredDubStudio = dubStudio,
            preferredSubtitle = subtitlePref,
            preferredQuality = quality,
        )
        return settings.copy(perAnimePrefs = settings.perAnimePrefs + (anilistId to nextPref))
    }

    fun withoutPerAnimeOverride(settings: AppSettings, anilistId: Long): AppSettings =
        settings.copy(perAnimePrefs = settings.perAnimePrefs - anilistId)

    fun withGlobalDefaults(
        settings: AppSettings,
        mode: AudioMode,
        providerId: String,
        dubStudio: String?,
        subtitlePref: String?,
        quality: String,
    ): AppSettings {
        val canonAudio = AudioLanguageNormalizer.canonicalForMode(mode)
        return settings.copy(
            languages = settings.languages.copy(
                primaryAudio = canonAudio,
                primarySubtitle = subtitlePref ?: settings.languages.primarySubtitle,
                preferredQuality = quality,
            ),
            streaming = settings.streaming.copy(
                preferredProviderId = providerId,
                preferredDubStudio = dubStudio ?: settings.streaming.preferredDubStudio,
            ),
        )
    }

    fun strictErrorText(outcome: ServerSelectionOutcome, uiLang: String): String {
        return when (outcome) {
            is ServerSelectionOutcome.UnavailableFromPreferredSource -> {
                if (uiLang == "ru") "Серия недоступна на источнике ${outcome.providerId}."
                else "Episode is unavailable from your preferred source (${outcome.providerId})."
            }
            is ServerSelectionOutcome.LanguageUnavailableFromPreferredSource -> {
                if (uiLang == "ru") "Озвучка ${outcome.mode.name} недоступна на источнике ${outcome.providerId}."
                else "${outcome.mode.name} audio is unavailable from your preferred source (${outcome.providerId})."
            }
            is ServerSelectionOutcome.NoCompatibleSource -> {
                if (uiLang == "ru") "Не найден совместимый источник для ${outcome.mode.name}."
                else "No compatible source found for ${outcome.mode.name}."
            }
            is ServerSelectionOutcome.Selected -> ""
        }
    }

    fun isUnmeteredNetwork(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching true
            val net = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(true)
    }
}
