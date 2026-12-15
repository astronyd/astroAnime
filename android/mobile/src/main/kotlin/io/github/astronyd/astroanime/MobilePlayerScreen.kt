package io.github.astronyd.astroanime

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.github.astronyd.astroanime.core.AstroStrings
import io.github.astronyd.astroanime.core.AudioLanguageNormalizer
import io.github.astronyd.astroanime.core.AudioMode
import io.github.astronyd.astroanime.core.EpisodeStream
import io.github.astronyd.astroanime.core.LocalDiagnostics
import io.github.astronyd.astroanime.core.PlaybackRequest
import io.github.astronyd.astroanime.core.ProviderEpisode
import io.github.astronyd.astroanime.core.ResolvedServer
import io.github.astronyd.astroanime.core.SkipActionMode
import io.github.astronyd.astroanime.core.SkipInterval
import io.github.astronyd.astroanime.core.formatPlaybackTime
import io.github.astronyd.astroanime.designsystem.AstroPalette
import io.github.astronyd.astroanime.player.AstroExoController
import io.github.astronyd.astroanime.player.AudioHealthReport
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

/**
 * Touch-first Media3 ExoPlayer screen for Android phones and tablets:
 * - Zero-reload embedded track switching + strict canonical audio verification
 * - Sources, Audio, Subtitles, Quality (with actual rendered resolution), Episodes & Preference actions
 * - Full OP/ED skipping (Disabled / Button / Auto-Skip + Undo + post-credit safe)
 * - Next-episode preload & countdown overlay
 */
@kotlin.OptIn(ExperimentalLayoutApi::class)
@AndroidOptIn(UnstableApi::class)
@Composable
fun MobilePlayerScreen(
    request: PlaybackRequest,
    lang: String,
    http: OkHttpClient,
    switchingAudio: Boolean,
    playerNotice: String?,
    hasAnimeOverride: Boolean,
    unavailablePrompt: Pair<ProviderEpisode, AudioMode>?,
    onDismissUnavailable: () -> Unit,
    onPickEpisodeWithMode: (ProviderEpisode, AudioMode) -> Unit,
    onSelectServer: (ResolvedServer, positionMs: Long, paused: Boolean, speed: Float, subPref: String?) -> Unit,
    onRefreshSources: () -> Unit,
    onSelectQuality: (EpisodeStream, positionMs: Long, paused: Boolean, speed: Float, subPref: String?) -> Unit,
    onEmbeddedAudioSelected: (AudioMode, String) -> Unit,
    onSelectAudioMode: (AudioMode, studio: String?, positionMs: Long, paused: Boolean, speed: Float, subPref: String?) -> Unit,
    onStepEpisode: (Int) -> Unit,
    onPreloadNextEpisode: (ProviderEpisode) -> Unit,
    onRememberAudioLang: (String) -> Unit,
    onRememberSubtitleLang: (String) -> Unit,
    onRememberSpeed: (Float) -> Unit,
    onRememberForAnime: (AudioMode, String, String?, String?, String) -> Unit,
    onSetAsGlobalDefault: (AudioMode, String, String?, String?, String) -> Unit,
    onResetAnimeOverride: () -> Unit,
    onStreamError: (positionMs: Long) -> Unit,
    onSaveProgress: (positionMs: Long, durationMs: Long) -> Unit,
    onRequestPip: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val controller = remember { AstroExoController(context, http) }
    var isPlaying by remember { mutableStateOf(!request.startPaused) }
    var isBuffering by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(request.startPositionMs) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var controlsVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var activeDrawer by remember { mutableStateOf("none") }
    var speed by remember { mutableFloatStateOf(request.playbackSpeed) }
    var aspectMode by remember { mutableStateOf(request.aspectRatioMode) }
    var subFontSp by remember { mutableFloatStateOf(20f) }
    var activeQualityLabel by remember(request.streamReloadKey()) { mutableStateOf(request.currentQuality) }
    var renderedRes by remember(request.streamReloadKey()) { mutableStateOf<String?>(null) }
    var trackTick by remember { mutableIntStateOf(0) }
    var audioHealth by remember { mutableStateOf<AudioHealthReport?>(null) }
    var audioWarning by remember(request.streamReloadKey()) { mutableStateOf<String?>(null) }
    var gestureToast by remember { mutableStateOf<String?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    // OP/ED skip & Next Episode state scoped per streamReloadKey
    val skippedWindowKeys = remember(request.streamReloadKey()) { mutableSetOf<String>() }
    var autoSkipCountdownSec by remember(request.streamReloadKey()) { mutableStateOf<Pair<SkipInterval, Int>?>(null) }
    var undoSkipState by remember(request.streamReloadKey()) { mutableStateOf<Pair<SkipInterval, Long>?>(null) }
    var preloadedNextEp by remember(request.streamReloadKey()) { mutableStateOf(false) }
    var nextEpCancelled by remember(request.streamReloadKey()) { mutableStateOf(false) }
    var nextEpCountdownSec by remember(request.streamReloadKey()) { mutableStateOf<Int?>(null) }

    BackHandler {
        when {
            unavailablePrompt != null -> onDismissUnavailable()
            activeDrawer != "none" -> activeDrawer = "none"
            else -> onClose()
        }
    }

    // Only reload ExoPlayer MediaItem when URL/episode/source actually changes (NOT on embedded track label updates)
    LaunchedEffect(request.streamReloadKey()) {
        isBuffering = true
        audioWarning = null
        controller.load(request)
    }

    LaunchedEffect(subFontSp, playerViewRef) {
        playerViewRef?.subtitleView?.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, subFontSp)
    }

    DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val report = controller.ensureDesiredAudioApplied()
                audioHealth = report
                renderedRes = controller.currentRenderedResolutionLabel()
                audioWarning = when {
                    !report.hasAudioTrack && controller.player.playbackState == Player.STATE_READY -> {
                        LocalDiagnostics.record("AUDIO_SILENT", "Ready stream has 0 audio tracks (${request.sourceKind})")
                        if (request.audioMode == AudioMode.DUB) AstroStrings.get(lang, "player.eng_audio_unavailable")
                        else AstroStrings.get(lang, "player.no_audio_track")
                    }
                    report.mismatchesDesired && controller.player.playbackState == Player.STATE_READY -> {
                        "Requested ${request.audioMode.name} unavailable on source (playing ${report.selectedCanonicalLanguage?.uppercase() ?: "?"})"
                    }
                    else -> null
                }
                trackTick++
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    durationMs = controller.player.duration.coerceAtLeast(0L)
                    renderedRes = controller.currentRenderedResolutionLabel()
                    val report = controller.ensureDesiredAudioApplied()
                    audioHealth = report
                    audioWarning = when {
                        !report.hasAudioTrack -> {
                            LocalDiagnostics.record("AUDIO_SILENT", "Zero audio tracks on STATE_READY (${request.sourceKind})")
                            if (request.audioMode == AudioMode.DUB) AstroStrings.get(lang, "player.eng_audio_unavailable")
                            else AstroStrings.get(lang, "player.no_audio_track")
                        }
                        report.mismatchesDesired -> {
                            "Requested ${request.audioMode.name} unavailable on source (playing ${report.selectedCanonicalLanguage?.uppercase() ?: "?"})"
                        }
                        else -> null
                    }
                    trackTick++
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                LocalDiagnostics.record("PLAYER_ERROR", "${error.errorCodeName}: ${error.message}")
                onStreamError(controller.player.currentPosition.coerceAtLeast(0L))
            }
        }
        controller.addListener(listener)
        onDispose {
            controller.removeListener(listener)
            onSaveProgress(controller.player.currentPosition, controller.player.duration.coerceAtLeast(0L))
            controller.release()
        }
    }

    val currentEp = request.episodes.firstOrNull { kotlin.math.abs(it.episodeNumber - request.episodeNumber) < 0.05 }
    val currentEpIdx = request.episodes.indexOfFirst { kotlin.math.abs(it.episodeNumber - request.episodeNumber) < 0.05 }
    val hasPrev = currentEpIdx > 0
    val hasNext = currentEpIdx >= 0 && currentEpIdx < request.episodes.lastIndex
    val nextEp = if (hasNext) request.episodes[currentEpIdx + 1] else null

    LaunchedEffect(controller, request.streamReloadKey()) {
        var tick = 0
        while (true) {
            isPlaying = controller.player.isPlaying
            positionMs = controller.player.currentPosition.coerceAtLeast(0L)
            durationMs = controller.player.duration.coerceAtLeast(0L)
            renderedRes = controller.currentRenderedResolutionLabel()

            // Preload next episode metadata/stream cleanly near end (<= 25s left)
            if (nextEp != null && !preloadedNextEp && durationMs > 60_000L && durationMs - positionMs <= 25_000L) {
                preloadedNextEp = true
                onPreloadNextEpisode(nextEp)
            }

            // Save progress every ~5s
            if (tick % 10 == 0 && positionMs > 1000L) {
                onSaveProgress(positionMs, durationMs)
            }

            // Next-episode countdown near end of playback or STATE_ENDED
            val ended = controller.player.playbackState == Player.STATE_ENDED
            val inNextWindow = nextEp != null && request.autoplayNext && !nextEpCancelled &&
                ((durationMs > 60_000L && durationMs - positionMs <= request.nextEpisodeCountdownSeconds * 1000L) || ended)
            if (inNextWindow) {
                val remSec = if (ended) 0 else ((durationMs - positionMs) / 1000L).toInt().coerceAtLeast(0)
                nextEpCountdownSec = remSec
                if (ended) {
                    delay(900)
                    if (!nextEpCancelled) onStepEpisode(1)
                }
            } else {
                nextEpCountdownSec = null
            }

            tick++
            delay(500)
        }
    }

    // Active Skip Interval check & Auto-Skip handler (never loops or skips post-credits)
    val activeSkip = request.skipIntervals.firstOrNull { iv ->
        val sec = positionMs / 1000.0
        val durOk = durationMs <= 0L || iv.endSeconds <= (durationMs / 1000.0) + 1.0
        durOk && sec >= iv.startSeconds && sec < iv.endSeconds - 1.2
    }

    LaunchedEffect(activeSkip, positionMs / 1000L) {
        if (activeSkip == null) {
            autoSkipCountdownSec = null
            return@LaunchedEffect
        }
        val mode = when (activeSkip.kind) {
            "op" -> request.skipOpeningMode
            "ed" -> request.skipEndingMode
            else -> SkipActionMode.SHOW_BUTTON
        }
        val ivKey = "${activeSkip.kind}:${activeSkip.startSeconds.toInt()}"
        if (mode == SkipActionMode.AUTO_SKIP && !skippedWindowKeys.contains(ivKey)) {
            val existing = autoSkipCountdownSec
            if (existing == null || existing.first != activeSkip) {
                for (c in request.skipAutoCountdownSeconds downTo 1) {
                    autoSkipCountdownSec = activeSkip to c
                    delay(1000)
                    if (skippedWindowKeys.contains(ivKey)) return@LaunchedEffect
                }
                val oldPos = controller.player.currentPosition.coerceAtLeast(0L)
                skippedWindowKeys.add(ivKey)
                autoSkipCountdownSec = null
                undoSkipState = activeSkip to oldPos
                controller.player.seekTo((activeSkip.endSeconds * 1000).toLong())
            }
        }
    }

    LaunchedEffect(undoSkipState) {
        if (undoSkipState != null) {
            delay(5000)
            undoSkipState = null
        }
    }

    LaunchedEffect(controlsVisible, isPlaying, activeDrawer, locked) {
        if (controlsVisible && isPlaying && activeDrawer == "none" && !locked) {
            delay(4500)
            controlsVisible = false
        }
    }

    LaunchedEffect(gestureToast) {
        if (gestureToast != null) {
            delay(1100)
            gestureToast = null
        }
    }

    fun currentSubPref(): String? {
        val subs = controller.listTracks(C.TRACK_TYPE_TEXT)
        if (subs.isEmpty()) return request.preferredSubtitle
        return subs.firstOrNull { it.selected }?.language ?: "no"
    }

    val resizeMode = when (aspectMode) {
        "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(locked, activeDrawer) {
                detectTapGestures(
                    onTap = {
                        if (activeDrawer != "none") activeDrawer = "none" else controlsVisible = !controlsVisible
                    },
                    onDoubleTap = { offset ->
                        if (locked || activeDrawer != "none") return@detectTapGestures
                        if (offset.x < size.width / 2f) {
                            controller.seekBy(-10_000L)
                            gestureToast = "-10s"
                        } else {
                            controller.seekBy(10_000L)
                            gestureToast = "+10s"
                        }
                    },
                )
            }
            .pointerInput(locked, activeDrawer) {
                detectVerticalDragGestures { change, dragAmount ->
                    if (locked || activeDrawer != "none") return@detectVerticalDragGestures
                    if (change.position.x < size.width / 2f) {
                        val act = context as? Activity ?: return@detectVerticalDragGestures
                        val lp = act.window.attributes
                        val cur = if (lp.screenBrightness < 0f) 0.5f else lp.screenBrightness
                        val next = (cur - dragAmount / 700f).coerceIn(0.05f, 1.0f)
                        lp.screenBrightness = next
                        act.window.attributes = lp
                        gestureToast = "Brightness ${(next * 100).toInt()}%"
                    } else {
                        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@detectVerticalDragGestures
                        val dir = if (dragAmount < 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                        if (kotlin.math.abs(dragAmount) > 18f) {
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
                            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            gestureToast = "Volume ${(cur * 100 / max)}%"
                        }
                    }
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = controller.player
                    useController = false
                    this.resizeMode = resizeMode
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    playerViewRef = this
                }
            },
            update = { pv -> pv.resizeMode = resizeMode },
            modifier = Modifier.fillMaxSize(),
        )

        // Status / Audio Mismatch Warning / Buffering Pill
        (audioWarning ?: playerNotice ?: gestureToast ?: if (switchingAudio) AstroStrings.get(lang, "player.switching") else if (isBuffering) "Buffering..." else null)?.let { msg ->
            Surface(
                color = if (audioWarning != null) AstroPalette.HeartRed.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.82f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 68.dp, start = 20.dp, end = 20.dp),
            ) {
                Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(msg, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f, fill = false))
                    if (audioWarning != null) {
                        Button(
                            onClick = { onRefreshSources(); activeDrawer = "sources" },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                        ) { Text(AstroStrings.get(lang, "player.sources"), color = AstroPalette.Obsidian, fontSize = 12.sp) }
                    }
                }
            }
        }

        // Next-episode missing audio dialog
        unavailablePrompt?.let { (ep, missingMode) ->
            Surface(
                color = AstroPalette.Surface.copy(alpha = 0.97f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            ) {
                Column(modifier = Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(AstroStrings.get(lang, "player.unavailable_title"), color = Color.White, fontWeight = FontWeight.Bold)
                    Text("${AstroStrings.get(lang, "detail.episode")} ${ep.episodeNumber.toInt()} (${missingMode.name})", color = AstroPalette.TextSecondary, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ep.availableModes.forEach { m ->
                            Button(
                                onClick = { onPickEpisodeWithMode(ep, m) },
                                colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet),
                            ) { Text(if (m == AudioMode.DUB) "ENG DUB" else if (m == AudioMode.RU_DUB) "RU DUB" else "SUB") }
                        }
                        Button(onClick = onDismissUnavailable, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated)) {
                            Text(AstroStrings.get(lang, "player.close"))
                        }
                    }
                }
            }
        }

        // Skip Intro / Outro / Recap / Undo Skip floating CTA
        if (!locked && activeDrawer == "none") {
            val undo = undoSkipState
            val skipModeForWindow = activeSkip?.let {
                when (it.kind) {
                    "op" -> request.skipOpeningMode
                    "ed" -> request.skipEndingMode
                    else -> SkipActionMode.SHOW_BUTTON
                }
            }
            if (undo != null) {
                Button(
                    onClick = {
                        controller.player.seekTo(undo.second)
                        undoSkipState = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 114.dp),
                ) { Text("↺ ${AstroStrings.get(lang, "player.undo_skip")}", color = Color.White) }
            } else if (activeSkip != null && skipModeForWindow != SkipActionMode.DISABLED) {
                val cDown = autoSkipCountdownSec?.takeIf { it.first == activeSkip }?.second
                val baseLbl = if (activeSkip.kind == "op") AstroStrings.get(lang, "player.skip_intro")
                else if (activeSkip.kind == "ed") AstroStrings.get(lang, "player.skip_outro")
                else "Skip Recap"
                Button(
                    onClick = {
                        val ivKey = "${activeSkip.kind}:${activeSkip.startSeconds.toInt()}"
                        skippedWindowKeys.add(ivKey)
                        autoSkipCountdownSec = null
                        controller.player.seekTo((activeSkip.endSeconds * 1000).toLong())
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 114.dp),
                ) {
                    Text(if (cDown != null) "$baseLbl (${cDown}s) →" else "$baseLbl →")
                }
            }
        }

        // Intelligent Next Episode Countdown Card
        if (nextEp != null && nextEpCountdownSec != null && !locked && activeDrawer == "none" && activeSkip == null) {
            Surface(
                color = AstroPalette.Surface.copy(alpha = 0.96f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 116.dp).widthIn(max = 290.dp),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${AstroStrings.get(lang, "player.next_ep_starting")} · Ep ${nextEp.episodeNumber.toInt()}",
                        color = AstroPalette.ElectricBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(nextEp.localizedTitle(lang), color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Playing in ${nextEpCountdownSec}s", color = AstroPalette.TextSecondary, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onStepEpisode(1) }, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet)) {
                            Text(AstroStrings.get(lang, "player.play_now"), fontSize = 11.sp)
                        }
                        Button(
                            onClick = { nextEpCancelled = true; nextEpCountdownSec = null },
                            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                        ) { Text(AstroStrings.get(lang, "player.cancel"), fontSize = 11.sp) }
                    }
                }
            }
        }

        // Unified Smart Panel Sheet (Sources | Audio | Subtitles | Quality | Episodes + Preference Persistence)
        if (activeDrawer != "none" && !locked) {
            val audioTracks = remember(trackTick, activeDrawer) { controller.listTracks(C.TRACK_TYPE_AUDIO) }
            val subTracks = remember(trackTick, activeDrawer) { controller.listTracks(C.TRACK_TYPE_TEXT) }
            Surface(
                color = AstroPalette.Surface.copy(alpha = 0.96f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(16.dp)
                    .widthIn(min = 290.dp, max = 380.dp)
                    .fillMaxHeight(0.88f),
            ) {
                Column(modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Honest actual playback state strip
                    val qualDisplay = if (activeQualityLabel.equals("auto", ignoreCase = true) && renderedRes != null) {
                        "Auto (Playing $renderedRes)"
                    } else if (renderedRes != null && !activeQualityLabel.equals(renderedRes, ignoreCase = true)) {
                        "$activeQualityLabel max ($renderedRes)"
                    } else activeQualityLabel
                    Surface(color = AstroPalette.SurfaceElevated, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Playing: ${request.sourceKind.uppercase()}${if (request.strictSourceOnly) " [Strict]" else ""} · ${request.audioMode.name} · $qualDisplay",
                                color = AstroPalette.ElectricBlue,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            audioHealth?.let { ah ->
                                Text(
                                    "Track: ${ah.selectedCanonicalLanguage?.uppercase() ?: "Unknown"} · ${ah.selectedCodec ?: "AAC"} · ${speed}x",
                                    color = AstroPalette.TextSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "sources" to AstroStrings.get(lang, "player.sources"),
                            "audio" to AstroStrings.get(lang, "player.audio"),
                            "subtitles" to AstroStrings.get(lang, "player.subtitles"),
                            "quality" to AstroStrings.get(lang, "player.quality"),
                            "episodes" to AstroStrings.get(lang, "player.episodes"),
                        ).forEach { (id, lbl) ->
                            FilterChip(selected = activeDrawer == id, onClick = { activeDrawer = id }, label = { Text(lbl, fontSize = 11.sp) })
                        }
                    }

                    when (activeDrawer) {
                        "sources" -> {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(AstroStrings.get(lang, "player.sources"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Button(onClick = onRefreshSources, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated)) {
                                    Text("Refresh", fontSize = 11.sp)
                                }
                            }
                            if (request.availableServers.isEmpty()) {
                                Text("Active: ${request.sourceKind} · ${request.activeServerName ?: "Default"}", color = AstroPalette.TextSecondary, fontSize = 12.sp)
                            } else {
                                request.availableServers.forEach { srv ->
                                    val isCurrent = srv.providerId == request.sourceKind &&
                                        srv.audioMode == request.audioMode &&
                                        (request.activeServerName == null || srv.serverName == request.activeServerName)
                                    Button(
                                        enabled = !switchingAudio,
                                        onClick = {
                                            onSelectServer(srv, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                            activeDrawer = "none"
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = if (isCurrent) AstroPalette.Violet else AstroPalette.SurfaceElevated),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text("${srv.providerName} · ${srv.serverName}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                            Text(
                                                "${srv.streamFormat} · ${srv.audioMode.name} (${srv.audioLanguage.uppercase()}) · ${srv.availableQualities.joinToString("/").ifBlank { "Auto" }}",
                                                color = AstroPalette.TextSecondary,
                                                fontSize = 11.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        "audio" -> {
                            Text(AstroStrings.get(lang, "player.audio_menu"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            val availModes = (currentEp?.availableModes.orEmpty() + request.availableServers.map { it.audioMode } + audioHealth?.availableLanguages.orEmpty().mapNotNull { AudioLanguageNormalizer.modeForCanonical(it) }).distinct()
                            availModes.forEach { m ->
                                val label = when (m) {
                                    AudioMode.SUB -> "SUB (Japanese Original · ja)"
                                    AudioMode.DUB -> "ENG DUB (English · en)"
                                    AudioMode.RU_DUB -> "RU DUB (Russian · ru)"
                                }
                                val targetLang = AudioLanguageNormalizer.canonicalForMode(m)
                                Button(
                                    enabled = !switchingAudio,
                                    onClick = {
                                        if (controller.trySwitchEmbeddedAudio(targetLang)) {
                                            onEmbeddedAudioSelected(m, targetLang)
                                            onRememberAudioLang(targetLang)
                                        } else {
                                            onSelectAudioMode(m, if (m == AudioMode.RU_DUB) request.dubStudio else null, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                        }
                                        activeDrawer = "none"
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (request.audioMode == m) AstroPalette.Violet else AstroPalette.SurfaceElevated),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(label, fontSize = 12.sp) }
                            }
                            if (currentEp != null && currentEp.dubStudios.size > 1 && request.audioMode == AudioMode.RU_DUB) {
                                Text(AstroStrings.get(lang, "player.dub_studio"), color = AstroPalette.ElectricBlue, fontSize = 12.sp)
                                currentEp.dubStudios.forEach { st ->
                                    Button(
                                        enabled = !switchingAudio,
                                        onClick = {
                                            onSelectAudioMode(AudioMode.RU_DUB, st, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                            activeDrawer = "none"
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = if (request.dubStudio == st) AstroPalette.ElectricBlue else AstroPalette.SurfaceElevated),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) { Text(st, fontSize = 12.sp) }
                                }
                            }
                            Text(AstroStrings.get(lang, "player.embedded_audio"), color = AstroPalette.VioletSoft, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            audioTracks.forEach { tr ->
                                Button(
                                    onClick = {
                                        controller.selectTrack(C.TRACK_TYPE_AUDIO, tr.groupIndex, tr.trackIndex)
                                        val c = tr.canonicalLanguage ?: "ja"
                                        onEmbeddedAudioSelected(AudioLanguageNormalizer.modeForCanonical(c), c)
                                        onRememberAudioLang(c)
                                        trackTick++
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (tr.selected) AstroPalette.Violet else AstroPalette.SurfaceElevated),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("${tr.label} (${tr.canonicalLanguage?.uppercase() ?: "Embedded"})", fontSize = 12.sp) }
                            }
                        }

                        "subtitles" -> {
                            Text(AstroStrings.get(lang, "player.subtitles"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            val anySub = subTracks.any { it.selected }
                            Button(
                                onClick = {
                                    controller.disableSubtitles()
                                    onRememberSubtitleLang("no")
                                    trackTick++
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = if (!anySub) AstroPalette.ElectricBlue else AstroPalette.SurfaceElevated),
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(AstroStrings.get(lang, "player.off"), fontSize = 12.sp) }
                            subTracks.forEach { tr ->
                                Button(
                                    onClick = {
                                        controller.selectTrack(C.TRACK_TYPE_TEXT, tr.groupIndex, tr.trackIndex)
                                        (tr.canonicalLanguage ?: tr.language)?.let(onRememberSubtitleLang)
                                        trackTick++
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (tr.selected) AstroPalette.ElectricBlue else AstroPalette.SurfaceElevated),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(tr.label, fontSize = 12.sp) }
                            }
                            Text("Subtitle Size: ${subFontSp.toInt()}sp", color = AstroPalette.TextSecondary, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(16f, 20f, 24f, 28f).forEach { sz ->
                                    FilterChip(selected = subFontSp == sz, onClick = { subFontSp = sz }, label = { Text("${sz.toInt()}", fontSize = 11.sp) })
                                }
                            }
                        }

                        "quality" -> {
                            Text(AstroStrings.get(lang, "player.quality"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            request.availableStreams.forEach { st ->
                                val selected = st.quality == activeQualityLabel
                                Button(
                                    onClick = {
                                        if (st.isDemuxedMaster && st.url == request.uri) {
                                            controller.setMaxVideoHeight(st.maxHeight)
                                            activeQualityLabel = st.quality
                                            gestureToast = "Quality: ${st.quality}"
                                        } else {
                                            onSelectQuality(st, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                        }
                                        activeDrawer = "none"
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (selected) AstroPalette.Violet else AstroPalette.SurfaceElevated),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(st.quality, fontSize = 12.sp) }
                            }
                        }

                        "episodes" -> {
                            Text(AstroStrings.get(lang, "player.episodes"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            request.episodes.forEach { ep ->
                                val isCur = kotlin.math.abs(ep.episodeNumber - request.episodeNumber) < 0.05
                                Button(
                                    onClick = {
                                        val m = if (request.audioMode in ep.availableModes) request.audioMode else ep.availableModes.firstOrNull() ?: AudioMode.SUB
                                        onPickEpisodeWithMode(ep, m)
                                        activeDrawer = "none"
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (isCur) AstroPalette.Violet else AstroPalette.SurfaceElevated),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("${ep.episodeNumber.toInt()} · ${ep.localizedTitle(lang)}", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp) }
                            }
                        }
                    }

                    // Per-anime / Global persistence quick buttons
                    Spacer(Modifier.height(2.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (request.anilistId != null) {
                            Button(
                                onClick = {
                                    onRememberForAnime(request.audioMode, request.sourceKind, request.dubStudio, currentSubPref(), activeQualityLabel)
                                    gestureToast = AstroStrings.get(lang, "player.remember_anime")
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                            ) { Text(AstroStrings.get(lang, "player.remember_anime"), fontSize = 11.sp) }
                        }
                        Button(
                            onClick = {
                                onSetAsGlobalDefault(request.audioMode, request.sourceKind, request.dubStudio, currentSubPref(), activeQualityLabel)
                                gestureToast = AstroStrings.get(lang, "player.set_global")
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                        ) { Text(AstroStrings.get(lang, "player.set_global"), fontSize = 11.sp) }
                        if (hasAnimeOverride) {
                            Button(
                                onClick = {
                                    onResetAnimeOverride()
                                    gestureToast = AstroStrings.get(lang, "player.reset_anime")
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                            ) { Text(AstroStrings.get(lang, "player.reset_anime"), fontSize = 11.sp) }
                        }
                    }

                    Button(onClick = { activeDrawer = "none" }, modifier = Modifier.fillMaxWidth()) {
                        Text(AstroStrings.get(lang, "player.close"))
                    }
                }
            }
        }

        if (controlsVisible) {
            if (locked) {
                IconButton(
                    onClick = { locked = false },
                    modifier = Modifier.align(Alignment.CenterStart).padding(16.dp).background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(50)),
                ) { Icon(Icons.Default.Lock, contentDescription = "Unlock", tint = Color.White) }
            } else {
                // Top Gradient Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(0.84f), Color.Transparent)))
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(request.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${AstroStrings.get(lang, "detail.episode")} ${request.episodeNumber.toInt()}${request.episodeTitle?.let { " · $it" } ?: ""} · ${request.sourceKind.uppercase()}",
                            color = AstroPalette.TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = {
                        aspectMode = when (aspectMode) {
                            "fit" -> "fill"
                            "fill" -> "zoom"
                            else -> "fit"
                        }
                        gestureToast = "Aspect: ${aspectMode.uppercase()}"
                    }) { Icon(Icons.Default.AspectRatio, contentDescription = "Aspect Ratio", tint = Color.White) }
                    IconButton(onClick = { locked = true }) {
                        Icon(Icons.Default.LockOpen, contentDescription = "Lock screen", tint = Color.White)
                    }
                    IconButton(onClick = onRequestPip) {
                        Icon(Icons.Default.PictureInPictureAlt, contentDescription = "Picture in Picture", tint = Color.White)
                    }
                }

                // Center Transport Controls
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasPrev) {
                        IconButton(
                            onClick = { onStepEpisode(-1) },
                            modifier = Modifier.background(Color.Black.copy(0.55f), RoundedCornerShape(50)),
                        ) { Icon(Icons.Default.SkipPrevious, contentDescription = "Previous Episode", tint = Color.White) }
                    }
                    IconButton(
                        onClick = { controller.seekBy(-10_000L) },
                        modifier = Modifier.background(Color.Black.copy(0.55f), RoundedCornerShape(50)),
                    ) { Icon(Icons.Default.FastRewind, contentDescription = "-10s", tint = Color.White) }
                    IconButton(
                        onClick = { controller.togglePlayPause() },
                        modifier = Modifier.background(AstroPalette.Violet.copy(0.92f), RoundedCornerShape(50)),
                    ) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                        )
                    }
                    IconButton(
                        onClick = { controller.seekBy(10_000L) },
                        modifier = Modifier.background(Color.Black.copy(0.55f), RoundedCornerShape(50)),
                    ) { Icon(Icons.Default.FastForward, contentDescription = "+10s", tint = Color.White) }
                    if (hasNext) {
                        IconButton(
                            onClick = { onStepEpisode(1) },
                            modifier = Modifier.background(Color.Black.copy(0.55f), RoundedCornerShape(50)),
                        ) { Icon(Icons.Default.SkipNext, contentDescription = "Next Episode", tint = Color.White) }
                    }
                }

                // Bottom Timeline & Quick Action Chips
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(0.88f))))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(formatPlaybackTime(positionMs), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Slider(
                            value = positionMs.toFloat().coerceIn(0f, durationMs.coerceAtLeast(1L).toFloat()),
                            onValueChange = { controller.player.seekTo(it.toLong()) },
                            valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                            colors = SliderDefaults.colors(thumbColor = AstroPalette.Violet, activeTrackColor = AstroPalette.Violet),
                            modifier = Modifier.weight(1f),
                        )
                        Text(formatPlaybackTime(durationMs), color = AstroPalette.TextSecondary, fontSize = 12.sp)
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(
                            onClick = {
                                if (request.availableServers.size <= 1) onRefreshSources()
                                activeDrawer = if (activeDrawer == "sources") "none" else "sources"
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = if (activeDrawer == "sources") AstroPalette.Violet else AstroPalette.SurfaceElevated),
                        ) {
                            Icon(Icons.Default.Dns, contentDescription = null, modifier = Modifier.height(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(AstroStrings.get(lang, "player.sources"), fontSize = 11.sp)
                        }
                        Button(
                            onClick = { activeDrawer = if (activeDrawer == "audio") "none" else "audio" },
                            colors = ButtonDefaults.buttonColors(containerColor = if (activeDrawer == "audio") AstroPalette.Violet else AstroPalette.SurfaceElevated),
                        ) {
                            Icon(Icons.Default.Headphones, contentDescription = null, modifier = Modifier.height(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                when (request.audioMode) {
                                    AudioMode.RU_DUB -> "RU DUB"
                                    AudioMode.DUB -> "ENG DUB"
                                    AudioMode.SUB -> "SUB"
                                },
                                fontSize = 11.sp,
                            )
                        }
                        Button(
                            onClick = { activeDrawer = if (activeDrawer == "subtitles") "none" else "subtitles" },
                            colors = ButtonDefaults.buttonColors(containerColor = if (activeDrawer == "subtitles") AstroPalette.Violet else AstroPalette.SurfaceElevated),
                        ) {
                            Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.height(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(AstroStrings.get(lang, "player.subtitles"), fontSize = 11.sp)
                        }
                        if (request.availableStreams.isNotEmpty()) {
                            Button(
                                onClick = { activeDrawer = if (activeDrawer == "quality") "none" else "quality" },
                                colors = ButtonDefaults.buttonColors(containerColor = if (activeDrawer == "quality") AstroPalette.Violet else AstroPalette.SurfaceElevated),
                            ) {
                                Icon(Icons.Default.HighQuality, contentDescription = null, modifier = Modifier.height(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(renderedRes?.takeIf { activeQualityLabel.equals("auto", true) }?.let { "Auto ($it)" } ?: activeQualityLabel, fontSize = 11.sp)
                            }
                        }
                        if (request.episodes.size > 1) {
                            Button(
                                onClick = { activeDrawer = if (activeDrawer == "episodes") "none" else "episodes" },
                                colors = ButtonDefaults.buttonColors(containerColor = if (activeDrawer == "episodes") AstroPalette.Violet else AstroPalette.SurfaceElevated),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, modifier = Modifier.height(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(AstroStrings.get(lang, "player.episodes"), fontSize = 11.sp)
                            }
                        }
                        Button(
                            onClick = {
                                speed = when {
                                    speed < 1.0f -> 1.0f
                                    speed < 1.25f -> 1.25f
                                    speed < 1.5f -> 1.5f
                                    speed < 2.0f -> 2.0f
                                    else -> 0.75f
                                }
                                controller.setSpeed(speed)
                                onRememberSpeed(speed)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                        ) {
                            Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.height(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("${speed}x", fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
