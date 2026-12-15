package io.github.astronyd.astroanime.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import io.github.astronyd.astroanime.core.AudioLanguageNormalizer
import io.github.astronyd.astroanime.core.LocalDiagnostics
import io.github.astronyd.astroanime.core.PlaybackRequest
import okhttp3.OkHttpClient

data class MediaTrackItem(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String?,
    val canonicalLanguage: String?,
    val selected: Boolean,
)

data class AudioHealthReport(
    val hasAudioTrack: Boolean,
    val selectedLanguage: String?,
    val selectedCanonicalLanguage: String?,
    val selectedCodec: String?,
    val channels: Int,
    val sampleRate: Int,
    val availableLanguages: List<String>,
    val mismatchesDesired: Boolean = false,
)

/**
 * Shared AndroidX Media3 ExoPlayer controller used by Mobile, Tablet, and Android TV.
 * Enforces privacy-gated OkHttp data source, audio focus, MediaSession, and track selection.
 */
@OptIn(UnstableApi::class)
class AstroExoController(
    context: Context,
    httpClient: OkHttpClient,
) {
    private val httpFactory = OkHttpDataSource.Factory(httpClient)
    private val dataSourceFactory = DefaultDataSource.Factory(context.applicationContext, httpFactory)
    @Volatile
    private var desiredCanonicalLang: String? = null

    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true, // Automatic audio focus + pause on phone calls / headphone unplug
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    val mediaSession: MediaSession = MediaSession.Builder(context.applicationContext, player)
        .setId("astroAnime-session")
        .build()

    fun load(request: PlaybackRequest) {
        if (request.headers.isNotEmpty()) {
            httpFactory.setDefaultRequestProperties(request.headers)
        } else {
            httpFactory.setDefaultRequestProperties(emptyMap())
        }

        val subtitleConfigs = request.externalSubtitles.map { sub ->
            val mime = when (sub.format.lowercase()) {
                "vtt" -> MimeTypes.TEXT_VTT
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                .setMimeType(mime)
                .setLanguage(sub.language)
                .setLabel(sub.label)
                .build()
        }

        val item = MediaItem.Builder()
            .setUri(Uri.parse(request.uri))
            .setSubtitleConfigurations(subtitleConfigs)
            .build()

        val disableSub = request.preferredSubtitle.equals("no", ignoreCase = true) ||
            request.preferredSubtitle.equals("off", ignoreCase = true)

        desiredCanonicalLang = AudioLanguageNormalizer.normalize(request.preferredAudio)
            ?: AudioLanguageNormalizer.canonicalForMode(request.audioMode)

        val trackParams = player.trackSelectionParameters.buildUpon().apply {
            clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            clearOverridesOfType(C.TRACK_TYPE_TEXT)
            clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            desiredCanonicalLang?.let { setPreferredAudioLanguage(it) }
            if (request.maxVideoHeight != null) {
                setMaxVideoSize(Int.MAX_VALUE, request.maxVideoHeight!!)
            } else {
                clearVideoSizeConstraints()
            }
            if (disableSub) {
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                request.preferredSubtitle?.takeIf { !it.equals("auto", ignoreCase = true) }
                    ?.let { setPreferredTextLanguage(AudioLanguageNormalizer.normalize(it) ?: it) }
            }
        }.build()

        player.trackSelectionParameters = trackParams
        player.volume = 1.0f
        player.playbackParameters = PlaybackParameters(request.playbackSpeed.coerceIn(0.25f, 2.5f))
        player.setMediaItem(item, request.startPositionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = !request.startPaused
        LocalDiagnostics.record(
            "PLAYER_LOAD",
            "source=${request.sourceKind} quality=${request.currentQuality} maxH=${request.maxVideoHeight} desiredAudio=$desiredCanonicalLang sub=${request.preferredSubtitle} demux=${request.isDemuxedMaster}",
        )
    }

    fun updateDesiredAudioLanguage(langCode: String?) {
        desiredCanonicalLang = AudioLanguageNormalizer.normalize(langCode)
    }

    fun setMaxVideoHeight(maxHeight: Int?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (maxHeight != null) {
            builder.setMaxVideoSize(Int.MAX_VALUE, maxHeight)
        } else {
            builder.clearVideoSizeConstraints()
        }
        player.trackSelectionParameters = builder.build()
    }

    fun ensureDesiredAudioApplied(): AudioHealthReport {
        val wanted = desiredCanonicalLang
        val report = inspectAudioHealth()
        if (!report.hasAudioTrack || wanted == null) return report
        if (report.selectedCanonicalLanguage == wanted) return report
        val switched = trySwitchEmbeddedAudio(wanted)
        return if (switched) inspectAudioHealth() else report.copy(mismatchesDesired = report.selectedCanonicalLanguage != null)
    }

    fun inspectAudioHealth(): AudioHealthReport {
        val groups = player.currentTracks.groups
        var hasAudio = false
        var selLang: String? = null
        var selCanon: String? = null
        var selCodec: String? = null
        var selChannels = 0
        var selRate = 0
        val langs = mutableListOf<String>()
        for (i in 0 until groups.size) {
            val g = groups[i]
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (t in 0 until g.length) {
                val fmt = g.getTrackFormat(t)
                if (g.isTrackSupported(t)) hasAudio = true
                val rawOrLabel = fmt.language ?: fmt.label
                AudioLanguageNormalizer.normalize(rawOrLabel)?.let { langs.add(it) }
                    ?: fmt.language?.lowercase()?.let { langs.add(it) }
                if (g.isTrackSelected(t)) {
                    hasAudio = true
                    selLang = fmt.language ?: fmt.label
                    selCanon = AudioLanguageNormalizer.normalize(fmt.language)
                        ?: AudioLanguageNormalizer.normalize(fmt.label)
                    selCodec = fmt.sampleMimeType ?: fmt.codecs
                    selChannels = fmt.channelCount
                    selRate = fmt.sampleRate
                }
            }
        }
        val wanted = desiredCanonicalLang
        val mismatch = wanted != null && selCanon != null && selCanon != wanted
        return AudioHealthReport(
            hasAudioTrack = hasAudio,
            selectedLanguage = selLang,
            selectedCanonicalLanguage = selCanon,
            selectedCodec = selCodec,
            channels = selChannels,
            sampleRate = selRate,
            availableLanguages = langs.distinct(),
            mismatchesDesired = mismatch,
        )
    }

    fun currentRenderedResolutionLabel(): String? {
        val fmt = player.videoFormat ?: return null
        return if (fmt.height > 0) "${fmt.height}p" else null
    }

    /**
     * Attempt instant embedded track switch (zero rebuffering) if an embedded track matches `langCode`.
     * Updates desiredCanonicalLang BEFORE applying override so onTracksChanged never reverts it.
     */
    fun trySwitchEmbeddedAudio(langCode: String): Boolean {
        val wanted = AudioLanguageNormalizer.normalize(langCode) ?: return false
        val tracks = listTracks(C.TRACK_TYPE_AUDIO)
        if (tracks.isEmpty()) return false
        val target = tracks.firstOrNull { tr ->
            val cand = tr.canonicalLanguage ?: AudioLanguageNormalizer.normalize(tr.label) ?: return@firstOrNull false
            cand == wanted
        } ?: return false
        desiredCanonicalLang = wanted
        val groups = player.currentTracks.groups
        if (target.groupIndex !in 0 until groups.size) return false
        val group = groups[target.groupIndex].mediaTrackGroup
        val params = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setPreferredAudioLanguage(target.language ?: wanted)
            .setOverrideForType(TrackSelectionOverride(group, target.trackIndex))
            .build()
        player.trackSelectionParameters = params
        return true
    }

    fun togglePlayPause() {
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekBy(deltaMs: Long) {
        val next = (player.currentPosition + deltaMs).coerceAtLeast(0L)
        player.seekTo(next)
    }

    fun setSpeed(speed: Float) {
        player.playbackParameters = PlaybackParameters(speed.coerceIn(0.25f, 2.5f))
    }

    fun listTracks(trackType: Int): List<MediaTrackItem> {
        val out = mutableListOf<MediaTrackItem>()
        val groups = player.currentTracks.groups
        for (gIdx in 0 until groups.size) {
            val g = groups[gIdx]
            if (g.type != trackType) continue
            for (tIdx in 0 until g.length) {
                val fmt = g.getTrackFormat(tIdx)
                val lang = fmt.language
                val canon = AudioLanguageNormalizer.normalize(lang)
                    ?: AudioLanguageNormalizer.normalize(fmt.label)
                val label = fmt.label ?: lang?.uppercase() ?: "Track ${out.size + 1}"
                out.add(MediaTrackItem(gIdx, tIdx, label, lang, canon, g.isTrackSelected(tIdx)))
            }
        }
        return out
    }

    fun selectTrack(trackType: Int, groupIndex: Int, trackIndex: Int) {
        val groups = player.currentTracks.groups
        if (groupIndex !in 0 until groups.size) return
        val mediaGroup = groups[groupIndex].mediaTrackGroup
        if (trackType == C.TRACK_TYPE_AUDIO && trackIndex in 0 until mediaGroup.length) {
            val fmt = mediaGroup.getFormat(trackIndex)
            desiredCanonicalLang = AudioLanguageNormalizer.normalize(fmt.language)
                ?: AudioLanguageNormalizer.normalize(fmt.label)
                ?: desiredCanonicalLang
        }
        val params = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(trackType, false)
            .setOverrideForType(TrackSelectionOverride(mediaGroup, trackIndex))
            .build()
        player.trackSelectionParameters = params
    }

    fun disableSubtitles() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    fun release() {
        mediaSession.release()
        player.release()
    }

    fun addListener(listener: Player.Listener) = player.addListener(listener)
    fun removeListener(listener: Player.Listener) = player.removeListener(listener)
}
