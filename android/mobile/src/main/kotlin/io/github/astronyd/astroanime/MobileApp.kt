package io.github.astronyd.astroanime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.github.astronyd.astroanime.core.AnimeSummary
import io.github.astronyd.astroanime.core.AppSettings
import io.github.astronyd.astroanime.core.AstroStrings
import io.github.astronyd.astroanime.core.AudioLanguageNormalizer
import io.github.astronyd.astroanime.core.AudioMode
import io.github.astronyd.astroanime.core.CreatorBranding
import io.github.astronyd.astroanime.core.LanguageFallbackPolicy
import io.github.astronyd.astroanime.core.LanguageSourceOverride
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
import io.github.astronyd.astroanime.core.formatPlaybackTime
import io.github.astronyd.astroanime.database.AstroBackupFiles
import io.github.astronyd.astroanime.database.AstroRepository
import io.github.astronyd.astroanime.database.LibraryEntity
import io.github.astronyd.astroanime.database.WatchHistoryEntity
import io.github.astronyd.astroanime.designsystem.AstroLogo
import io.github.astronyd.astroanime.designsystem.AstroPalette
import io.github.astronyd.astroanime.designsystem.CreatorSignature
import io.github.astronyd.astroanime.network.SecureCredentialStore
import io.github.astronyd.astroanime.providers.AstroProviderHub
import io.github.astronyd.astroanime.providers.PlayResolveResult
import io.github.astronyd.astroanime.providers.PlaybackCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.time.Instant

private enum class MobileTab { HOME, DISCOVER, LIBRARY, LOCAL, SETTINGS, ABOUT }

@Composable
fun AstroMobileApp(
    repo: AstroRepository,
    privacyGate: PrivacyGate,
    http: OkHttpClient,
    providers: AstroProviderHub,
    creds: SecureCredentialStore,
    onPlaybackActiveChanged: (Boolean) -> Unit,
    onRequestPip: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val isTablet = config.screenWidthDp >= 600
    val isTabletLandscape = config.screenWidthDp >= 840 || (isTablet && config.screenWidthDp > config.screenHeightDp)
    val gridColumns = when {
        config.screenWidthDp >= 1000 -> 5
        config.screenWidthDp >= 720 -> 4
        isTablet -> 3
        else -> 2
    }

    var settings by remember { mutableStateOf(AppSettings()) }
    var tab by remember { mutableStateOf(MobileTab.HOME) }
    var selectedAnime by remember { mutableStateOf<AnimeSummary?>(null) }
    var activePlayback by remember { mutableStateOf<PlaybackRequest?>(null) }
    var lastGoodPlayback by remember { mutableStateOf<PlaybackRequest?>(null) }
    var switchingAudio by remember { mutableStateOf(false) }
    var playerNotice by remember { mutableStateOf<String?>(null) }
    var unavailablePrompt by remember { mutableStateOf<Pair<ProviderEpisode, AudioMode>?>(null) }
    var switchSeq by remember { mutableIntStateOf(0) }

    var trending by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var seasonal by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }

    val library by repo.dao.observeLibrary().collectAsState(initial = emptyList())
    val history by repo.dao.observeHistory(40).collectAsState(initial = emptyList())

    LaunchedEffect(Unit) {
        try {
            val loaded = repo.loadSettings()
            settings = loaded
            privacyGate.update(loaded.privacy)
            trending = providers.discoverAnime("trending", 1, 18)
            seasonal = providers.discoverAnime("seasonal", 1, 18)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LocalDiagnostics.record("HOME_LOAD", "${t::class.simpleName}: ${t.message}")
        }
    }

    LaunchedEffect(activePlayback) {
        onPlaybackActiveChanged(activePlayback != null)
    }

    val lang = settings.languages.uiLanguage

    LaunchedEffect(playerNotice) {
        if (playerNotice != null) {
            kotlinx.coroutines.delay(2500)
            playerNotice = null
        }
    }

    // Active Video Player Screen
    activePlayback?.let { req ->
        val hasOverride = req.anilistId?.let { settings.perAnimePrefs.containsKey(it) } == true
        MobilePlayerScreen(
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
                            LocalDiagnostics.record("EP_PICK", "${t::class.simpleName}: ${t.message}")
                            playerNotice = AstroStrings.get(lang, "player.switch_failed")
                        }
                    }
                }
            },
            onSelectServer = { srv, posMs, paused, spd, subPref ->
                val stream = ServerFallbackSelector.selectQuality(srv.streams, req.currentQuality)
                if (stream == null) {
                    playerNotice = AstroStrings.get(lang, "player.switch_failed")
                    return@MobilePlayerScreen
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
                        LocalDiagnostics.record("SRC_REFRESH", "${t::class.simpleName}: ${t.message}")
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
                // Update playback state WITHOUT triggering MediaItem reload
                activePlayback = activePlayback?.copy(audioMode = mode, preferredAudio = canonLang)
            },
            onSelectAudioMode = { mode, studio, posMs, paused, spd, subPref ->
                val ep = req.episodes.firstOrNull { kotlin.math.abs(it.episodeNumber - req.episodeNumber) < 0.05 } ?: return@MobilePlayerScreen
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
                            LocalDiagnostics.record("AUDIO_SWITCH", "${t::class.simpleName}: ${t.message}")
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
                                    LocalDiagnostics.record("EP_STEP", "${t::class.simpleName}: ${t.message}")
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
            onRequestPip = onRequestPip,
            onClose = {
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

    val navItems = listOf(
        Triple(MobileTab.HOME, Icons.Default.Home, AstroStrings.get(lang, "nav.home")),
        Triple(MobileTab.DISCOVER, Icons.Default.Explore, AstroStrings.get(lang, "nav.discover")),
        Triple(MobileTab.LIBRARY, Icons.Default.Bookmark, AstroStrings.get(lang, "nav.library")),
        Triple(MobileTab.LOCAL, Icons.Default.FolderOpen, AstroStrings.get(lang, "nav.local")),
        Triple(MobileTab.SETTINGS, Icons.Default.Settings, AstroStrings.get(lang, "nav.settings")),
        Triple(MobileTab.ABOUT, Icons.Default.Info, AstroStrings.get(lang, "nav.about")),
    )

    val contentBody: @Composable (Modifier) -> Unit = { mod ->
        Box(modifier = mod.background(AstroPalette.Obsidian)) {
            val detailAnime = selectedAnime
            if (detailAnime != null) {
                BackHandler { selectedAnime = null }
                AnimeDetailMobileScreen(
                    anime = detailAnime,
                    settings = settings,
                    history = history,
                    isTablet = isTablet,
                    isTabletLandscape = isTabletLandscape,
                    providers = providers,
                    creds = creds,
                    onBack = { selectedAnime = null },
                    onOpenSettings = {
                        selectedAnime = null
                        tab = MobileTab.SETTINGS
                    },
                    onSaveLibrary = { status, fav ->
                        scope.launch {
                            runCatching {
                                repo.dao.upsertLibrary(
                                    LibraryEntity(
                                        mediaKey = "anilist:${detailAnime.id}",
                                        anilistId = detailAnime.id,
                                        malId = detailAnime.malId,
                                        title = detailAnime.localizedTitle(lang),
                                        coverUrl = detailAnime.coverUrl,
                                        status = status,
                                        favorite = fav,
                                        totalEpisodes = detailAnime.episodes,
                                    ),
                                )
                            }
                        }
                    },
                    onPlay = { activePlayback = it },
                )
            } else {
                when (tab) {
                    MobileTab.HOME -> MobileHomeScreen(
                        settings = settings,
                        isTabletLandscape = isTabletLandscape,
                        trending = trending,
                        seasonal = seasonal,
                        history = history,
                        onSelectAnime = { selectedAnime = it },
                        onResume = { h ->
                            activePlayback = PlaybackCoordinator.resumeHistoryRequest(h, settings)
                        },
                    )
                    MobileTab.DISCOVER -> MobileDiscoverScreen(
                        settings = settings,
                        query = searchQuery,
                        searching = searching,
                        onQueryChange = { searchQuery = it },
                        results = searchResults.ifEmpty { trending },
                        columns = gridColumns,
                        onSearch = {
                            searching = true
                            scope.launch {
                                try {
                                    searchResults = providers.searchAnime(searchQuery)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    LocalDiagnostics.record("SEARCH", "${t::class.simpleName}: ${t.message}")
                                } finally {
                                    searching = false
                                }
                            }
                        },
                        onSelectAnime = { selectedAnime = it },
                    )
                    MobileTab.LIBRARY -> MobileLibraryScreen(
                        library = library,
                        history = history,
                        onPlayHistory = { h -> activePlayback = PlaybackCoordinator.resumeHistoryRequest(h, settings) },
                        onDelete = { key -> scope.launch { runCatching { repo.dao.deleteLibrary(key) } } },
                    )
                    MobileTab.LOCAL -> MobileLocalScreen(settings = settings, onPlay = { activePlayback = it })
                    MobileTab.SETTINGS -> MobileSettingsScreen(
                        settings = settings,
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
                        onClearCache = { scope.launch { runCatching { repo.dao.clearCache() } } },
                        onClearHistory = { scope.launch { runCatching { repo.dao.clearHistory() } } },
                        onWipeAll = {
                            scope.launch {
                                runCatching {
                                    repo.wipeAllData()
                                    val fresh = repo.loadSettings()
                                    settings = fresh
                                    privacyGate.update(fresh.privacy)
                                }
                            }
                        },
                    )
                    MobileTab.ABOUT -> MobileAboutScreen()
                }
            }
        }
    }

    if (isTablet) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(AstroPalette.Obsidian)
                .safeDrawingPadding(),
        ) {
            NavigationRail(containerColor = AstroPalette.Surface) {
                Spacer(Modifier.height(10.dp))
                AstroLogo(size = 38.dp)
                Spacer(Modifier.height(14.dp))
                navItems.forEach { (id, icon, title) ->
                    NavigationRailItem(
                        selected = tab == id && selectedAnime == null,
                        onClick = {
                            selectedAnime = null
                            tab = id
                        },
                        icon = { Icon(icon, contentDescription = title) },
                        label = { Text(title, fontSize = 11.sp) },
                    )
                }
            }
            contentBody(Modifier.weight(1f).fillMaxHeight())
        }
    } else {
        Scaffold(
            containerColor = AstroPalette.Obsidian,
            bottomBar = {
                NavigationBar(containerColor = AstroPalette.Surface) {
                    navItems.take(5).forEach { (id, icon, title) ->
                        NavigationBarItem(
                            selected = tab == id && selectedAnime == null,
                            onClick = {
                                selectedAnime = null
                                tab = id
                            },
                            icon = { Icon(icon, contentDescription = title) },
                            label = { Text(title, fontSize = 10.sp, maxLines = 1) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            contentBody(Modifier.fillMaxSize().padding(innerPadding))
        }
    }
}

@Composable
private fun MobileHomeScreen(
    settings: AppSettings,
    isTabletLandscape: Boolean,
    trending: List<AnimeSummary>,
    seasonal: List<AnimeSummary>,
    history: List<WatchHistoryEntity>,
    onSelectAnime: (AnimeSummary) -> Unit,
    onResume: (WatchHistoryEntity) -> Unit,
) {
    val lang = settings.languages.uiLanguage
    val showRemote = !settings.privacy.offlineMode && settings.privacy.allowRemoteArtwork
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AstroLogo(size = 34.dp)
                    Text(CreatorBranding.APP_NAME, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(AstroPalette.Surface)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Default.Shield,
                        contentDescription = null,
                        tint = if (settings.privacy.offlineMode) AstroPalette.ElectricBlue else AstroPalette.VioletSoft,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        if (settings.privacy.offlineMode) "Offline" else "Privacy Shield",
                        color = AstroPalette.TextSecondary,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        if (settings.privacy.offlineMode) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                    Text(
                        AstroStrings.get(lang, "home.offline"),
                        color = AstroPalette.ElectricBlue,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        trending.firstOrNull()?.let { hero ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth().clickable { onSelectAnime(hero) },
                ) {
                    if (isTabletLandscape && showRemote && (hero.bannerUrl ?: hero.coverUrl) != null) {
                        Box(Modifier.fillMaxWidth().height(230.dp)) {
                            AsyncImage(
                                model = hero.bannerUrl ?: hero.coverUrl,
                                contentDescription = hero.localizedTitle(lang),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                Modifier.fillMaxSize().background(
                                    Brush.horizontalGradient(listOf(AstroPalette.Obsidian.copy(0.94f), AstroPalette.Obsidian.copy(0.55f), Color.Transparent)),
                                ),
                            )
                            Column(
                                modifier = Modifier.align(Alignment.CenterStart).fillMaxWidth(0.62f).padding(22.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(AstroStrings.get(lang, "home.featured"), color = AstroPalette.ElectricBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(hero.localizedTitle(lang), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                hero.description?.let {
                                    Text(it, color = AstroPalette.TextSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Button(onClick = { onSelectAnime(hero) }, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet)) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(AstroStrings.get(lang, "home.episodes_details"))
                                }
                            }
                        }
                    } else {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(AstroStrings.get(lang, "home.featured"), color = AstroPalette.ElectricBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(hero.localizedTitle(lang), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            hero.description?.let {
                                Text(it, color = AstroPalette.TextSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Button(onClick = { onSelectAnime(hero) }, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet)) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(AstroStrings.get(lang, "home.episodes_details"))
                            }
                        }
                    }
                }
            }
        }

        if (history.isNotEmpty()) {
            item {
                Text(AstroStrings.get(lang, "home.continue"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(history.take(10), key = { "${it.mediaKey}:${it.episodeNumber}" }) { item ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface),
                            modifier = Modifier.width(190.dp).clickable { onResume(item) },
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(item.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${AstroStrings.get(lang, "detail.episode")} ${item.episodeNumber.toInt()} · ${formatPlaybackTime((item.positionSeconds * 1000).toLong())}",
                                    color = AstroPalette.ElectricBlue,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (trending.isNotEmpty()) {
            item { MobileAnimeRow(AstroStrings.get(lang, "home.trending"), trending, lang, showRemote, onSelectAnime) }
        }
        if (seasonal.isNotEmpty()) {
            item { MobileAnimeRow(AstroStrings.get(lang, "home.seasonal"), seasonal, lang, showRemote, onSelectAnime) }
        }
    }
}

@Composable
private fun MobileAnimeRow(
    title: String,
    items: List<AnimeSummary>,
    uiLang: String,
    showRemote: Boolean,
    onSelect: (AnimeSummary) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.id }) { anime ->
                val localized = anime.localizedTitle(uiLang)
                Column(modifier = Modifier.width(134.dp).clickable { onSelect(anime) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(AstroPalette.SurfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (showRemote && anime.coverUrl != null) {
                            AsyncImage(model = anime.coverUrl, contentDescription = localized, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Text(localized, color = AstroPalette.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(localized, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${anime.format ?: "ANIME"}${anime.episodes?.let { " · $it ep" } ?: ""}", color = AstroPalette.TextSecondary, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun MobileDiscoverScreen(
    settings: AppSettings,
    query: String,
    searching: Boolean,
    onQueryChange: (String) -> Unit,
    results: List<AnimeSummary>,
    columns: Int,
    onSearch: () -> Unit,
    onSelectAnime: (AnimeSummary) -> Unit,
) {
    val lang = settings.languages.uiLanguage
    val showRemote = !settings.privacy.offlineMode && settings.privacy.allowRemoteArtwork
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(AstroStrings.get(lang, "discover.search_placeholder")) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = !searching,
                onClick = onSearch,
                colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet),
            ) { Text(if (searching) "..." else AstroStrings.get(lang, "discover.search")) }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(results, key = { it.id }) { anime ->
                val localized = anime.localizedTitle(lang)
                Column(modifier = Modifier.clickable { onSelectAnime(anime) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(AstroPalette.SurfaceElevated),
                    ) {
                        if (showRemote && anime.coverUrl != null) {
                            AsyncImage(model = anime.coverUrl, contentDescription = localized, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(localized, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnimeDetailMobileScreen(
    anime: AnimeSummary,
    settings: AppSettings,
    history: List<WatchHistoryEntity>,
    isTablet: Boolean,
    isTabletLandscape: Boolean,
    providers: AstroProviderHub,
    creds: SecureCredentialStore,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onSaveLibrary: (String, Boolean) -> Unit,
    onPlay: (PlaybackRequest) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val lang = settings.languages.uiLanguage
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
                jellyfinUrl = settings.jellyfinServerUrl,
                jellyfinUserId = settings.jellyfinUserId,
                jellyfinToken = creds.loadJellyfinToken(),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LocalDiagnostics.record("DETAIL_LOAD", "${t::class.simpleName}: ${t.message}")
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
    val availableModes = episodes.flatMap { it.availableModes }.toSet()
    val extraRuTitle = episodes.firstNotNullOfOrNull { it.animeTitleRu }
    val localizedAnimeTitle = anime.localizedTitle(lang, extraRuTitle)
    val chunkSize = 25
    val epGroups = if (episodes.size > chunkSize) episodes.chunked(chunkSize) else if (episodes.isNotEmpty()) listOf(episodes) else emptyList()
    val visibleEpisodes = epGroups.getOrElse(selectedGroupIdx.coerceIn(0, (epGroups.size - 1).coerceAtLeast(0))) { episodes }

    fun launchEpisode(ep: ProviderEpisode, resumeMs: Long = 0L) {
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
                        onPlay(PlaybackCoordinator.buildPlaybackRequest(anime, episodes, ep, res, prefs, settings, lang, resumeMs))
                    }
                    is PlayResolveResult.Failure -> {
                        streamLaunchError = PlaybackCoordinator.strictErrorText(res.outcome, lang).ifBlank { res.message }
                        altPickerEp = ep
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                LocalDiagnostics.record("LAUNCH_EP", "${t::class.simpleName}: ${t.message}")
                streamLaunchError = t.message ?: AstroStrings.get(lang, "detail.error")
            } finally {
                launchingEp = null
            }
        }
    }

    val metadataPanel: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onBack, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated)) {
                    Text(AstroStrings.get(lang, "detail.back"))
                }
                anime.format?.let { fmt ->
                    Text(
                        "$fmt${anime.seasonYear?.let { " · $it" } ?: ""}${anime.episodes?.let { " · $it ep" } ?: ""}",
                        color = AstroPalette.ElectricBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (isTablet && !settings.privacy.offlineMode && anime.coverUrl != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    AsyncImage(
                        model = anime.coverUrl,
                        contentDescription = localizedAnimeTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.width(if (isTabletLandscape) 140.dp else 160.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(localizedAnimeTitle, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        anime.titleNative?.let { Text(it, color = AstroPalette.TextSecondary, fontSize = 12.sp) }
                        if (anime.genres.isNotEmpty()) {
                            Text(anime.genres.take(4).joinToString(" · "), color = AstroPalette.VioletSoft, fontSize = 12.sp)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (settings.streaming.quickPlayEnabled && episodes.isNotEmpty()) {
                                val qpTarget = PlaybackCoordinator.pickQuickPlayTarget(anime.id, episodes, history, selectedMode)
                                if (qpTarget != null) {
                                    Button(
                                        onClick = { launchEpisode(qpTarget.first, qpTarget.second) },
                                        colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet),
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("${AstroStrings.get(lang, "detail.quick_play")} Ep ${qpTarget.first.episodeNumber.toInt()}", fontSize = 12.sp)
                                    }
                                }
                            }
                            Button(onClick = { onSaveLibrary("WATCHING", false) }) { Text(AstroStrings.get(lang, "detail.save_watching"), fontSize = 12.sp) }
                            Button(onClick = { onSaveLibrary("WATCHING", true) }) { Text(AstroStrings.get(lang, "detail.favorite"), fontSize = 12.sp) }
                        }
                    }
                }
            } else {
                Text(localizedAnimeTitle, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                anime.titleNative?.let { Text(it, color = AstroPalette.TextSecondary, fontSize = 13.sp) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (settings.streaming.quickPlayEnabled && episodes.isNotEmpty()) {
                        val qpTarget = PlaybackCoordinator.pickQuickPlayTarget(anime.id, episodes, history, selectedMode)
                        if (qpTarget != null) {
                            Button(
                                onClick = { launchEpisode(qpTarget.first, qpTarget.second) },
                                colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet),
                            ) { Text("▶ ${AstroStrings.get(lang, "detail.quick_play")} Ep ${qpTarget.first.episodeNumber.toInt()}") }
                        }
                    }
                    Button(onClick = { onSaveLibrary("WATCHING", false) }) { Text(AstroStrings.get(lang, "detail.save_watching")) }
                    Button(onClick = { onSaveLibrary("WATCHING", true) }) { Text(AstroStrings.get(lang, "detail.favorite")) }
                }
            }
            anime.description?.let {
                Text(it, color = Color.LightGray, fontSize = 13.sp, maxLines = if (isTabletLandscape) 6 else 5, overflow = TextOverflow.Ellipsis)
            }
            if (basePrefs.isStrictProviderLock && basePrefs.preferredProviderId != null) {
                Text(
                    "Locked Source: ${basePrefs.preferredProviderId!!.uppercase()} (${selectedMode.name})",
                    color = AstroPalette.ElectricBlue,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            // SUB | ENG DUB | RU DUB selector
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(AudioMode.SUB to "SUB", AudioMode.DUB to "ENG DUB", AudioMode.RU_DUB to "RU DUB").forEach { (m, label) ->
                    val enabled = m in availableModes || basePrefs.isStrictProviderLock
                    FilterChip(selected = selectedMode == m, enabled = enabled, onClick = { selectedMode = m }, label = { Text(label) })
                }
            }
            streamLaunchError?.let { err ->
                Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.HeartRed.copy(alpha = 0.24f))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(err, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            altPickerEp?.let { failEp ->
                                Button(onClick = { launchEpisode(failEp) }) { Text(AstroStrings.get(lang, "detail.retry"), fontSize = 11.sp) }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val titles = listOfNotNull(anime.titleRomaji, anime.titleEnglish, anime.titleNative) + anime.synonyms
                                            altServers = providers.resolveAllEpisodeServers(anime.id, anime.malId, titles, failEp.episodeNumber, anime.seasonYear, strictProviderId = null)
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                                ) { Text(AstroStrings.get(lang, "strict.pick_other"), fontSize = 11.sp) }
                            }
                            Button(onClick = onOpenSettings, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated)) {
                                Text(AstroStrings.get(lang, "strict.change_prefs"), fontSize = 11.sp)
                            }
                        }
                        if (altServers.isNotEmpty() && altPickerEp != null) {
                            altServers.forEach { srv ->
                                Button(
                                    onClick = {
                                        val st = ServerFallbackSelector.selectQuality(srv.streams, settings.languages.preferredQuality) ?: return@Button
                                        val res = PlayResolveResult.Success(srv, st, altServers, srv.skipIntervals)
                                        onPlay(PlaybackCoordinator.buildPlaybackRequest(anime, episodes, altPickerEp!!, res, basePrefs, settings, lang))
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("${srv.providerName} · ${srv.audioMode.name} (${srv.audioLanguage.uppercase()})", fontSize = 11.sp) }
                            }
                        }
                    }
                }
            }
        }
    }

    val episodeListContent: @Composable (Modifier) -> Unit = { listMod ->
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), modifier = listMod) {
            if (!isTabletLandscape) {
                item { metadataPanel() }
            }
            when (val st = resolutionState) {
                is ResolutionState.LoadingMetadata, is ResolutionState.ResolvingSources, is ResolutionState.Idle -> {
                    item { Text(AstroStrings.get(lang, "detail.resolving"), color = AstroPalette.ElectricBlue, fontSize = 13.sp) }
                    items(4) {
                        Box(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(12.dp)).background(AstroPalette.Surface))
                    }
                }
                is ResolutionState.Unreleased -> {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(AstroStrings.get(lang, "detail.unreleased"), color = Color.White, fontWeight = FontWeight.SemiBold)
                                st.releaseInfo?.let { Text(it, color = AstroPalette.ElectricBlue, fontSize = 12.sp) }
                            }
                        }
                    }
                }
                is ResolutionState.Offline -> {
                    item { Text(AstroStrings.get(lang, "home.offline"), color = AstroPalette.ElectricBlue, fontSize = 13.sp) }
                }
                is ResolutionState.Timeout, is ResolutionState.RecoverableError -> {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                val msg = if (st is ResolutionState.Timeout) AstroStrings.get(lang, "detail.timeout") else (st as ResolutionState.RecoverableError).message
                                Text(msg, color = Color.White, fontSize = 13.sp)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { reloadNonce++ }, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet)) {
                                        Text(AstroStrings.get(lang, "detail.retry"))
                                    }
                                    Button(onClick = onOpenSettings, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated)) {
                                        Text(AstroStrings.get(lang, "strict.change_prefs"))
                                    }
                                }
                            }
                        }
                    }
                }
                is ResolutionState.NoEpisodes, is ResolutionState.NoCompatibleSource -> {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(AstroStrings.get(lang, "detail.no_episodes_available"), color = AstroPalette.TextSecondary, fontSize = 13.sp)
                                Button(onClick = { reloadNonce++ }, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated)) {
                                    Text(AstroStrings.get(lang, "detail.retry"))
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
                                    val firstN = epGroups[gIdx].first().episodeNumber.toInt()
                                    val lastN = epGroups[gIdx].last().episodeNumber.toInt()
                                    FilterChip(
                                        selected = selectedGroupIdx == gIdx,
                                        onClick = { selectedGroupIdx = gIdx },
                                        label = { Text("$firstN–$lastN") },
                                    )
                                }
                            }
                        }
                    }
                    items(visibleEpisodes, key = { "${it.providerId}:${it.releaseId}:${it.episodeNumber}" }) { ep ->
                        val epLocalizedTitle = ep.localizedTitle(lang)
                        val isBusy = launchingEp == ep.episodeNumber
                        Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface), modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("${AstroStrings.get(lang, "detail.episode")} ${ep.episodeNumber.toInt()}", color = Color.White, fontWeight = FontWeight.SemiBold)
                                    Text(epLocalizedTitle, color = AstroPalette.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    enabled = (selectedMode in ep.availableModes || basePrefs.isStrictProviderLock) && launchingEp == null,
                                    onClick = { launchEpisode(ep) },
                                    colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet),
                                ) { Text(if (isBusy) "..." else AstroStrings.get(lang, "detail.play")) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (isTabletLandscape) {
        Row(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                contentPadding = PaddingValues(18.dp),
                modifier = Modifier.weight(0.42f).fillMaxHeight(),
            ) {
                item { metadataPanel() }
            }
            episodeListContent(Modifier.weight(0.58f).fillMaxHeight())
        }
    } else {
        episodeListContent(Modifier.fillMaxSize())
    }
}

@Composable
private fun MobileLibraryScreen(
    library: List<LibraryEntity>,
    history: List<WatchHistoryEntity>,
    onPlayHistory: (WatchHistoryEntity) -> Unit,
    onDelete: (String) -> Unit,
) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Personal Library (${library.size})", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        items(library, key = { it.mediaKey }) { entry ->
            Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text("${entry.status} · Ep ${entry.progressEpisodes}", color = AstroPalette.TextSecondary, fontSize = 12.sp)
                    }
                    Button(onClick = { onDelete(entry.mediaKey) }, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated)) {
                        Text("Remove", fontSize = 12.sp)
                    }
                }
            }
        }
        item { Text("Watch History (${history.size})", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        items(history.take(20), key = { "${it.mediaKey}:${it.episodeNumber}:${it.watchedAt}" }) { h ->
            Card(
                colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface),
                modifier = Modifier.fillMaxWidth().clickable { onPlayHistory(h) },
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text("${h.title} — Ep ${h.episodeNumber.toInt()}", color = Color.White, fontWeight = FontWeight.Medium)
                    Text("${h.sourceKind} · ${formatPlaybackTime((h.positionSeconds * 1000).toLong())}", color = AstroPalette.ElectricBlue, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MobileLocalScreen(settings: AppSettings, onPlay: (PlaybackRequest) -> Unit) {
    val context = LocalContext.current
    var directUrl by remember { mutableStateOf("") }
    val safPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            onPlay(
                PlaybackRequest(
                    mediaKey = "local:$uri",
                    title = uri.lastPathSegment ?: "Local Video",
                    sourceKind = "local",
                    uri = uri.toString(),
                    preferredAudio = settings.languages.primaryAudio,
                    preferredSubtitle = settings.languages.primarySubtitle,
                ),
            )
        }
    }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Local Media & Authorized Streams", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("Uses Android Storage Access Framework — astroAnime only accesses video files you explicitly pick.", color = AstroPalette.TextSecondary, fontSize = 13.sp)
        Button(onClick = { safPicker.launch(arrayOf("video/*")) }, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.Violet)) {
            Text("Pick Local Video File (SAF)")
        }
        OutlinedTextField(
            value = directUrl,
            onValueChange = { directUrl = it },
            label = { Text("Authorized Direct Stream URL (HLS / DASH / MP4)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = directUrl.startsWith("http://") || directUrl.startsWith("https://"),
            onClick = {
                onPlay(
                    PlaybackRequest(
                        mediaKey = "direct:$directUrl",
                        title = "Direct Stream",
                        sourceKind = "direct_url",
                        uri = directUrl.trim(),
                        preferredAudio = settings.languages.primaryAudio,
                        preferredSubtitle = settings.languages.primarySubtitle,
                    ),
                )
            },
            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.ElectricBlue),
        ) { Text("Play Stream", color = AstroPalette.Obsidian, fontWeight = FontWeight.Bold) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MobileSettingsScreen(
    settings: AppSettings,
    blockedRequests: Long,
    repo: AstroRepository,
    onSave: (AppSettings) -> Unit,
    onSettingsReloaded: (AppSettings) -> Unit,
    onClearCache: () -> Unit,
    onClearHistory: () -> Unit,
    onWipeAll: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lang = settings.languages.uiLanguage
    var diagTick by remember { mutableIntStateOf(0) }
    var showPerLangOverrides by remember { mutableStateOf(false) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var backupError by remember { mutableStateOf(false) }
    val diagText = remember(diagTick) { LocalDiagnostics.exportText(30) }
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

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Text(AstroStrings.get(lang, "settings.streaming"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold) }

        // Streaming Preferences Card (M5 & M6 & M8)
        item {
            Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(AstroStrings.get(lang, "settings.pref_audio"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ja" to "SUB (ja)", "en" to "ENG DUB (en)", "ru" to "RU DUB (ru)").forEach { (code, lbl) ->
                            FilterChip(
                                selected = settings.languages.primaryAudio == code && !streaming.askAudioEveryTime,
                                onClick = {
                                    onSave(settings.copy(languages = settings.languages.copy(primaryAudio = code), streaming = streaming.copy(askAudioEveryTime = false)))
                                },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                        FilterChip(
                            selected = streaming.askAudioEveryTime,
                            onClick = { onSave(settings.copy(streaming = streaming.copy(askAudioEveryTime = !streaming.askAudioEveryTime))) },
                            label = { Text("Ask", fontSize = 11.sp) },
                        )
                    }

                    Text(AstroStrings.get(lang, "settings.pref_sub"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("en" to "English", "ru" to "Russian", "ja" to "Japanese", "auto" to "Auto", "no" to "Off").forEach { (code, lbl) ->
                            FilterChip(
                                selected = settings.languages.primarySubtitle == code,
                                onClick = { onSave(settings.copy(languages = settings.languages.copy(primarySubtitle = code))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    Text(AstroStrings.get(lang, "settings.pref_source"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = streaming.preferredProviderId == null && streaming.preferredSourcePolicy == PreferredSourcePolicy.AUTOMATIC,
                            onClick = { onSave(settings.copy(streaming = streaming.copy(preferredProviderId = null, preferredSourcePolicy = PreferredSourcePolicy.AUTOMATIC))) },
                            label = { Text("Auto", fontSize = 11.sp) },
                        )
                        FilterChip(
                            selected = streaming.preferredProviderId == null && streaming.preferredSourcePolicy == PreferredSourcePolicy.FASTEST,
                            onClick = { onSave(settings.copy(streaming = streaming.copy(preferredProviderId = null, preferredSourcePolicy = PreferredSourcePolicy.FASTEST))) },
                            label = { Text("Fastest", fontSize = 11.sp) },
                        )
                        FilterChip(
                            selected = streaming.preferredProviderId == null && streaming.preferredSourcePolicy == PreferredSourcePolicy.MOST_RELIABLE,
                            onClick = { onSave(settings.copy(streaming = streaming.copy(preferredProviderId = null, preferredSourcePolicy = PreferredSourcePolicy.MOST_RELIABLE))) },
                            label = { Text("Reliable", fontSize = 11.sp) },
                        )
                        listOf("anizone" to "AniZone", "zoko" to "Zoko", "aniliberty" to "AniLiberty", "animevost" to "AnimeVost", "jellyfin" to "Jellyfin").forEach { (pid, lbl) ->
                            FilterChip(
                                selected = streaming.preferredProviderId == pid,
                                onClick = { onSave(settings.copy(streaming = streaming.copy(preferredProviderId = pid, preferredSourcePolicy = PreferredSourcePolicy.SPECIFIC))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    Text(AstroStrings.get(lang, "settings.source_behavior"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            SourceBehavior.STRICT_ONLY to "Strict Only",
                            SourceBehavior.PREFER_WITH_FALLBACK to "Prefer + Fallback",
                            SourceBehavior.AUTOMATIC_BEST to "Auto Best",
                            SourceBehavior.ASK_BEFORE_SWITCH to "Ask Before Switch",
                        ).forEach { (beh, lbl) ->
                            FilterChip(
                                selected = streaming.sourceBehavior == beh,
                                onClick = { onSave(settings.copy(streaming = streaming.copy(sourceBehavior = beh))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    Text(AstroStrings.get(lang, "settings.pref_quality"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("auto" to "Auto", "1080p" to "1080p", "720p" to "720p", "480p" to "480p", "360p" to "360p", "highest" to "Highest", "data_saver" to "Data Saver").forEach { (q, lbl) ->
                            FilterChip(
                                selected = settings.languages.preferredQuality == q,
                                onClick = { onSave(settings.copy(languages = settings.languages.copy(preferredQuality = q))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    Text(AstroStrings.get(lang, "settings.pref_studio"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Any", "AniLiberty" to "AniLiberty", "AnimeVost" to "AnimeVost").forEach { (st, lbl) ->
                            FilterChip(
                                selected = streaming.preferredDubStudio == st,
                                onClick = { onSave(settings.copy(streaming = streaming.copy(preferredDubStudio = st))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    Text(AstroStrings.get(lang, "settings.lang_fallback"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            LanguageFallbackPolicy.NEVER_CHANGE to "Never Change",
                            LanguageFallbackPolicy.ASK_BEFORE_CHANGE to "Ask",
                            LanguageFallbackPolicy.USE_SECONDARY to "Use Secondary",
                        ).forEach { (pol, lbl) ->
                            FilterChip(
                                selected = streaming.languageFallbackPolicy == pol,
                                onClick = { onSave(settings.copy(streaming = streaming.copy(languageFallbackPolicy = pol))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    Text(AstroStrings.get(lang, "settings.skip_op"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(SkipActionMode.DISABLED to "Off", SkipActionMode.SHOW_BUTTON to "Show Button", SkipActionMode.AUTO_SKIP to "Auto Skip").forEach { (m, lbl) ->
                            FilterChip(
                                selected = streaming.skipOpeningMode == m,
                                onClick = { onSave(settings.copy(streaming = streaming.copy(skipOpeningMode = m))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    Text(AstroStrings.get(lang, "settings.skip_ed"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(SkipActionMode.DISABLED to "Off", SkipActionMode.SHOW_BUTTON to "Show Button", SkipActionMode.AUTO_SKIP to "Auto Skip").forEach { (m, lbl) ->
                            FilterChip(
                                selected = streaming.skipEndingMode == m,
                                onClick = { onSave(settings.copy(streaming = streaming.copy(skipEndingMode = m))) },
                                label = { Text(lbl, fontSize = 11.sp) },
                            )
                        }
                    }

                    SettingToggleRow(AstroStrings.get(lang, "settings.autoplay_next"), settings.autoplayNext) { onSave(settings.copy(autoplayNext = it)) }
                    SettingToggleRow(AstroStrings.get(lang, "settings.preload_next"), streaming.preloadNextEpisode) { onSave(settings.copy(streaming = streaming.copy(preloadNextEpisode = it))) }
                    SettingToggleRow(AstroStrings.get(lang, "settings.preload_wifi"), streaming.preloadWifiOnly) { onSave(settings.copy(streaming = streaming.copy(preloadWifiOnly = it))) }
                    SettingToggleRow(AstroStrings.get(lang, "settings.quick_play"), streaming.quickPlayEnabled) { onSave(settings.copy(streaming = streaming.copy(quickPlayEnabled = it))) }
                    SettingToggleRow(AstroStrings.get(lang, "settings.remember_per_anime"), streaming.rememberPerAnime) { onSave(settings.copy(streaming = streaming.copy(rememberPerAnime = it))) }

                    Button(
                        onClick = { showPerLangOverrides = !showPerLangOverrides },
                        colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                    ) { Text(AstroStrings.get(lang, "settings.lang_overrides"), fontSize = 12.sp) }

                    if (showPerLangOverrides) {
                        listOf("ja" to "SUB (ja)", "en" to "ENG DUB (en)", "ru" to "RU DUB (ru)").forEach { (lCode, lTitle) ->
                            val cur = streaming.languageOverrides[lCode] ?: LanguageSourceOverride()
                            Text(lTitle, color = AstroPalette.ElectricBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(null to "Global", "anizone" to "AniZone", "zoko" to "Zoko", "aniliberty" to "AniLiberty", "animevost" to "AnimeVost").forEach { (pid, pLbl) ->
                                    FilterChip(
                                        selected = cur.preferredProviderId == pid,
                                        onClick = {
                                            val updatedOv = streaming.languageOverrides + (lCode to cur.copy(preferredProviderId = pid))
                                            onSave(settings.copy(streaming = streaming.copy(languageOverrides = updatedOv)))
                                        },
                                        label = { Text(pLbl, fontSize = 11.sp) },
                                    )
                                }
                            }
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { ProviderPerfTracker.reset() },
                            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                        ) { Text(AstroStrings.get(lang, "settings.reset_ranking"), fontSize = 11.sp) }
                        Button(
                            onClick = { onSave(settings.copy(streaming = StreamingPlaybackPreferences())) },
                            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                        ) { Text(AstroStrings.get(lang, "settings.reset_defaults"), fontSize = 11.sp) }
                    }
                }
            }
        }

        // Privacy & Network Card
        item {
            Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(AstroStrings.get(lang, "settings.privacy"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    SettingToggleRow(AstroStrings.get(lang, "settings.offline"), settings.privacy.offlineMode) {
                        onSave(settings.copy(privacy = settings.privacy.copy(offlineMode = it)))
                    }
                    Text("Blocked outbound requests this session: $blockedRequests", color = AstroPalette.ElectricBlue, fontSize = 12.sp)
                    Text(AstroStrings.get(lang, "settings.language"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("en" to "English", "ru" to "Русский").forEach { (code, label) ->
                            FilterChip(
                                selected = settings.languages.uiLanguage == code,
                                onClick = { onSave(settings.copy(languages = settings.languages.copy(uiLanguage = code))) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AstroStrings.get(lang, "settings.backup_title"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(AstroStrings.get(lang, "settings.backup_desc"), color = AstroPalette.TextSecondary, fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            runCatching { exportBackupLauncher.launch("astroanime-backup.json") }
                                .onFailure {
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
                        }) { Text(AstroStrings.get(lang, "settings.backup_export"), fontSize = 12.sp) }
                        Button(
                            onClick = {
                                runCatching { importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
                                    .onFailure { err ->
                                        backupError = true
                                        backupStatus = "No file picker available: ${err.message ?: "open failed"}"
                                    }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                        ) { Text(AstroStrings.get(lang, "settings.backup_import"), fontSize = 12.sp) }
                    }
                    backupStatus?.let { statusText ->
                        Text(
                            text = statusText,
                            color = if (backupError) AstroPalette.HeartRed else AstroPalette.ElectricBlue,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }

        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onClearCache) { Text("Clear Cache") }
                Button(onClick = onClearHistory) { Text("Clear History") }
                Button(onClick = onWipeAll, colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.HeartRed)) { Text("Wipe All") }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = AstroPalette.Surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AstroStrings.get(lang, "diag.title"), color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(diagText, color = AstroPalette.TextSecondary, fontSize = 11.sp, maxLines = 10, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("astroAnime Diagnostics", diagText))
                        }) { Text(AstroStrings.get(lang, "diag.copy"), fontSize = 12.sp) }
                        Button(
                            onClick = { LocalDiagnostics.clear(); diagTick++ },
                            colors = ButtonDefaults.buttonColors(containerColor = AstroPalette.SurfaceElevated),
                        ) { Text(AstroStrings.get(lang, "diag.clear"), fontSize = 12.sp) }
                    }
                }
            }
        }

        item {
            Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
                CreatorSignature()
            }
        }
    }
}

@Composable
private fun SettingToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun MobileAboutScreen() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AstroLogo(size = 84.dp)
        Text(CreatorBranding.APP_NAME, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("v${CreatorBranding.APP_VERSION} · Android Mobile & Tablet", color = AstroPalette.ElectricBlue, fontSize = 13.sp)
        CreatorSignature(fontSizeSp = 15)
        Text("Zero telemetry, zero analytics, zero ads, zero tracking IDs. All personal library data remains strictly local.", color = AstroPalette.TextSecondary, fontSize = 13.sp)
    }
}
