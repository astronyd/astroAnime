package io.github.astronyd.astroanime.tv

import android.util.TypedValue
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
 * 100% physical TV remote Media3 ExoPlayer screen:
 * - Zero-reload embedded track switching + canonical audio enforcement
 * - Smart Side Sheet: Sources, Audio, Subtitles, Quality (with actual rendered res), Episodes + Remember for Anime/Global
 * - OP/ED skipping (Disabled / Button / Auto-Skip + Undo + post-credit safe) + Next-Ep Preload & Countdown
 */
@AndroidOptIn(UnstableApi::class)
@Composable
fun TvPlayerScreen(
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
    onSaveProgress: (Long, Long) -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val controller = remember { AstroExoController(context, http) }
    val rootFocus = remember { FocusRequester() }
    val playPauseFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }

    var isPlaying by remember { mutableStateOf(!request.startPaused) }
    var isBuffering by remember { mutableStateOf(true) }
    var posMs by remember { mutableLongStateOf(request.startPositionMs) }
    var durMs by remember { mutableLongStateOf(0L) }
    var showControls by remember { mutableStateOf(true) }
    var activeMenu by remember { mutableStateOf("none") }
    var speed by remember { mutableFloatStateOf(request.playbackSpeed) }
    var aspectMode by remember { mutableStateOf(request.aspectRatioMode) }
    var subFontSp by remember { mutableFloatStateOf(22f) }
    var activeQualityLabel by remember(request.streamReloadKey()) { mutableStateOf(request.currentQuality) }
    var renderedRes by remember(request.streamReloadKey()) { mutableStateOf<String?>(null) }
    var trackTick by remember { mutableIntStateOf(0) }
    var audioHealth by remember { mutableStateOf<AudioHealthReport?>(null) }
    var audioWarning by remember(request.streamReloadKey()) { mutableStateOf<String?>(null) }
    var transientNotice by remember { mutableStateOf<String?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    val skippedWindowKeys = remember(request.streamReloadKey()) { mutableSetOf<String>() }
    var autoSkipCountdownSec by remember(request.streamReloadKey()) { mutableStateOf<Pair<SkipInterval, Int>?>(null) }
    var undoSkipState by remember(request.streamReloadKey()) { mutableStateOf<Pair<SkipInterval, Long>?>(null) }
    var preloadedNextEp by remember(request.streamReloadKey()) { mutableStateOf(false) }
    var nextEpCancelled by remember(request.streamReloadKey()) { mutableStateOf(false) }
    var nextEpCountdownSec by remember(request.streamReloadKey()) { mutableStateOf<Int?>(null) }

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
                        LocalDiagnostics.record("AUDIO_SILENT", "TV Ready stream has 0 audio tracks (${request.sourceKind})")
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
                    durMs = controller.player.duration.coerceAtLeast(0L)
                    renderedRes = controller.currentRenderedResolutionLabel()
                    val report = controller.ensureDesiredAudioApplied()
                    audioHealth = report
                    audioWarning = when {
                        !report.hasAudioTrack -> {
                            LocalDiagnostics.record("AUDIO_SILENT", "TV Zero audio tracks on STATE_READY (${request.sourceKind})")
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
                LocalDiagnostics.record("TV_PLAYER_ERROR", "${error.errorCodeName}: ${error.message}")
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

    LaunchedEffect(activeMenu, showControls, unavailablePrompt) {
        when {
            unavailablePrompt != null || activeMenu != "none" -> runCatching { menuFocus.requestFocus() }
            showControls -> runCatching { playPauseFocus.requestFocus() }
            else -> runCatching { rootFocus.requestFocus() }
        }
    }

    LaunchedEffect(showControls, isPlaying, activeMenu, unavailablePrompt) {
        if (showControls && isPlaying && activeMenu == "none" && unavailablePrompt == null) {
            delay(5000)
            showControls = false
        }
    }

    LaunchedEffect(transientNotice) {
        if (transientNotice != null) {
            delay(1800)
            transientNotice = null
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
            posMs = controller.player.currentPosition.coerceAtLeast(0L)
            durMs = controller.player.duration.coerceAtLeast(0L)
            renderedRes = controller.currentRenderedResolutionLabel()

            if (nextEp != null && !preloadedNextEp && durMs > 60_000L && durMs - posMs <= 25_000L) {
                preloadedNextEp = true
                onPreloadNextEpisode(nextEp)
            }

            if (tick % 10 == 0 && posMs > 1000L) {
                onSaveProgress(posMs, durMs)
            }

            val ended = controller.player.playbackState == Player.STATE_ENDED
            val inNextWindow = nextEp != null && request.autoplayNext && !nextEpCancelled &&
                ((durMs > 60_000L && durMs - posMs <= request.nextEpisodeCountdownSeconds * 1000L) || ended)
            if (inNextWindow) {
                val remSec = if (ended) 0 else ((durMs - posMs) / 1000L).toInt().coerceAtLeast(0)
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

    val activeSkip = request.skipIntervals.firstOrNull { iv ->
        val s = posMs / 1000.0
        val durOk = durMs <= 0L || iv.endSeconds <= (durMs / 1000.0) + 1.0
        durOk && s >= iv.startSeconds && s < iv.endSeconds - 1.2
    }

    LaunchedEffect(activeSkip, posMs / 1000L) {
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

    BackHandler {
        when {
            unavailablePrompt != null -> onDismissUnavailable()
            activeMenu != "none" -> activeMenu = "none"
            showControls -> showControls = false
            else -> onExit()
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
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val repeat = ev.nativeKeyEvent.repeatCount
                when (ev.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        controller.togglePlayPause()
                        showControls = true
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (!showControls && activeMenu == "none" && unavailablePrompt == null) {
                            showControls = true
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (!showControls && activeMenu == "none" && unavailablePrompt == null) {
                            val step = if (repeat > 3) -30_000L else -10_000L
                            controller.seekBy(step)
                            transientNotice = "${step / 1000}s"
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (!showControls && activeMenu == "none" && unavailablePrompt == null) {
                            val step = if (repeat > 3) 30_000L else 10_000L
                            controller.seekBy(step)
                            transientNotice = "+${step / 1000}s"
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (!showControls && activeMenu == "none" && unavailablePrompt == null) {
                            showControls = true
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_MENU -> {
                        if (unavailablePrompt == null) {
                            activeMenu = if (activeMenu == "none") "sources" else "none"
                            showControls = true
                            true
                        } else false
                    }
                    else -> false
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

        (audioWarning ?: playerNotice ?: transientNotice ?: if (switchingAudio) AstroStrings.get(lang, "player.switching") else if (isBuffering) "Buffering..." else null)?.let { msg ->
            Surface(
                color = if (audioWarning != null) AstroPalette.HeartRed.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.84f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 34.dp),
            ) {
                Row(modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    if (audioWarning != null) {
                        TvRemoteButton(
                            label = AstroStrings.get(lang, "player.sources"),
                            selected = true,
                            onClick = { onRefreshSources(); activeMenu = "sources" },
                        )
                    }
                }
            }
        }

        unavailablePrompt?.let { (ep, missingMode) ->
            Surface(
                color = AstroPalette.Surface.copy(alpha = 0.96f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.align(Alignment.Center).border(2.dp, AstroPalette.ElectricBlue, RoundedCornerShape(20.dp)),
            ) {
                Column(Modifier.padding(26.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(AstroStrings.get(lang, "player.unavailable_title"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("${AstroStrings.get(lang, "detail.episode")} ${ep.episodeNumber.toInt()} (${missingMode.name})", color = AstroPalette.TextSecondary, fontSize = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ep.availableModes.forEachIndexed { i, m ->
                            TvRemoteButton(
                                label = if (m == AudioMode.DUB) "ENG DUB" else if (m == AudioMode.RU_DUB) "RU DUB" else "SUB",
                                selected = true,
                                modifier = if (i == 0) Modifier.focusRequester(menuFocus) else Modifier,
                                onClick = { onPickEpisodeWithMode(ep, m) },
                            )
                        }
                        TvRemoteButton(label = AstroStrings.get(lang, "player.close"), onClick = onDismissUnavailable)
                    }
                }
            }
        }

        // Skip Intro / Outro / Undo Skip floating CTA
        if (activeMenu == "none") {
            val undo = undoSkipState
            val skipModeForWindow = activeSkip?.let {
                when (it.kind) {
                    "op" -> request.skipOpeningMode
                    "ed" -> request.skipEndingMode
                    else -> SkipActionMode.SHOW_BUTTON
                }
            }
            if (undo != null) {
                TvRemoteButton(
                    label = "↺ ${AstroStrings.get(lang, "player.undo_skip")}",
                    selected = true,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 44.dp, bottom = 148.dp),
                    onClick = {
                        controller.player.seekTo(undo.second)
                        undoSkipState = null
                    },
                )
            } else if (activeSkip != null && skipModeForWindow != SkipActionMode.DISABLED) {
                val cDown = autoSkipCountdownSec?.takeIf { it.first == activeSkip }?.second
                val baseLbl = if (activeSkip.kind == "op") AstroStrings.get(lang, "player.skip_intro")
                else if (activeSkip.kind == "ed") AstroStrings.get(lang, "player.skip_outro")
                else "Skip Recap"
                TvRemoteButton(
                    label = if (cDown != null) "$baseLbl (${cDown}s) →" else "$baseLbl →",
                    selected = true,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 44.dp, bottom = 148.dp),
                    onClick = {
                        val ivKey = "${activeSkip.kind}:${activeSkip.startSeconds.toInt()}"
                        skippedWindowKeys.add(ivKey)
                        autoSkipCountdownSec = null
                        controller.player.seekTo((activeSkip.endSeconds * 1000).toLong())
                    },
                )
            }
        }

        // Next Episode Countdown Card
        if (nextEp != null && nextEpCountdownSec != null && activeMenu == "none" && activeSkip == null) {
            Surface(
                color = AstroPalette.Surface.copy(alpha = 0.96f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 44.dp, bottom = 148.dp)
                    .width(340.dp)
                    .border(2.dp, AstroPalette.ElectricBlue.copy(0.75f), RoundedCornerShape(16.dp)),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${AstroStrings.get(lang, "player.next_ep_starting")} · Ep ${nextEp.episodeNumber.toInt()}", color = AstroPalette.ElectricBlue, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(nextEp.localizedTitle(lang), color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Playing in ${nextEpCountdownSec}s", color = AstroPalette.TextSecondary, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvRemoteButton(label = AstroStrings.get(lang, "player.play_now"), selected = true, compact = true, onClick = { onStepEpisode(1) })
                        TvRemoteButton(label = AstroStrings.get(lang, "player.cancel"), compact = true, onClick = { nextEpCancelled = true; nextEpCountdownSec = null })
                    }
                }
            }
        }

        // Smart Side Sheet Menu (Sources | Audio | Subtitles | Quality | Episodes + Preference actions)
        if (activeMenu != "none") {
            val audioTracks = remember(trackTick, activeMenu) { controller.listTracks(C.TRACK_TYPE_AUDIO) }
            val subTracks = remember(trackTick, activeMenu) { controller.listTracks(C.TRACK_TYPE_TEXT) }
            Surface(
                color = AstroPalette.Surface.copy(alpha = 0.97f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 36.dp, top = 28.dp, bottom = 28.dp)
                    .width(420.dp)
                    .fillMaxHeight()
                    .border(2.dp, AstroPalette.Violet.copy(alpha = 0.85f), RoundedCornerShape(20.dp)),
            ) {
                Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val qualDisplay = if (activeQualityLabel.equals("auto", ignoreCase = true) && renderedRes != null) {
                        "Auto ($renderedRes)"
                    } else if (renderedRes != null && !activeQualityLabel.equals(renderedRes, ignoreCase = true)) {
                        "$activeQualityLabel ($renderedRes)"
                    } else activeQualityLabel

                    Surface(color = AstroPalette.SurfaceElevated, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                "${request.sourceKind.uppercase()}${if (request.strictSourceOnly) " [Strict]" else ""} · ${request.audioMode.name} · $qualDisplay",
                                color = AstroPalette.ElectricBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            audioHealth?.let { ah ->
                                Text("Track: ${ah.selectedCanonicalLanguage?.uppercase() ?: "Unknown"} · ${ah.selectedCodec ?: "AAC"} · ${speed}x", color = AstroPalette.TextSecondary, fontSize = 11.sp)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "sources" to AstroStrings.get(lang, "player.sources"),
                            "audio" to AstroStrings.get(lang, "player.audio"),
                            "subtitles" to AstroStrings.get(lang, "player.subtitles"),
                            "quality" to AstroStrings.get(lang, "player.quality"),
                            "episodes" to AstroStrings.get(lang, "player.episodes"),
                        ).forEachIndexed { idx, (id, lbl) ->
                            TvRemoteButton(
                                label = lbl,
                                selected = activeMenu == id,
                                compact = true,
                                modifier = if (idx == 0) Modifier.focusRequester(menuFocus) else Modifier,
                                onClick = { activeMenu = id },
                            )
                        }
                    }

                    when (activeMenu) {
                        "sources" -> {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(AstroStrings.get(lang, "player.sources"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                TvRemoteButton(label = "Refresh", compact = true, onClick = onRefreshSources)
                            }
                            if (request.availableServers.isEmpty()) {
                                Text("Active: ${request.sourceKind} · ${request.activeServerName ?: "Default"}", color = AstroPalette.TextSecondary, fontSize = 14.sp)
                            } else {
                                request.availableServers.forEach { srv ->
                                    val isCurrent = srv.providerId == request.sourceKind &&
                                        srv.audioMode == request.audioMode &&
                                        (request.activeServerName == null || srv.serverName == request.activeServerName)
                                    TvRemoteButton(
                                        label = "${srv.providerName} · ${srv.audioMode.name} (${srv.audioLanguage.uppercase()}) · ${srv.streamFormat}",
                                        selected = isCurrent,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            onSelectServer(srv, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                            activeMenu = "none"
                                        },
                                    )
                                }
                            }
                        }

                        "audio" -> {
                            Text(AstroStrings.get(lang, "player.audio_menu"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            val availModes = (currentEp?.availableModes.orEmpty() + request.availableServers.map { it.audioMode } + audioHealth?.availableLanguages.orEmpty().mapNotNull { AudioLanguageNormalizer.modeForCanonical(it) }).distinct()
                            availModes.forEach { m ->
                                val label = when (m) {
                                    AudioMode.SUB -> "SUB (Japanese Original · ja)"
                                    AudioMode.DUB -> "ENG DUB (English · en)"
                                    AudioMode.RU_DUB -> "RU DUB (Russian · ru)"
                                }
                                val targetLang = AudioLanguageNormalizer.canonicalForMode(m)
                                TvRemoteButton(
                                    label = label,
                                    selected = request.audioMode == m,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        if (controller.trySwitchEmbeddedAudio(targetLang)) {
                                            onEmbeddedAudioSelected(m, targetLang)
                                            onRememberAudioLang(targetLang)
                                        } else {
                                            onSelectAudioMode(m, if (m == AudioMode.RU_DUB) request.dubStudio else null, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                        }
                                        activeMenu = "none"
                                    },
                                )
                            }
                            if (currentEp != null && currentEp.dubStudios.size > 1 && request.audioMode == AudioMode.RU_DUB) {
                                Text(AstroStrings.get(lang, "player.dub_studio"), color = AstroPalette.ElectricBlue, fontSize = 13.sp)
                                currentEp.dubStudios.forEach { st ->
                                    TvRemoteButton(
                                        label = st,
                                        selected = request.dubStudio == st,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            onSelectAudioMode(AudioMode.RU_DUB, st, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                            activeMenu = "none"
                                        },
                                    )
                                }
                            }
                            if (audioTracks.isNotEmpty()) {
                                Text(AstroStrings.get(lang, "player.embedded_audio"), color = AstroPalette.VioletSoft, fontSize = 13.sp)
                                audioTracks.forEach { tr ->
                                    TvRemoteButton(
                                        label = "${tr.label} (${tr.canonicalLanguage?.uppercase() ?: "Embedded"})",
                                        selected = tr.selected,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            controller.selectTrack(C.TRACK_TYPE_AUDIO, tr.groupIndex, tr.trackIndex)
                                            val c = tr.canonicalLanguage ?: "ja"
                                            onEmbeddedAudioSelected(AudioLanguageNormalizer.modeForCanonical(c), c)
                                            onRememberAudioLang(c)
                                            trackTick++
                                        },
                                    )
                                }
                            }
                        }

                        "subtitles" -> {
                            Text(AstroStrings.get(lang, "player.subtitles"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            val anySub = subTracks.any { it.selected }
                            TvRemoteButton(
                                label = AstroStrings.get(lang, "player.off"),
                                selected = !anySub,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    controller.disableSubtitles()
                                    onRememberSubtitleLang("no")
                                    trackTick++
                                },
                            )
                            subTracks.forEach { tr ->
                                TvRemoteButton(
                                    label = tr.label,
                                    selected = tr.selected,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        controller.selectTrack(C.TRACK_TYPE_TEXT, tr.groupIndex, tr.trackIndex)
                                        (tr.canonicalLanguage ?: tr.language)?.let(onRememberSubtitleLang)
                                        trackTick++
                                    },
                                )
                            }
                            Text("Size: ${subFontSp.toInt()}sp", color = AstroPalette.TextSecondary, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(18f, 22f, 26f, 30f).forEach { sz ->
                                    TvRemoteButton(label = "${sz.toInt()}sp", selected = subFontSp == sz, compact = true, onClick = { subFontSp = sz })
                                }
                            }
                        }

                        "quality" -> {
                            Text(AstroStrings.get(lang, "player.quality"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            request.availableStreams.forEach { st ->
                                TvRemoteButton(
                                    label = st.quality,
                                    selected = st.quality == activeQualityLabel,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        if (st.isDemuxedMaster && st.url == request.uri) {
                                            controller.setMaxVideoHeight(st.maxHeight)
                                            activeQualityLabel = st.quality
                                            transientNotice = "Quality: ${st.quality}"
                                        } else {
                                            onSelectQuality(st, controller.player.currentPosition.coerceAtLeast(0L), !controller.player.playWhenReady, speed, currentSubPref())
                                        }
                                        activeMenu = "none"
                                    },
                                )
                            }
                        }

                        "episodes" -> {
                            Text(AstroStrings.get(lang, "player.episodes"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            request.episodes.forEach { ep ->
                                val isCur = kotlin.math.abs(ep.episodeNumber - request.episodeNumber) < 0.05
                                TvRemoteButton(
                                    label = "Ep ${ep.episodeNumber.toInt()} · ${ep.localizedTitle(lang)}",
                                    selected = isCur,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        val m = if (request.audioMode in ep.availableModes) request.audioMode else ep.availableModes.firstOrNull() ?: AudioMode.SUB
                                        onPickEpisodeWithMode(ep, m)
                                        activeMenu = "none"
                                    },
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (request.anilistId != null) {
                            TvRemoteButton(
                                label = AstroStrings.get(lang, "player.remember_anime"),
                                compact = true,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onRememberForAnime(request.audioMode, request.sourceKind, request.dubStudio, currentSubPref(), activeQualityLabel)
                                    transientNotice = AstroStrings.get(lang, "player.remember_anime")
                                },
                            )
                        }
                        TvRemoteButton(
                            label = AstroStrings.get(lang, "player.set_global"),
                            compact = true,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onSetAsGlobalDefault(request.audioMode, request.sourceKind, request.dubStudio, currentSubPref(), activeQualityLabel)
                                transientNotice = AstroStrings.get(lang, "player.set_global")
                            },
                        )
                    }
                    if (hasAnimeOverride) {
                        TvRemoteButton(
                            label = AstroStrings.get(lang, "player.reset_anime"),
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                onResetAnimeOverride()
                                transientNotice = AstroStrings.get(lang, "player.reset_anime")
                            },
                        )
                    }
                    TvRemoteButton(label = AstroStrings.get(lang, "player.close"), modifier = Modifier.fillMaxWidth(), onClick = { activeMenu = "none" })
                }
            }
        }

        // Clean Controls Overlay (Top + Center + Bottom)
        if (showControls && activeMenu == "none") {
            val qualDisplay = if (activeQualityLabel.equals("auto", ignoreCase = true) && renderedRes != null) {
                "Auto ($renderedRes)"
            } else activeQualityLabel

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(0.84f), Color.Transparent)))
                    .padding(horizontal = 42.dp, vertical = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.weight(1f)) {
                    TvRemoteButton(label = AstroStrings.get(lang, "detail.back"), compact = true, onClick = onExit)
                    Column {
                        Text(request.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${AstroStrings.get(lang, "detail.episode")} ${request.episodeNumber.toInt()}${request.episodeTitle?.let { " · $it" } ?: ""} · ${request.sourceKind.uppercase()}${if (request.strictSourceOnly) " [Strict]" else ""}",
                            color = AstroPalette.TextSecondary,
                            fontSize = 14.sp,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    when (request.audioMode) {
                        AudioMode.RU_DUB -> "RU DUB · $qualDisplay"
                        AudioMode.DUB -> "ENG DUB · $qualDisplay"
                        AudioMode.SUB -> "SUB · $qualDisplay"
                    },
                    color = AstroPalette.ElectricBlue,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasPrev) {
                    TvRemoteButton(label = "⏮ ${AstroStrings.get(lang, "player.prev_ep")}", compact = true, onClick = { onStepEpisode(-1) })
                }
                TvRemoteButton(label = "⏪ -10s", compact = true, onClick = { controller.seekBy(-10_000L) })
                TvRemoteButton(
                    label = if (isPlaying) "⏸ Pause" else "▶ Play",
                    selected = true,
                    modifier = Modifier.focusRequester(playPauseFocus),
                    onClick = { controller.togglePlayPause() },
                )
                TvRemoteButton(label = "+10s ⏩", compact = true, onClick = { controller.seekBy(10_000L) })
                if (hasNext) {
                    TvRemoteButton(label = "${AstroStrings.get(lang, "player.next_ep")} ⏭", compact = true, onClick = { onStepEpisode(1) })
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(0.9f))))
                    .padding(horizontal = 42.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(formatPlaybackTime(posMs), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    LinearProgressIndicator(
                        progress = { (posMs.toFloat() / durMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f) },
                        color = AstroPalette.Violet,
                        trackColor = Color.White.copy(alpha = 0.22f),
                        modifier = Modifier.weight(1f).height(6.dp),
                    )
                    Text(formatPlaybackTime(durMs), color = AstroPalette.TextSecondary, fontSize = 15.sp)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvRemoteButton(label = AstroStrings.get(lang, "player.sources"), compact = true, onClick = { onRefreshSources(); activeMenu = "sources" })
                    TvRemoteButton(label = AstroStrings.get(lang, "player.audio"), compact = true, onClick = { activeMenu = "audio" })
                    TvRemoteButton(label = AstroStrings.get(lang, "player.subtitles"), compact = true, onClick = { activeMenu = "subtitles" })
                    TvRemoteButton(label = "${AstroStrings.get(lang, "player.quality")}: $qualDisplay", compact = true, onClick = { activeMenu = "quality" })
                    if (request.episodes.size > 1) {
                        TvRemoteButton(label = AstroStrings.get(lang, "player.episodes"), compact = true, onClick = { activeMenu = "episodes" })
                    }
                    TvRemoteButton(
                        label = "${AstroStrings.get(lang, "player.speed")}: ${speed}x",
                        compact = true,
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
                    )
                    TvRemoteButton(
                        label = "${AstroStrings.get(lang, "player.aspect")}: ${aspectMode.uppercase()}",
                        compact = true,
                        onClick = {
                            aspectMode = when (aspectMode) {
                                "fit" -> "fill"
                                "fill" -> "zoom"
                                else -> "fit"
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun TvRemoteButton(
    label: String,
    selected: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = when {
                focused -> AstroPalette.Violet
                selected -> AstroPalette.Violet.copy(alpha = 0.55f)
                else -> AstroPalette.SurfaceElevated
            },
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) AstroPalette.ElectricBlue else Color.White.copy(alpha = 0.1f),
                shape = RoundedCornerShape(10.dp),
            ),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = if (compact) 13.sp else 15.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
