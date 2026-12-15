package io.github.astronyd.astroanime.tv

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.github.astronyd.astroanime.core.AnimeSummary
import io.github.astronyd.astroanime.core.AppSettings
import io.github.astronyd.astroanime.core.AstroStrings
import io.github.astronyd.astroanime.core.AudioLanguageNormalizer
import io.github.astronyd.astroanime.core.AudioMode
import io.github.astronyd.astroanime.core.CreatorBranding
import io.github.astronyd.astroanime.core.LocalDiagnostics
import io.github.astronyd.astroanime.core.PlaybackRequest
import io.github.astronyd.astroanime.core.PreferenceResolver
import io.github.astronyd.astroanime.core.PreferredSourcePolicy
import io.github.astronyd.astroanime.core.PrivacyGate
import io.github.astronyd.astroanime.core.ProviderEpisode
import io.github.astronyd.astroanime.core.ProviderPerfTracker
import io.github.astronyd.astroanime.core.ResolutionState
import io.github.astronyd.astroanime.core.ResolvedServer
import io.github.astronyd.astroanime.core.ServerFallbackSelector
import io.github.astronyd.astroanime.core.SkipActionMode
import io.github.astronyd.astroanime.core.SourceBehavior
import io.github.astronyd.astroanime.core.StreamingPlaybackPreferences
import io.github.astronyd.astroanime.core.TvDensity
import io.github.astronyd.astroanime.core.formatPlaybackTime
import io.github.astronyd.astroanime.database.AstroBackupFiles
import io.github.astronyd.astroanime.database.AstroRepository
import io.github.astronyd.astroanime.database.LibraryEntity
import io.github.astronyd.astroanime.database.WatchHistoryEntity
import io.github.astronyd.astroanime.designsystem.AstroLogo
import io.github.astronyd.astroanime.designsystem.AstroPalette
import io.github.astronyd.astroanime.providers.AstroProviderHub
import io.github.astronyd.astroanime.providers.PlayResolveResult
import io.github.astronyd.astroanime.providers.PlaybackCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.time.Instant

private enum class TvSection { HOME, SEARCH, DISCOVER, LIBRARY, SETTINGS, ABOUT }

private data class TvTypeScale(
    val heroTitle: TextUnit,
    val pageTitle: TextUnit,
    val sectionTitle: TextUnit,
    val body: TextUnit,
    val meta: TextUnit,
    val posterWidth: Dp,
)

private fun tvScaleFor(density: TvDensity): TvTypeScale = when (density) {
    TvDensity.COMPACT -> TvTypeScale(30.sp, 22.sp, 18.sp, 14.sp, 12.sp, 148.dp)
    TvDensity.STANDARD -> TvTypeScale(34.sp, 25.sp, 20.sp, 15.sp, 13.sp, 164.dp)
    TvDensity.COMFORTABLE -> TvTypeScale(38.sp, 28.sp, 22.sp, 17.sp, 14.sp, 180.dp)
}

@Composable
fun AstroTvApp(
    repo: AstroRepository,
    privacyGate: PrivacyGate,
    http: OkHttpClient,
    providers: AstroProviderHub,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(AppSettings()) }
    var section by remember { mutableStateOf(TvSection.HOME) }
    var selectedAnime by remember { mutableStateOf<AnimeSummary?>(null) }
    var activePlayback by remember { mutableStateOf<PlaybackRequest?>(null) }
    var lastGoodPlayback by remember { mutableStateOf<PlaybackRequest?>(null) }
    var switchingAudio by remember { mutableStateOf(false) }
    var playerNotice by remember { mutableStateOf<String?>(null) }
    var unavailablePrompt by remember { mutableStateOf<Pair<ProviderEpisode, AudioMode>?>(null) }
    var switchSeq by remember { mutableIntStateOf(0) }
    var railFocused by remember { mutableStateOf(false) }

    var trending by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var seasonal by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var topRated by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }

    val library by repo.dao.observeLibrary().collectAsState(initial = emptyList())
    val history by repo.dao.observeHistory(40).collectAsState(initial = emptyList())

    LaunchedEffect(Unit) {
        try {
            val loaded = repo.loadSettings()
            settings = loaded
            privacyGate.update(loaded.privacy)
            trending = providers.discoverAnime("trending", 1, 18)
            seasonal = providers.discoverAnime("seasonal", 1, 18)
            topRated = providers.discoverAnime("top_rated", 1, 18)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LocalDiagnostics.record("TV_HOME_LOAD", "${t::class.simpleName}: ${t.message}")
        }
    }

    val lang = settings.languages.uiLanguage
    val scale = tvScaleFor(settings.tvDensity)

    LaunchedEffect(playerNotice) {
        if (playerNotice != null) {
            kotlinx.coroutines.delay(2500)
            playerNotice = null
        }
    }

    activePlayback?.let { req ->
        val hasOverride = req.anilistId?.let { settings.perAnimePrefs.containsKey(it) } == true
        TvPlayerScreen(
            request = req,
            lang = lang,
            http = http,
            switchingAudio = switchingAudio,
            playerNotice = playerNotice,
            hasAnimeOverride = hasOverride,
            unavailablePrompt = unavailablePrompt,
            onDismissUnavailable = { unavailablePrompt = null },
            onPickEpisodeWithMode = { ep, mode ->
                unavailablePrompt = null
                val seq = ++switchSeq
                switchingAudio = true
                scope.launch {
                    try {
                        val prefs = PreferenceResolver.resolveEffective(settings, req.anilistId, explicitAudioMode = mode)
                        val nextReq = providers.switchEpisodeAudioOrLoad(
                            current = req,
                            targetEpisode = ep,
                            targetMode = mode,
                            targetStudio = if (mode == AudioMode.RU_DUB) req.dubStudio ?: prefs.preferredDubStudio else null,
                            targetQuality = prefs.preferredQuality,
                            targetPositionMs = 0L,
                            targetPaused = false,
                            targetSpeed = req.playbackSpeed,
                            targetSubtitlePref = prefs.preferredSubtitle,
                            uiLang = lang,
                            strictLock = prefs.isStrictProviderLock,
                            rankingPolicy = settings.streaming.preferredSourcePolicy,
                        )
                        if (seq == switchSeq) {
                            switchingAudio = false
                            if (nextReq != null) {
                                lastGoodPlayback = req
                                activePlayback = nextReq
                            } else {
                                playerNotice = AstroStrings.get(lang, "player.switch_failed")
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (seq == switchSeq) {
                            switchingAudio = false
                            LocalDiagnostics.record("TV_EP_PICK", "${t::class.simpleName}: ${t.message}")
                            playerNotice = AstroStrings.get(lang, "player.switch_failed")
                        }
                    }
                }
            },
            onSelectServer = { srv, posMs, paused, spd, subPref ->
                val stream = ServerFallbackSelector.selectQuality(srv.streams, req.currentQuality)
                if (stream == null) {
                    playerNotice = AstroStrings.get(lang, "player.switch_failed")
                    return@TvPlayerScreen
                }
                lastGoodPlayback = req.copy(startPositionMs = posMs, startPaused = paused, playbackSpeed = spd, preferredSubtitle = subPref)
                activePlayback = req.copy(
                    sourceKind = srv.providerId,
                    uri = stream.url,
                    headers = stream.headers,
                    externalSubtitles = srv.subtitles.ifEmpty { req.externalSubtitles },
                    skipIntervals = srv.skipIntervals.ifEmpty { req.skipIntervals },
                    startPositionMs = posMs,
                    preferredAudio = AudioLanguageNormalizer.canonicalForMode(srv.audioMode),
                    preferredSubtitle = subPref,
                    availableStreams = srv.streams,
                    activeServerName = srv.serverName,
                    currentQuality = stream.quality,
                    maxVideoHeight = stream.maxHeight,
                    isDemuxedMaster = stream.isDemuxedMaster,
                    audioMode = srv.audioMode,
                    dubStudio = srv.dubStudio,
                    startPaused = paused,
                    playbackSpeed = spd,
                )
                playerNotice = "${AstroStrings.get(lang, "player.source_switched")}: ${srv.providerName}"
            },
            onRefreshSources = {
                scope.launch {
                    try {
                        val strictPid = if (req.strictSourceOnly) req.strictProviderId else null
                        val all = providers.resolveAllEpisodeServers(req.anilistId, req.malId, req.animeTitles, req.episodeNumber, req.seasonYear, strictPid)
                        if (all.isNotEmpty() && activePlayback?.streamReloadKey() == req.streamReloadKey()) {
                            activePlayback = activePlayback?.copy(
                                availableServers = (all + req.availableServers)
                                    .distinctBy { "${it.providerId}|${it.serverName}|${it.audioMode}|${it.audioLanguage}|${it.dubStudio.orEmpty()}" },
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        LocalDiagnostics.record("TV_SRC_REFRESH", "${t::class.simpleName}: ${t.message}")
                    }
                }
            },
            onSelectQuality = { st, posMs, paused, spd, subPref ->
                lastGoodPlayback = req.copy(startPositionMs = posMs, startPaused = paused, playbackSpeed = spd, preferredSubtitle = subPref)
                activePlayback = req.copy(
                    uri = st.url,
                    headers = st.headers,
                    startPositionMs = posMs,
                    currentQuality = st.quality,
                    maxVideoHeight = st.maxHeight,
                    isDemuxedMaster = st.isDemuxedMaster,
                    startPaused = paused,
                    playbackSpeed = spd,
                    preferredSubtitle = subPref,
                )
                val updated = settings.copy(languages = settings.languages.copy(preferredQuality = st.quality))
                settings = updated
                scope.launch { repo.saveSettings(updated) }
            },
            onEmbeddedAudioSelected = { mode, canonLang ->
                activePlayback = activePlayback?.copy(audioMode = mode, preferredAudio = canonLang)
            },
            onSelectAudioMode = { mode, studio, posMs, paused, spd, subPref ->
                val ep = req.episodes.firstOrNull { kotlin.math.abs(it.episodeNumber - req.episodeNumber) < 0.05 } ?: return@TvPlayerScreen
                val seq = ++switchSeq
                switchingAudio = true
                lastGoodPlayback = req.copy(startPositionMs = posMs, startPaused = paused, playbackSpeed = spd, preferredSubtitle = subPref)
                scope.launch {
                    try {
                        val prefs = PreferenceResolver.resolveEffective(settings, req.anilistId, explicitAudioMode = mode, explicitStudio = studio)
                        val nextReq = providers.switchEpisodeAudioOrLoad(
                            current = req,
                            targetEpisode = ep,
                            targetMode = mode,
                            targetStudio = studio ?: prefs.preferredDubStudio,
                            targetQuality = req.currentQuality,
                            targetPositionMs = posMs,
                            targetPaused = paused,
                            targetSpeed = spd,
                            targetSubtitlePref = subPref,
                            uiLang = lang,
                            explicitProviderId = prefs.preferredProviderId,
                            strictLock = prefs.isStrictProviderLock,
                            rankingPolicy = settings.streaming.preferredSourcePolicy,
                        )
                        if (seq == switchSeq) {
                            switchingAudio = false
                            if (nextReq != null) {
                                activePlayback = nextReq
                                val audioCode = AudioLanguageNormalizer.canonicalForMode(nextReq.audioMode)
                                val updated = settings.copy(languages = settings.languages.copy(primaryAudio = audioCode))
                                settings = updated
                                repo.saveSettings(updated)
                            } else {
                                playerNotice = AstroStrings.get(lang, "player.switch_failed")
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (seq == switchSeq) {
                            switchingAudio = false
                            LocalDiagnostics.record("TV_AUDIO_SWITCH", "${t::class.simpleName}: ${t.message}")
                            playerNotice = AstroStrings.get(lang, "player.switch_failed")
                        }
                    }
                }
            },
            onStepEpisode = { delta ->
                val idx = req.episodes.indexOfFirst { kotlin.math.abs(it.episodeNumber - req.episodeNumber) < 0.05 }
                val nextEp = if (idx >= 0) req.episodes.getOrNull(idx + delta) else null
                if (nextEp != null) {
                    val prefs = PreferenceResolver.resolveEffective(settings, req.anilistId, explicitAudioMode = req.audioMode)
                    if (req.audioMode in nextEp.availableModes || prefs.isStrictProviderLock) {
                        val seq = ++switchSeq
                        switchingAudio = true
                        scope.launch {
                            try {
                                val nextReq = providers.switchEpisodeAudioOrLoad(
                                    current = req,
                                    targetEpisode = nextEp,
                                    targetMode = prefs.audioMode,
                                    targetStudio = if (prefs.audioMode == AudioMode.RU_DUB) req.dubStudio ?: prefs.preferredDubStudio else null,
                                    targetQuality = prefs.preferredQuality,
                                    targetPositionMs = 0L,
                                    targetPaused = false,
                                    targetSpeed = req.playbackSpeed,
                                    targetSubtitlePref = prefs.preferredSubtitle,
                                    uiLang = lang,
                                    explicitProviderId = prefs.preferredProviderId,
                                    strictLock = prefs.isStrictProviderLock,
                                    rankingPolicy = settings.streaming.preferredSourcePolicy,
                                )
                                if (seq == switchSeq) {
                                    switchingAudio = false
                                    if (nextReq != null) {
                                        lastGoodPlayback = req
                                        activePlayback = nextReq
                                    } else {
                                        unavailablePrompt = nextEp to req.audioMode
                                    }
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                if (seq == switchSeq) {
                                    switchingAudio = false
                                    LocalDiagnostics.record("TV_EP_STEP", "${t::class.simpleName}: ${t.message}")
                                    playerNotice = AstroStrings.get(lang, "player.switch_failed")
                                }
                            }
                        }
                    } else {
                        unavailablePrompt = nextEp to req.audioMode
                    }
                }
            },
            onPreloadNextEpisode = { nextEp ->
                if (!settings.privacy.offlineMode &&
                    settings.streaming.preloadNextEpisode &&
                    (!settings.streaming.preloadWifiOnly || PlaybackCoordinator.isUnmeteredNetwork(context))
                ) {
                    scope.launch {
                        runCatching {
                            val prefs = PreferenceResolver.resolveEffective(settings, req.anilistId, explicitAudioMode = req.audioMode)
                            providers.resolveEpisodeForPlayback(
                                anilistId = req.anilistId,
                                malId = req.malId,
                                titles = req.animeTitles,
                                episodeNumber = nextEp.episodeNumber,
                                seasonYear = req.seasonYear,
                                prefs = prefs,
                                rankingPolicy = settings.streaming.preferredSourcePolicy,
                                cachedEpisode = nextEp,
                            )
                        }
                    }
                }
            },
            onRememberAudioLang = { audioCode ->
                val canon = AudioLanguageNormalizer.normalize(audioCode) ?: audioCode
                val updated = settings.copy(languages = settings.languages.copy(primaryAudio = canon))
                settings = updated
                scope.launch { repo.saveSettings(updated) }
            },
            onRememberSubtitleLang = { subCode ->
                val updated = settings.copy(languages = settings.languages.copy(primarySubtitle = subCode))
                settings = updated
                scope.launch { repo.saveSettings(updated) }
            },
            onRememberSpeed = { spd ->
                if (settings.streaming.rememberSpeed) {
                    val updated = settings.copy(savedPlaybackSpeed = spd)
                    settings = updated
                    scope.launch { repo.saveSettings(updated) }
                }
            },
            onRememberForAnime = { mode, pid, studio, sub, qual ->
                req.anilistId?.let { aid ->
                    val updated = PlaybackCoordinator.withPerAnimeOverride(settings, aid, mode, pid, studio, sub, qual)
                    settings = updated
                    scope.launch { repo.saveSettings(updated) }
                }
            },
            onSetAsGlobalDefault = { mode, pid, studio, sub, qual ->
                val updated = PlaybackCoordinator.withGlobalDefaults(settings, mode, pid, studio, sub, qual)
                settings = updated
                scope.launch { repo.saveSettings(updated) }
            },
            onResetAnimeOverride = {
                req.anilistId?.let { aid ->
                    val updated = PlaybackCoordinator.withoutPerAnimeOverride(settings, aid)
                    settings = updated
                    scope.launch { repo.saveSettings(updated) }
                }
            },
            onStreamError = { _ ->
                val fallback = lastGoodPlayback
                if (fallback != null && fallback.streamReloadKey() != req.streamReloadKey()) {
                    lastGoodPlayback = null
                    playerNotice = AstroStrings.get(lang, "player.switch_failed")
                    activePlayback = fallback
                } else {
                    playerNotice = AstroStrings.get(lang, "player.switch_failed")
                }
            },
            onSaveProgress = { posMs, durMs ->
                scope.launch {
                    runCatching {
                        repo.dao.upsertHistory(
                            WatchHistoryEntity(
                                mediaKey = req.mediaKey,
                                episodeNumber = req.episodeNumber,
                                title = req.title,
                                coverUrl = req.coverUrl,
                                episodeTitle = req.episodeTitle,
                                sourceKind = req.sourceKind,
                                sourceRef = req.uri,
                                positionSeconds = posMs / 1000.0,
                                durationSeconds = durMs / 1000.0,
                                audioLanguage = AudioLanguageNormalizer.canonicalForMode(req.audioMode),
                                subtitleLanguage = req.preferredSubtitle,
                                watchedAt = Instant.now().toString(),
                            ),
                        )
                    }
                }
            },
            onExit = {
                switchSeq++
                switchingAudio = false
                lastGoodPlayback = null
                unavailablePrompt = null
                playerNotice = null
                activePlayback = null
            },
        )
        return
    }

    val detail = selectedAnime
    if (detail != null) {
        BackHandler { selectedAnime = null }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(AstroPalette.Obsidian)
                .padding(horizontal = 36.dp, vertical = 24.dp),
        ) {
            TvAnimeDetailView(
                anime = detail,
                settings = settings,
                history = history,
                scale = scale,
                providers = providers,
                onSaveLibrary = { status, fav ->
                    scope.launch {
                        runCatching {
                            repo.dao.upsertLibrary(
                                LibraryEntity(
                                    mediaKey = "anilist:${detail.id}",
                                    anilistId = detail.id,
                                    malId = detail.malId,
                                    title = detail.localizedTitle(lang),
                                    coverUrl = detail.coverUrl,
                                    status = status,
                                    favorite = fav,
                                    totalEpisodes = detail.episodes,
                                ),
                            )
                        }
                    }
                },
                onOpenSettings = {
                    selectedAnime = null
                    section = TvSection.SETTINGS
                },
                onBack = { selectedAnime = null },
                onPlay = { activePlayback = it },
            )
        }
        return
    }

    val railWidth by animateDpAsState(if (railFocused) 208.dp else 64.dp, label = "rail-w")

    Box(modifier = Modifier.fillMaxSize().background(AstroPalette.Obsidian)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 84.dp, end = 32.dp, top = 20.dp, bottom = 20.dp),
        ) {
            when (section) {
                TvSection.HOME -> TvHomeView(
                    settings = settings,
                    scale = scale,
                    trending = trending,
                    seasonal = seasonal,
                    topRated = topRated,
                    history = history,
                    library = library,
                    onSelectAnime = { selectedAnime = it },
                    onResume = { h -> activePlayback = PlaybackCoordinator.resumeHistoryRequest(h, settings) },
                )
                TvSection.SEARCH -> Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(AstroStrings.get(lang, "discover.search"), color = Color.White, fontSize = scale.pageTitle, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(AstroStrings.get(lang, "discover.search_placeholder")) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TvRemoteButton(
                            label = AstroStrings.get(lang, "discover.search"),
                            selected = true,
                            onClick = { scope.launch { searchResults = providers.searchAnime(searchQuery) } },
                        )
                    }
                    TvPosterRow(AstroStrings.get(lang, "nav.discover"), searchResults.ifEmpty { trending }, settings, scale) { selectedAnime = it }
                }
                TvSection.DISCOVER -> LazyColumn(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    item { Text(AstroStrings.get(lang, "nav.discover"), color = Color.White, fontSize = scale.pageTitle, fontWeight = FontWeight.Bold) }
                    if (trending.isNotEmpty()) item { TvPosterRow(AstroStrings.get(lang, "home.trending"), trending, settings, scale) { selectedAnime = it } }
                    if (seasonal.isNotEmpty()) item { TvPosterRow(AstroStrings.get(lang, "home.seasonal"), seasonal, settings, scale) { selectedAnime = it } }
                    if (topRated.isNotEmpty()) item { TvPosterRow("Top Rated", topRated, settings, scale) { selectedAnime = it } }
                }
                TvSection.LIBRARY -> LazyColumn(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    item { Text("${AstroStrings.get(lang, "nav.library")} (${library.size})", color = Color.White, fontSize = scale.pageTitle, fontWeight = FontWeight.Bold) }
                    if (history.isNotEmpty()) {
                        item {
                            Text(AstroStrings.get(lang, "home.continue"), color = AstroPalette.VioletSoft, fontSize = scale.sectionTitle, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
                                items(history, key = { "${it.mediaKey}:${it.episodeNumber}:${it.watchedAt}" }) { h ->
                                    TvFocusCard(
                                        title = h.title,
                                        subtitle = "${AstroStrings.get(lang, "detail.episode")} ${h.episodeNumber.toInt()} · ${formatPlaybackTime((h.positionSeconds * 1000).toLong())}",
                                        coverUrl = h.coverUrl,
                                        showRemote = !settings.privacy.offlineMode && settings.privacy.allowRemoteArtwork,
                                        cardWidth = scale.posterWidth,
                                        scale = scale,
                                        onClick = { activePlayback = PlaybackCoordinator.resumeHistoryRequest(h, settings) },
                                    )
                                }
                            }
                        }
                    }
                    if (library.isEmpty() && history.isEmpty()) {
                        item { Text("Your local anime library is empty. Open any title to Save or Favorite.", color = AstroPalette.TextSecondary, fontSize = scale.body) }
                    }
                }
                TvSection.SETTINGS -> TvSettingsView(
                    settings = settings,
                    scale = scale,
                    blockedRequests = privacyGate.blockedRequests(),
                    repo = repo,
                    onSave = { next ->
                        settings = next
                        privacyGate.update(next.privacy)
                        scope.launch { repo.saveSettings(next) }
                    },
                    onSettingsReloaded = { reloaded ->
                        settings = reloaded
                        privacyGate.update(reloaded.privacy)
                    },
                )
                TvSection.ABOUT -> TvAboutView(scale)
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(railWidth)
                .fillMaxHeight()
                .background(AstroPalette.Surface.copy(alpha = if (railFocused) 0.98f else 0.92f))
                .padding(horizontal = 10.dp, vertical = 20.dp)
                .onFocusChanged { railFocused = it.hasFocus }
                .zIndex(5f),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    AstroLogo(size = 34.dp)
                    if (railFocused) {
                        Text("astroAnime", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(8.dp))
                val navList = listOf(
                    Triple(TvSection.HOME, Icons.Default.Home, AstroStrings.get(lang, "nav.home")),
                    Triple(TvSection.SEARCH, Icons.Default.Search, AstroStrings.get(lang, "discover.search")),
                    Triple(TvSection.DISCOVER, Icons.Default.Explore, AstroStrings.get(lang, "nav.discover")),
                    Triple(TvSection.LIBRARY, Icons.Default.Bookmark, AstroStrings.get(lang, "nav.library")),
                    Triple(TvSection.SETTINGS, Icons.Default.Settings, AstroStrings.get(lang, "nav.settings")),
                    Triple(TvSection.ABOUT, Icons.Default.Info, AstroStrings.get(lang, "nav.about")),
                )
                navList.forEach { (id, icon, label) ->
                    TvCompactNavItem(
                        icon = icon,
                        label = label,
                        expanded = railFocused,
                        selected = section == id,
                        onClick = { section = id },
                    )
                }
            }
            if (railFocused) {
                TvCreatorLinkButton(compact = true)
            }
        }
    }
}

@Composable
private fun TvCompactNavItem(icon: ImageVector, label: String, expanded: Boolean, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        color = when {
            focused -> AstroPalette.Violet
            selected -> AstroPalette.Violet.copy(alpha = 0.28f)
            else -> Color.Transparent
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(width = if (focused) 2.dp else 0.dp, color = if (focused) AstroPalette.ElectricBlue else Color.Transparent, shape = RoundedCornerShape(12.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick),
    ) {
        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = label, tint = if (focused || selected) Color.White else AstroPalette.TextSecondary, modifier = Modifier.size(22.dp))
            if (expanded) {
                Text(label, color = if (focused || selected) Color.White else AstroPalette.TextSecondary, fontSize = 14.sp, fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TvHomeView(
    settings: AppSettings,
    scale: TvTypeScale,
    trending: List<AnimeSummary>,
    seasonal: List<AnimeSummary>,
    topRated: List<AnimeSummary>,
    history: List<WatchHistoryEntity>,
    library: List<LibraryEntity>,
    onSelectAnime: (AnimeSummary) -> Unit,
    onResume: (WatchHistoryEntity) -> Unit,
) {
    val lang = settings.languages.uiLanguage
    val showRemote = !settings.privacy.offlineMode && settings.privacy.allowRemoteArtwork
    LazyColumn(verticalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        trending.firstOrNull()?.let { hero ->
            item {
                Box(modifier = Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(20.dp)).background(AstroPalette.Surface)) {
                    if (showRemote && (hero.bannerUrl ?: hero.coverUrl) != null) {
                        AsyncImage(model = hero.bannerUrl ?: hero.coverUrl, contentDescription = hero.localizedTitle(lang), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Box(
                        modifier = Modifier.fillMaxSize().background(
                            Brush.horizontalGradient(listOf(AstroPalette.Obsidian.copy(alpha = 0.96f), AstroPalette.Obsidian.copy(alpha = 0.72f), Color.Transparent)),
                        ),
                    )
                    Column(modifier = Modifier.align(Alignment.CenterStart).fillMaxWidth(0.58f).padding(28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            listOfNotNull(
                                AstroStrings.get(lang, "home.featured"),
                                hero.seasonYear?.toString(),
                                hero.episodes?.let { "$it ep" },
                                hero.genres.take(2).joinToString(" · ").takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            color = AstroPalette.ElectricBlue,
                            fontSize = scale.meta,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(hero.localizedTitle(lang), color = Color.White, fontSize = scale.heroTitle, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        hero.description?.let { Text(it, color = AstroPalette.TextSecondary, fontSize = scale.body, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        Spacer(Modifier.height(4.dp))
                        TvRemoteButton(label = AstroStrings.get(lang, "home.episodes_details"), selected = true, onClick = { onSelectAnime(hero) })
                    }
                }
            }
        }
        if (history.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AstroStrings.get(lang, "home.continue"), color = Color.White, fontSize = scale.sectionTitle, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
                        items(history.take(10), key = { "${it.mediaKey}:${it.episodeNumber}:${it.watchedAt}" }) { h ->
                            TvFocusCard(
                                title = h.title,
                                subtitle = "${AstroStrings.get(lang, "detail.episode")} ${h.episodeNumber.toInt()} · ${formatPlaybackTime((h.positionSeconds * 1000).toLong())}",
                                coverUrl = h.coverUrl,
                                showRemote = showRemote,
                                cardWidth = scale.posterWidth,
                                scale = scale,
                                onClick = { onResume(h) },
                            )
                        }
                    }
                }
            }
        }
        if (trending.isNotEmpty()) item { TvPosterRow(AstroStrings.get(lang, "home.trending"), trending, settings, scale, onSelectAnime) }
        if (seasonal.isNotEmpty()) item { TvPosterRow(AstroStrings.get(lang, "home.seasonal"), seasonal, settings, scale, onSelectAnime) }
        if (topRated.isNotEmpty()) item { TvPosterRow("Top Rated", topRated, settings, scale, onSelectAnime) }
        val favs = library.filter { it.favorite }
        if (favs.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AstroStrings.get(lang, "home.favorites"), color = Color.White, fontSize = scale.sectionTitle, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
                        items(favs, key = { it.mediaKey }) { f ->
                            TvFocusCard(title = f.title, subtitle = f.status, coverUrl = f.coverUrl, showRemote = showRemote, cardWidth = scale.posterWidth, scale = scale, onClick = {})
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvPosterRow(title: String, items: List<AnimeSummary>, settings: AppSettings, scale: TvTypeScale, onSelect: (AnimeSummary) -> Unit) {
    val lang = settings.languages.uiLanguage
    val showRemote = !settings.privacy.offlineMode && settings.privacy.allowRemoteArtwork
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = Color.White, fontSize = scale.sectionTitle, fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)) {
            items(items, key = { it.id }) { anime ->
                TvFocusCard(
                    title = anime.localizedTitle(lang),
                    subtitle = "${anime.format ?: "ANIME"}${anime.episodes?.let { " · $it ep" } ?: ""}",
                    coverUrl = anime.coverUrl,
                    showRemote = showRemote,
                    cardWidth = scale.posterWidth,
                    scale = scale,
                    onClick = { onSelect(anime) },
                )
            }
        }
    }
}

@Composable
private fun TvFocusCard(
    title: String,
    subtitle: String,
    coverUrl: String?,
    showRemote: Boolean,
    cardWidth: Dp,
    scale: TvTypeScale,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val cardScale by animateFloatAsState(if (focused) 1.06f else 1.0f, label = "poster-scale")
    Surface(
        color = AstroPalette.Surface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .width(cardWidth)
            .zIndex(if (focused) 3f else 0f)
            .scale(cardScale)
            .border(width = if (focused) 2.dp else 1.dp, color = if (focused) AstroPalette.ElectricBlue else Color.White.copy(alpha = 0.08f), shape = RoundedCornerShape(14.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick),
    ) {
        Column {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(AstroPalette.SurfaceElevated), contentAlignment = Alignment.Center) {
                if (showRemote && coverUrl != null) {
                    AsyncImage(model = coverUrl, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Text(title, color = AstroPalette.TextSecondary, fontSize = scale.meta, modifier = Modifier.padding(10.dp))
                }
            }
            Column(Modifier.padding(10.dp)) {
                Text(title, color = Color.White, fontSize = scale.body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = AstroPalette.TextSecondary, fontSize = scale.meta, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TvAnimeDetailView(
    anime: AnimeSummary,
    settings: AppSettings,
    history: List<WatchHistoryEntity>,
    scale: TvTypeScale,
    providers: AstroProviderHub,
    onSaveLibrary: (String, Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    onPlay: (PlaybackRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val uiLang = settings.languages.uiLanguage
    val basePrefs = remember(anime.id, settings) { PreferenceResolver.resolveEffective(settings, anime.id) }
    var resolutionState by remember(anime.id) { mutableStateOf<ResolutionState<List<ProviderEpisode>>>(ResolutionState.ResolvingSources()) }
    var selectedMode by remember(anime.id) { mutableStateOf(basePrefs.audioMode) }
    var selectedGroupIdx by remember(anime.id) { mutableIntStateOf(0) }
    var streamLaunchError by remember(anime.id) { mutableStateOf<String?>(null) }
    var altPickerEp by remember(anime.id) { mutableStateOf<ProviderEpisode?>(null) }
    var altServers by remember(anime.id) { mutableStateOf<List<ResolvedServer>>(emptyList()) }
    var launchingEp by remember { mutableStateOf<Double?>(null) }
    var reloadNonce by remember(anime.id) { mutableIntStateOf(0) }

    LaunchedEffect(anime.id, reloadNonce, basePrefs.isStrictProviderLock, basePrefs.preferredProviderId) {
        resolutionState = ResolutionState.ResolvingSources("Loading episodes & sources...")
        val state = try {
            providers.resolveEpisodesState(
                anime = anime,
                strictProviderId = if (basePrefs.isStrictProviderLock) basePrefs.preferredProviderId else null,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LocalDiagnostics.record("TV_DETAIL_LOAD", "${t::class.simpleName}: ${t.message}")
            ResolutionState.RecoverableError(t.message ?: "Failed resolving streams")
        }
        resolutionState = state
        if (state is ResolutionState.Ready && !basePrefs.isStrictProviderLock) {
            val modes = state.data.flatMap { it.availableModes }.toSet()
            if (selectedMode !in modes) {
                selectedMode = listOf(basePrefs.audioMode, AudioMode.SUB, AudioMode.DUB, AudioMode.RU_DUB)
                    .firstOrNull { it in modes } ?: AudioMode.SUB
            }
        }
    }

    val episodes = (resolutionState as? ResolutionState.Ready)?.data.orEmpty()
    val modes = episodes.flatMap { it.availableModes }.toSet()
    val extraRuTitle = episodes.firstNotNullOfOrNull { it.animeTitleRu }
    val localizedAnimeTitle = anime.localizedTitle(uiLang, extraRuTitle)
    val chunkSize = 25
    val epGroups = if (episodes.size > chunkSize) episodes.chunked(chunkSize) else if (episodes.isNotEmpty()) listOf(episodes) else emptyList()
    val visibleEpisodes = epGroups.getOrElse(selectedGroupIdx.coerceIn(0, (epGroups.size - 1).coerceAtLeast(0))) { episodes }

    fun launchTvEpisode(ep: ProviderEpisode, resumeMs: Long = 0L) {
        if (launchingEp != null) return
        launchingEp = ep.episodeNumber
        streamLaunchError = null
        altPickerEp = null
        val prefs = PreferenceResolver.resolveEffective(settings, anime.id, explicitAudioMode = selectedMode)
        val titles = listOfNotNull(anime.titleRomaji, anime.titleEnglish, anime.titleNative) + anime.synonyms
        scope.launch {
            try {
                when (
                    val res = providers.resolveEpisodeForPlayback(
                        anilistId = anime.id,
                        malId = anime.malId,
                        titles = titles,
                        episodeNumber = ep.episodeNumber,
                        seasonYear = anime.seasonYear,
                        prefs = prefs,
                        rankingPolicy = settings.streaming.preferredSourcePolicy,
                        cachedEpisode = ep,
                    )
                ) {
                    is PlayResolveResult.Success -> {
                        onPlay(PlaybackCoordinator.buildPlaybackRequest(anime, episodes, ep, res, prefs, settings, uiLang, resumeMs))
                    }
                    is PlayResolveResult.Failure -> {
                        streamLaunchError = PlaybackCoordinator.strictErrorText(res.outcome, uiLang).ifBlank { res.message }
                        altPickerEp = ep
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                LocalDiagnostics.record("TV_LAUNCH_EP", "${t::class.simpleName}: ${t.message}")
                streamLaunchError = t.message ?: AstroStrings.get(uiLang, "detail.error")
            } finally {
                launchingEp = null
            }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Top) {
                if (!settings.privacy.offlineMode && anime.coverUrl != null) {
                    AsyncImage(model = anime.coverUrl, contentDescription = localizedAnimeTitle, contentScale = ContentScale.Crop, modifier = Modifier.width(142.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        TvRemoteButton(label = AstroStrings.get(uiLang, "detail.back"), compact = true, onClick = onBack)
                        Text(
                            listOfNotNull(
                                anime.format,
                                anime.seasonYear?.toString(),
                                anime.episodes?.let { "$it ep" },
                                if (basePrefs.isStrictProviderLock) "Strict: ${basePrefs.preferredProviderId?.uppercase()}" else null,
                            ).joinToString(" · "),
                            color = AstroPalette.ElectricBlue,
                            fontSize = scale.meta,
                        )
                    }
                    Text(localizedAnimeTitle, color = Color.White, fontSize = scale.pageTitle, fontWeight = FontWeight.Bold, maxLines = 2)
                    anime.description?.let { Text(it, color = AstroPalette.TextSecondary, fontSize = scale.body, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val qpTarget = if (settings.streaming.quickPlayEnabled) {
                            PlaybackCoordinator.pickQuickPlayTarget(anime.id, episodes, history, selectedMode)
                        } else null
                        if (qpTarget != null) {
                            TvRemoteButton(
                                label = "▶ ${AstroStrings.get(uiLang, "detail.quick_play")} Ep ${qpTarget.first.episodeNumber.toInt()}",
                                selected = true,
                                onClick = { launchTvEpisode(qpTarget.first, qpTarget.second) },
                            )
                        } else {
                            episodes.firstOrNull { selectedMode in it.availableModes || basePrefs.isStrictProviderLock }?.let { ep1 ->
                                TvRemoteButton(label = "▶ ${AstroStrings.get(uiLang, "detail.play")} Ep ${ep1.episodeNumber.toInt()}", selected = true, onClick = { launchTvEpisode(ep1) })
                            }
                        }
                        TvRemoteButton(label = AstroStrings.get(uiLang, "detail.save_watching"), compact = true, onClick = { onSaveLibrary("WATCHING", false) })
                        TvRemoteButton(label = AstroStrings.get(uiLang, "detail.favorite"), compact = true, onClick = { onSaveLibrary("WATCHING", true) })
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(AudioMode.SUB to "SUB", AudioMode.DUB to "ENG DUB", AudioMode.RU_DUB to "RU DUB").forEach { (m, lbl) ->
                    val enabled = m in modes || basePrefs.isStrictProviderLock
                    TvRemoteButton(
                        label = if (enabled) lbl else "$lbl (Unavailable)",
                        selected = selectedMode == m,
                        compact = true,
                        onClick = { if (enabled) selectedMode = m },
                    )
                }
            }
        }

        streamLaunchError?.let { err ->
            item {
                Surface(color = AstroPalette.HeartRed.copy(alpha = 0.25f), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(err, color = Color.White, fontSize = scale.body, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            altPickerEp?.let { failEp ->
                                TvRemoteButton(label = AstroStrings.get(uiLang, "detail.retry"), compact = true, onClick = { launchTvEpisode(failEp) })
                                TvRemoteButton(
                                    label = AstroStrings.get(uiLang, "strict.pick_other"),
                                    compact = true,
                                    onClick = {
                                        scope.launch {
                                            val titles = listOfNotNull(anime.titleRomaji, anime.titleEnglish, anime.titleNative) + anime.synonyms
                                            altServers = providers.resolveAllEpisodeServers(anime.id, anime.malId, titles, failEp.episodeNumber, anime.seasonYear, strictProviderId = null)
                                        }
                                    },
                                )
                            }
                            TvRemoteButton(label = AstroStrings.get(uiLang, "strict.change_prefs"), compact = true, onClick = onOpenSettings)
                        }
                        if (altServers.isNotEmpty() && altPickerEp != null) {
                            altServers.forEach { srv ->
                                TvRemoteButton(
                                    label = "${srv.providerName} · ${srv.audioMode.name} (${srv.audioLanguage.uppercase()})",
                                    selected = true,
                                    compact = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        val st = ServerFallbackSelector.selectQuality(srv.streams, settings.languages.preferredQuality) ?: return@TvRemoteButton
                                        val res = PlayResolveResult.Success(srv, st, altServers, srv.skipIntervals)
                                        onPlay(PlaybackCoordinator.buildPlaybackRequest(anime, episodes, altPickerEp!!, res, basePrefs, settings, uiLang))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        when (val st = resolutionState) {
            is ResolutionState.LoadingMetadata, is ResolutionState.ResolvingSources, is ResolutionState.Idle -> {
                item { Text(AstroStrings.get(uiLang, "detail.resolving"), color = AstroPalette.ElectricBlue, fontSize = scale.body) }
                items(4) { Box(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(10.dp)).background(AstroPalette.Surface)) }
            }
            is ResolutionState.Unreleased -> {
                item {
                    Surface(color = AstroPalette.Surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(AstroStrings.get(uiLang, "detail.unreleased"), color = Color.White, fontSize = scale.sectionTitle, fontWeight = FontWeight.SemiBold)
                            st.releaseInfo?.let { Text(it, color = AstroPalette.ElectricBlue, fontSize = scale.body) }
                        }
                    }
                }
            }
            is ResolutionState.Timeout, is ResolutionState.RecoverableError, is ResolutionState.NoEpisodes, is ResolutionState.Offline, is ResolutionState.NoCompatibleSource -> {
                item {
                    Surface(color = AstroPalette.Surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val msg = when (st) {
                                is ResolutionState.Timeout -> AstroStrings.get(uiLang, "detail.timeout")
                                is ResolutionState.Offline -> AstroStrings.get(uiLang, "home.offline")
                                is ResolutionState.RecoverableError -> st.message
                                else -> AstroStrings.get(uiLang, "detail.no_episodes_available")
                            }
                            Text(msg, color = AstroPalette.TextSecondary, fontSize = scale.body)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                TvRemoteButton(label = AstroStrings.get(uiLang, "detail.retry"), selected = true, onClick = { reloadNonce++ })
                                TvRemoteButton(label = AstroStrings.get(uiLang, "strict.change_prefs"), compact = true, onClick = onOpenSettings)
                            }
                        }
                    }
                }
            }
            is ResolutionState.Ready -> {
                if (epGroups.size > 1) {
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(epGroups.size) { gIdx ->
                                val f = epGroups[gIdx].first().episodeNumber.toInt()
                                val l = epGroups[gIdx].last().episodeNumber.toInt()
                                TvRemoteButton(label = "$f–$l", selected = selectedGroupIdx == gIdx, compact = true, onClick = { selectedGroupIdx = gIdx })
                            }
                        }
                    }
                }
                items(visibleEpisodes, key = { "${it.providerId}:${it.releaseId}:${it.episodeNumber}" }) { ep ->
                    val epLocalizedTitle = ep.localizedTitle(uiLang)
                    val busy = launchingEp == ep.episodeNumber
                    val enabled = (selectedMode in ep.availableModes || basePrefs.isStrictProviderLock) && launchingEp == null
                    TvRemoteButton(
                        label = "${if (busy) "..." else AstroStrings.get(uiLang, "detail.play")} · ${AstroStrings.get(uiLang, "detail.episode")} ${ep.episodeNumber.toInt()} — $epLocalizedTitle (${ep.availableModes.joinToString("/") { it.name }})",
                        selected = false,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { if (enabled) launchTvEpisode(ep) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TvSettingsView(
    settings: AppSettings,
    scale: TvTypeScale,
    blockedRequests: Long,
    repo: AstroRepository,
    onSave: (AppSettings) -> Unit,
    onSettingsReloaded: (AppSettings) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lang = settings.languages.uiLanguage
    var diagTick by remember { mutableIntStateOf(0) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var backupError by remember { mutableStateOf(false) }
    val diagText = remember(diagTick) { LocalDiagnostics.exportText(12) }
    val streaming = settings.streaming

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val json = withContext(Dispatchers.IO) { repo.exportBackupJson() }
                withContext(Dispatchers.IO) { AstroBackupFiles.writeBackupUri(context, uri, json) }
            }.onSuccess {
                backupError = false
                backupStatus = "Backup exported cleanly (credentials excluded)."
            }.onFailure { err ->
                backupError = true
                backupStatus = "Export failed: ${err.message ?: err.javaClass.simpleName}"
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val raw = withContext(Dispatchers.IO) { AstroBackupFiles.readStreamBounded(context, uri) }
                val res = withContext(Dispatchers.IO) { repo.importBackupJson(raw) }
                val reloaded = withContext(Dispatchers.IO) { repo.loadSettings() }
                onSettingsReloaded(reloaded)
                res
            }.onSuccess { res ->
                backupError = false
                backupStatus = "Restored ${res.libraryRestored} library, ${res.historyRestored} history entries."
            }.onFailure { err ->
                backupError = true
                backupStatus = "Import failed: ${err.message ?: err.javaClass.simpleName}"
            }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Text(AstroStrings.get(lang, "settings.streaming"), color = Color.White, fontSize = scale.pageTitle, fontWeight = FontWeight.Bold) }

        item {
            Text(AstroStrings.get(lang, "settings.pref_audio"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("ja" to "SUB (ja)", "en" to "ENG DUB (en)", "ru" to "RU DUB (ru)").forEach { (code, lbl) ->
                    TvRemoteButton(
                        label = lbl,
                        selected = settings.languages.primaryAudio == code,
                        compact = true,
                        onClick = { onSave(settings.copy(languages = settings.languages.copy(primaryAudio = code))) },
                    )
                }
            }
        }

        item {
            Text(AstroStrings.get(lang, "settings.pref_sub"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("en" to "English", "ru" to "Russian", "ja" to "Japanese", "no" to "Off").forEach { (code, lbl) ->
                    TvRemoteButton(
                        label = lbl,
                        selected = settings.languages.primarySubtitle == code,
                        compact = true,
                        onClick = { onSave(settings.copy(languages = settings.languages.copy(primarySubtitle = code))) },
                    )
                }
            }
        }

        item {
            Text(AstroStrings.get(lang, "settings.pref_source"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvRemoteButton(
                    label = "Auto",
                    selected = streaming.preferredProviderId == null && streaming.preferredSourcePolicy == PreferredSourcePolicy.AUTOMATIC,
                    compact = true,
                    onClick = { onSave(settings.copy(streaming = streaming.copy(preferredProviderId = null, preferredSourcePolicy = PreferredSourcePolicy.AUTOMATIC))) },
                )
                TvRemoteButton(
                    label = "Fastest",
                    selected = streaming.preferredProviderId == null && streaming.preferredSourcePolicy == PreferredSourcePolicy.FASTEST,
                    compact = true,
                    onClick = { onSave(settings.copy(streaming = streaming.copy(preferredProviderId = null, preferredSourcePolicy = PreferredSourcePolicy.FASTEST))) },
                )
                listOf("anizone" to "AniZone", "zoko" to "Zoko", "aniliberty" to "AniLiberty", "animevost" to "AnimeVost").forEach { (pid, lbl) ->
                    TvRemoteButton(
                        label = lbl,
                        selected = streaming.preferredProviderId == pid,
                        compact = true,
                        onClick = { onSave(settings.copy(streaming = streaming.copy(preferredProviderId = pid, preferredSourcePolicy = PreferredSourcePolicy.SPECIFIC))) },
                    )
                }
            }
        }

        item {
            Text(AstroStrings.get(lang, "settings.source_behavior"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SourceBehavior.STRICT_ONLY to "Strict Only",
                    SourceBehavior.PREFER_WITH_FALLBACK to "Prefer + Fallback",
                    SourceBehavior.AUTOMATIC_BEST to "Auto Best",
                ).forEach { (beh, lbl) ->
                    TvRemoteButton(
                        label = lbl,
                        selected = streaming.sourceBehavior == beh,
                        compact = true,
                        onClick = { onSave(settings.copy(streaming = streaming.copy(sourceBehavior = beh))) },
                    )
                }
            }
        }

        item {
            Text(AstroStrings.get(lang, "settings.pref_quality"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("auto" to "Auto", "1080p" to "1080p", "720p" to "720p", "480p" to "480p", "highest" to "Highest").forEach { (q, lbl) ->
                    TvRemoteButton(
                        label = lbl,
                        selected = settings.languages.preferredQuality == q,
                        compact = true,
                        onClick = { onSave(settings.copy(languages = settings.languages.copy(preferredQuality = q))) },
                    )
                }
            }
        }

        item {
            Text("${AstroStrings.get(lang, "settings.skip_op")} & ${AstroStrings.get(lang, "settings.skip_ed")}", color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(SkipActionMode.DISABLED to "OP: Off", SkipActionMode.SHOW_BUTTON to "OP: Button", SkipActionMode.AUTO_SKIP to "OP: Auto").forEach { (m, lbl) ->
                    TvRemoteButton(label = lbl, selected = streaming.skipOpeningMode == m, compact = true, onClick = { onSave(settings.copy(streaming = streaming.copy(skipOpeningMode = m))) })
                }
                listOf(SkipActionMode.DISABLED to "ED: Off", SkipActionMode.SHOW_BUTTON to "ED: Button", SkipActionMode.AUTO_SKIP to "ED: Auto").forEach { (m, lbl) ->
                    TvRemoteButton(label = lbl, selected = streaming.skipEndingMode == m, compact = true, onClick = { onSave(settings.copy(streaming = streaming.copy(skipEndingMode = m))) })
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvRemoteButton(label = "${AstroStrings.get(lang, "settings.autoplay_next")}: ${if (settings.autoplayNext) "ON" else "OFF"}", selected = settings.autoplayNext, compact = true, onClick = { onSave(settings.copy(autoplayNext = !settings.autoplayNext)) })
                TvRemoteButton(label = "${AstroStrings.get(lang, "settings.preload_next")}: ${if (streaming.preloadNextEpisode) "ON" else "OFF"}", selected = streaming.preloadNextEpisode, compact = true, onClick = { onSave(settings.copy(streaming = streaming.copy(preloadNextEpisode = !streaming.preloadNextEpisode))) })
                TvRemoteButton(label = "${AstroStrings.get(lang, "settings.quick_play")}: ${if (streaming.quickPlayEnabled) "ON" else "OFF"}", selected = streaming.quickPlayEnabled, compact = true, onClick = { onSave(settings.copy(streaming = streaming.copy(quickPlayEnabled = !streaming.quickPlayEnabled))) })
                TvRemoteButton(label = AstroStrings.get(lang, "settings.reset_defaults"), compact = true, onClick = { onSave(settings.copy(streaming = StreamingPlaybackPreferences())); ProviderPerfTracker.reset() })
            }
        }

        item {
            Text(AstroStrings.get(lang, "settings.privacy"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvRemoteButton(
                    label = "${AstroStrings.get(lang, "settings.offline")}: ${if (settings.privacy.offlineMode) "ON" else "OFF"} ($blockedRequests blocked)",
                    selected = settings.privacy.offlineMode,
                    compact = true,
                    onClick = { onSave(settings.copy(privacy = settings.privacy.copy(offlineMode = !settings.privacy.offlineMode))) },
                )
                TvRemoteButton(label = "English", selected = lang == "en", compact = true, onClick = { onSave(settings.copy(languages = settings.languages.copy(uiLanguage = "en"))) })
                TvRemoteButton(label = "Русский", selected = lang == "ru", compact = true, onClick = { onSave(settings.copy(languages = settings.languages.copy(uiLanguage = "ru"))) })
            }
        }

        item {
            Text(AstroStrings.get(lang, "tv.density"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    TvDensity.COMPACT to AstroStrings.get(lang, "tv.density_compact"),
                    TvDensity.STANDARD to AstroStrings.get(lang, "tv.density_standard"),
                    TvDensity.COMFORTABLE to AstroStrings.get(lang, "tv.density_comfortable"),
                ).forEach { (d, lbl) ->
                    TvRemoteButton(label = lbl, selected = settings.tvDensity == d, compact = true, onClick = { onSave(settings.copy(tvDensity = d)) })
                }
            }
        }

        item {
            Surface(color = AstroPalette.Surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AstroStrings.get(lang, "settings.backup_title"), color = Color.White, fontSize = scale.body, fontWeight = FontWeight.SemiBold)
                    Text(AstroStrings.get(lang, "settings.backup_desc"), color = AstroPalette.TextSecondary, fontSize = scale.meta)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvRemoteButton(
                            label = AstroStrings.get(lang, "settings.backup_export"),
                            compact = true,
                            onClick = {
                                val canSaf = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                    type = "application/json"
                                }.resolveActivity(context.packageManager) != null
                                val launchedSaf = if (canSaf) {
                                    runCatching { exportBackupLauncher.launch("astroanime-backup.json") }.isSuccess
                                } else {
                                    false
                                }
                                if (!launchedSaf) {
                                    scope.launch {
                                        runCatching {
                                            val json = withContext(Dispatchers.IO) { repo.exportBackupJson() }
                                            withContext(Dispatchers.IO) { AstroBackupFiles.writeFallbackBackup(context, json) }
                                        }.onSuccess { savedPath ->
                                            backupError = false
                                            backupStatus = "Saved backup to $savedPath"
                                        }.onFailure { err ->
                                            backupError = true
                                            backupStatus = "Export failed: ${err.message ?: err.javaClass.simpleName}"
                                        }
                                    }
                                }
                            },
                        )
                        TvRemoteButton(
                            label = "Quick Save Downloads",
                            compact = true,
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val json = withContext(Dispatchers.IO) { repo.exportBackupJson() }
                                        withContext(Dispatchers.IO) { AstroBackupFiles.writeFallbackBackup(context, json) }
                                    }.onSuccess { savedPath ->
                                        backupError = false
                                        backupStatus = "Saved backup to $savedPath"
                                    }.onFailure { err ->
                                        backupError = true
                                        backupStatus = "Export failed: ${err.message ?: err.javaClass.simpleName}"
                                    }
                                }
                            },
                        )
                        TvRemoteButton(
                            label = AstroStrings.get(lang, "settings.backup_import"),
                            compact = true,
                            onClick = {
                                val launchedSaf = runCatching {
                                    importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                }.isSuccess
                                if (!launchedSaf) {
                                    scope.launch {
                                        runCatching {
                                            val pair = withContext(Dispatchers.IO) { AstroBackupFiles.readLatestAppBackup(context) }
                                                ?: error("No file picker or app backup found")
                                            val res = withContext(Dispatchers.IO) { repo.importBackupJson(pair.second) }
                                            val reloaded = withContext(Dispatchers.IO) { repo.loadSettings() }
                                            onSettingsReloaded(reloaded)
                                            pair.first to res
                                        }.onSuccess { (name, res) ->
                                            backupError = false
                                            backupStatus = "Restored ${res.libraryRestored} library, ${res.historyRestored} history from $name"
                                        }.onFailure { err ->
                                            backupError = true
                                            backupStatus = "Import failed: ${err.message ?: err.javaClass.simpleName}"
                                        }
                                    }
                                }
                            },
                        )
                    }
                    backupStatus?.let { statusText ->
                        Text(
                            text = statusText,
                            color = if (backupError) AstroPalette.HeartRed else AstroPalette.ElectricBlue,
                            fontSize = scale.meta,
                        )
                    }
                }
            }
        }

        item {
            Surface(color = AstroPalette.Surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AstroStrings.get(lang, "diag.title"), color = Color.White, fontSize = scale.body, fontWeight = FontWeight.SemiBold)
                    Text(diagText, color = AstroPalette.TextSecondary, fontSize = scale.meta, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    TvRemoteButton(label = AstroStrings.get(lang, "diag.clear"), compact = true, onClick = { LocalDiagnostics.clear(); diagTick++ })
                }
            }
        }

        item { TvCreatorLinkButton(compact = false) }
    }
}

@Composable
private fun TvAboutView(scale: TvTypeScale) {
    val qrBitmap = remember { generateLocalQrBitmap(CreatorBranding.GITHUB_URL, 260) }
    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AstroLogo(size = 72.dp)
            Text(CreatorBranding.APP_NAME, color = Color.White, fontSize = scale.heroTitle, fontWeight = FontWeight.Bold)
            Text("v${CreatorBranding.APP_VERSION} · Android TV / Google TV", color = AstroPalette.ElectricBlue, fontSize = scale.body)
            TvCreatorLinkButton(compact = false)
            Text("Privacy-first anime streaming and personal library with zero telemetry, zero analytics, zero ads, and full remote-control navigation.", color = AstroPalette.TextSecondary, fontSize = scale.body)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(color = Color.White, shape = RoundedCornerShape(16.dp)) {
                Image(bitmap = qrBitmap.asImageBitmap(), contentDescription = "QR code for https://github.com/astronyd", modifier = Modifier.padding(12.dp).size(180.dp))
            }
            Text("Scan to open github.com/astronyd", color = AstroPalette.TextSecondary, fontSize = scale.meta)
        }
    }
}

@Composable
private fun TvCreatorLinkButton(compact: Boolean) {
    val context = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    Surface(
        color = if (focused) AstroPalette.Violet.copy(alpha = 0.35f) else Color.Transparent,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .border(width = if (focused) 2.dp else 0.dp, color = if (focused) AstroPalette.ElectricBlue else Color.Transparent, shape = RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(CreatorBranding.GITHUB_URL)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    context.startActivity(intent)
                }
            },
    ) {
        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val sz = if (compact) 11.sp else 15.sp
            Text(CreatorBranding.SIGNATURE_PREFIX, color = AstroPalette.TextSecondary, fontSize = sz)
            Text(CreatorBranding.HEART, color = AstroPalette.HeartRed, fontSize = sz)
            Text(CreatorBranding.SIGNATURE_MIDDLE, color = AstroPalette.TextSecondary, fontSize = sz)
            Text(CreatorBranding.CREATOR_NAME, color = AstroPalette.VioletSoft, fontSize = sz, fontWeight = FontWeight.Bold)
        }
    }
}

private fun generateLocalQrBitmap(content: String, sizePx: Int): Bitmap {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    return bmp
}
