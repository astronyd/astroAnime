package io.github.astronyd.astroanime.providers

import io.github.astronyd.astroanime.core.AnimeSummary
import io.github.astronyd.astroanime.core.AudioLanguageNormalizer
import io.github.astronyd.astroanime.core.AudioMode
import io.github.astronyd.astroanime.core.EffectivePlaybackPreferences
import io.github.astronyd.astroanime.core.EpisodeStream
import io.github.astronyd.astroanime.core.ErrorCategory
import io.github.astronyd.astroanime.core.ExternalSubtitle
import io.github.astronyd.astroanime.core.LocalDiagnostics
import io.github.astronyd.astroanime.core.NetworkFeature
import io.github.astronyd.astroanime.core.PreferenceResolver
import io.github.astronyd.astroanime.core.PreferredSourcePolicy
import io.github.astronyd.astroanime.core.PrivacyGate
import io.github.astronyd.astroanime.core.ProviderEpisode
import io.github.astronyd.astroanime.core.ProviderPerfTracker
import io.github.astronyd.astroanime.core.ResolutionState
import io.github.astronyd.astroanime.core.ResolvedServer
import io.github.astronyd.astroanime.core.ServerFallbackSelector
import io.github.astronyd.astroanime.core.ServerSelectionOutcome
import io.github.astronyd.astroanime.core.SkipInterval
import io.github.astronyd.astroanime.core.TitleMatcher
import io.github.astronyd.astroanime.database.AstroDao
import io.github.astronyd.astroanime.database.MetadataCacheEntity
import io.github.astronyd.astroanime.network.PrivacyTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

sealed class PlayResolveResult {
    data class Success(
        val server: ResolvedServer,
        val stream: EpisodeStream,
        val allServers: List<ResolvedServer>,
        val skipIntervals: List<SkipInterval>,
    ) : PlayResolveResult()

    data class Failure(
        val category: ErrorCategory,
        val message: String,
        val outcome: ServerSelectionOutcome,
    ) : PlayResolveResult()
}

class AstroProviderHub(
    private val http: OkHttpClient,
    private val gate: PrivacyGate,
    private val dao: AstroDao,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mediaJson = "application/json; charset=utf-8".toMediaType()

    private data class TimedEntry<T>(val value: T, val expiresAtMs: Long)

    // Strictly keyed caches preventing cross-contamination across anime / season / episode / canonical language
    private val azMatchCache = ConcurrentHashMap<String, TimedEntry<Pair<String, Int?>?>>()
    private val alMatchCache = ConcurrentHashMap<String, TimedEntry<Long?>>()
    private val episodeServerCache = ConcurrentHashMap<String, TimedEntry<List<ResolvedServer>>>()
    private val episodeListCache = ConcurrentHashMap<String, TimedEntry<List<ProviderEpisode>>>()
    private val inflightEpisodeLists = ConcurrentHashMap<String, Deferred<List<ProviderEpisode>>>()
    private val inflightServers = ConcurrentHashMap<String, Deferred<List<ResolvedServer>>>()

    private fun serverCacheKey(providerId: String, animeKey: String, ep: Double, canonicalLang: String): String =
        "$providerId|$animeKey|${(ep * 100).toInt()}|$canonicalLang"

    suspend fun discoverAnime(category: String, page: Int = 1, perPage: Int = 18): List<AnimeSummary> =
        withContext(Dispatchers.IO) {
            val cacheKey = "anilist:discover:$category:$page:$perPage"
            val nowSec = Instant.now().epochSecond
            val cached = dao.getCache(cacheKey)
            if (cached != null && cached.expiresAtEpochSec > nowSec) {
                return@withContext parseAniListList(cached.payloadJson)
            }

            val sort = when (category) {
                "popular" -> "POPULARITY_DESC"
                "top_rated" -> "SCORE_DESC"
                "upcoming" -> "POPULARITY_DESC"
                else -> "TRENDING_DESC"
            }
            val status = when (category) {
                "seasonal" -> "RELEASING"
                "upcoming" -> "NOT_YET_RELEASED"
                else -> null
            }

            val gql = """
                query (${"$"}page: Int, ${"$"}perPage: Int, ${"$"}sort: [MediaSort], ${"$"}status: MediaStatus) {
                  Page(page: ${"$"}page, perPage: ${"$"}perPage) {
                    media(type: ANIME, sort: ${"$"}sort, status: ${"$"}status, isAdult: false) {
                      id idMal
                      title { romaji english native }
                      synonyms
                      coverImage { extraLarge large }
                      bannerImage format status episodes season seasonYear averageScore genres
                      description(asHtml: false)
                    }
                  }
                }
            """.trimIndent()

            val payload = buildJsonObject {
                put("query", JsonPrimitive(gql))
                put("variables", buildJsonObject {
                    put("page", JsonPrimitive(page))
                    put("perPage", JsonPrimitive(perPage))
                    put("sort", JsonArray(listOf(JsonPrimitive(sort))))
                    if (status != null) put("status", JsonPrimitive(status))
                })
            }.toString()

            val body = postAniList(payload)
            if (body != null) {
                val parsed = parseAniListList(body)
                if (parsed.isNotEmpty()) {
                    dao.putCache(MetadataCacheEntity(cacheKey, body, nowSec + 1800))
                }
                parsed
            } else if (cached != null) {
                parseAniListList(cached.payloadJson)
            } else {
                emptyList()
            }
        }

    suspend fun searchAnime(query: String, genre: String? = null): List<AnimeSummary> =
        withContext(Dispatchers.IO) {
            val cacheKey = "anilist:search:${query.trim()}:${genre.orEmpty()}"
            val nowSec = Instant.now().epochSecond
            val cached = dao.getCache(cacheKey)
            if (cached != null && cached.expiresAtEpochSec > nowSec) {
                return@withContext parseAniListList(cached.payloadJson)
            }

            val gql = """
                query (${"$"}search: String, ${"$"}genre: String) {
                  Page(page: 1, perPage: 24) {
                    media(type: ANIME, isAdult: false, search: ${"$"}search, genre: ${"$"}genre, sort: [POPULARITY_DESC]) {
                      id idMal
                      title { romaji english native }
                      synonyms
                      coverImage { extraLarge large }
                      bannerImage format status episodes season seasonYear averageScore genres
                      description(asHtml: false)
                    }
                  }
                }
            """.trimIndent()

            val payload = buildJsonObject {
                put("query", JsonPrimitive(gql))
                put("variables", buildJsonObject {
                    if (query.isNotBlank()) put("search", JsonPrimitive(query.trim()))
                    if (!genre.isNullOrBlank()) put("genre", JsonPrimitive(genre))
                })
            }.toString()

            val body = postAniList(payload)
            if (body != null) {
                val parsed = parseAniListList(body)
                if (parsed.isNotEmpty()) {
                    dao.putCache(MetadataCacheEntity(cacheKey, body, nowSec + 1800))
                }
                parsed
            } else if (cached != null) {
                parseAniListList(cached.payloadJson)
            } else {
                emptyList()
            }
        }

    suspend fun fetchEpisodeTitlesEn(anilistId: Long): Map<Int, String> = withContext(Dispatchers.IO) {
        val cacheKey = "anilist:seps:$anilistId"
        val nowSec = Instant.now().epochSecond
        val cached = dao.getCache(cacheKey)
        val raw = if (cached != null && cached.expiresAtEpochSec > nowSec) {
            cached.payloadJson
        } else {
            val gql = """query (${"$"}id: Int) { Media(id: ${"$"}id, type: ANIME) { streamingEpisodes { title } } }"""
            val payload = buildJsonObject {
                put("query", JsonPrimitive(gql))
                put("variables", buildJsonObject { put("id", JsonPrimitive(anilistId)) })
            }.toString()
            val body = withTimeoutOrNull(4_500L) { postAniList(payload) }
            if (body != null) {
                dao.putCache(MetadataCacheEntity(cacheKey, body, nowSec + 1800))
                body
            } else {
                cached?.payloadJson
            }
        } ?: return@withContext emptyMap()

        val out = linkedMapOf<Int, String>()
        safeRun("anilist-seps") {
            val root = json.parseToJsonElement(raw).asObj() ?: return@safeRun
            val seps = root["data"].asObj()?.get("Media").asObj()?.get("streamingEpisodes").asArr() ?: return@safeRun
            seps.forEachIndexed { idx, el ->
                val rawTitle = el.asObj()?.get("title").asStr() ?: return@forEachIndexed
                val m = Regex("""^(?:Episode|Ep\.?)\s+(\d+)\s*[-–:]\s*(.+)$""", RegexOption.IGNORE_CASE).find(rawTitle.trim())
                if (m != null) {
                    val num = m.groupValues[1].toIntOrNull() ?: (idx + 1)
                    val clean = m.groupValues[2].trim()
                    if (clean.isNotEmpty()) out.putIfAbsent(num, clean)
                } else {
                    val cleaned = rawTitle.trim()
                    if (cleaned.isNotEmpty()) out.putIfAbsent(idx + 1, cleaned)
                }
            }
        }
        out
    }

    /**
     * Resolves episode list concurrently with bounded timeouts (target <2s uncached, <100ms cached).
     * Respects strictProviderId when user locked a single preferred source.
     */
    suspend fun resolveEpisodesState(
        anime: AnimeSummary,
        strictProviderId: String? = null,
        jellyfinUrl: String? = null,
        jellyfinUserId: String? = null,
        jellyfinToken: String? = null,
    ): ResolutionState<List<ProviderEpisode>> = withContext(Dispatchers.IO) {
        val policy = gate.policy()
        if (policy.offlineMode) return@withContext ResolutionState.Offline
        if (!policy.allowStreaming) {
            return@withContext ResolutionState.RecoverableError("Streaming network permission is disabled in Privacy Settings.")
        }
        val titles = (listOfNotNull(anime.titleRomaji, anime.titleEnglish, anime.titleNative) + anime.synonyms)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val result = withTimeoutOrNull(9_000L) {
            try {
                // Concurrently fetch EN episode titles while probing providers (non-blocking)
                val enDeferred = async {
                    withTimeoutOrNull(4_000L) { fetchEpisodeTitlesEn(anime.id) } ?: emptyMap()
                }
                val eps = resolveEpisodesConcurrent(
                    anilistId = anime.id,
                    malId = anime.malId,
                    titles = titles,
                    knownEpisodeCount = anime.episodes,
                    seasonYear = anime.seasonYear,
                    strictProviderId = strictProviderId,
                    jellyfinUrl = jellyfinUrl,
                    jellyfinUserId = jellyfinUserId,
                    jellyfinToken = jellyfinToken,
                )
                val enMap = enDeferred.await()
                val enriched = if (enMap.isEmpty()) eps else eps.map { ep ->
                    val enT = ep.titleEn ?: enMap[ep.episodeNumber.toInt()]
                    if (enT != ep.titleEn) ep.copy(titleEn = enT) else ep
                }
                Result.success(enriched)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                LocalDiagnostics.record("PROVIDER_ERR", "resolveEpisodesState(${anime.id}): ${t::class.simpleName}: ${t.message}")
                Result.failure(t)
            }
        } ?: run {
            LocalDiagnostics.record("TIMEOUT", "Timed out resolving episodes for anilist=${anime.id}")
            return@withContext ResolutionState.Timeout("Provider resolution timed out.")
        }

        val episodes = result.getOrElse { err ->
            return@withContext ResolutionState.RecoverableError(
                message = err.message ?: "Unexpected error resolving streams.",
                diagnosticSummary = err::class.simpleName,
            )
        }
        if (episodes.isEmpty()) {
            if (anime.status.equals("NOT_YET_RELEASED", ignoreCase = true)) {
                val releaseInfo = listOfNotNull(anime.season, anime.seasonYear?.toString())
                    .joinToString(" ")
                    .ifBlank { null }
                return@withContext ResolutionState.Unreleased(releaseInfo)
            }
            if (strictProviderId != null) {
                return@withContext ResolutionState.RecoverableError(
                    "No matching episodes found on locked source '$strictProviderId'.",
                    diagnosticSummary = "STRICT_SOURCE_EMPTY",
                )
            }
            return@withContext ResolutionState.NoEpisodes
        }
        ResolutionState.Ready(episodes)
    }

    suspend fun resolveEpisodes(
        anilistId: Long? = null,
        malId: Long? = null,
        titles: List<String>,
        knownEpisodeCount: Int? = null,
        episodeTitlesEn: Map<Int, String> = emptyMap(),
        seasonYear: Int? = null,
        strictProviderId: String? = null,
        jellyfinUrl: String? = null,
        jellyfinUserId: String? = null,
        jellyfinToken: String? = null,
    ): List<ProviderEpisode> = withContext(Dispatchers.IO) {
        val raw = resolveEpisodesConcurrent(
            anilistId, malId, titles, knownEpisodeCount, seasonYear, strictProviderId,
            jellyfinUrl, jellyfinUserId, jellyfinToken,
        )
        if (episodeTitlesEn.isEmpty()) raw else raw.map { ep ->
            ep.copy(titleEn = ep.titleEn ?: episodeTitlesEn[ep.episodeNumber.toInt()])
        }
    }

    private suspend fun resolveEpisodesConcurrent(
        anilistId: Long?,
        malId: Long?,
        titles: List<String>,
        knownEpisodeCount: Int?,
        seasonYear: Int?,
        strictProviderId: String?,
        jellyfinUrl: String?,
        jellyfinUserId: String?,
        jellyfinToken: String?,
    ): List<ProviderEpisode> = coroutineScope {
        val policy = gate.policy()
        if (policy.offlineMode || !policy.allowStreaming) return@coroutineScope emptyList()

        val cacheKey = "${anilistId ?: malId ?: titles.firstOrNull().orEmpty()}:${strictProviderId ?: "all"}"
        val now = System.currentTimeMillis()
        episodeListCache[cacheKey]?.takeIf { it.expiresAtMs > now }?.let { return@coroutineScope it.value }

        val deferred = inflightEpisodeLists.computeIfAbsent(cacheKey) {
            async {
                try {
                    val allowProvider = { id: String ->
                        val enabled = policy.enabledProviders[id] ?: (id == "animevost")
                        enabled && (strictProviderId == null || strictProviderId.equals(id, ignoreCase = true))
                    }

                    val alJob = if (allowProvider("aniliberty")) {
                        async { withTimeoutOrNull(5_500L) { safeRun("aniliberty-list") { resolveAniLiberty(titles, seasonYear, anilistId, malId) } }.orEmpty() }
                    } else null

                    val avJob = if (allowProvider("animevost")) {
                        async { withTimeoutOrNull(5_500L) { safeRun("animevost-list") { AnimeVostClient.resolveSeries(http, titles, seasonYear, ::normalizeTitle) } }.orEmpty() }
                    } else null

                    val jfJob = if (allowProvider("jellyfin") && !jellyfinUrl.isNullOrBlank() && !jellyfinUserId.isNullOrBlank() && !jellyfinToken.isNullOrBlank()) {
                        async { withTimeoutOrNull(4_500L) { safeRun("jellyfin-list") { resolveJellyfin(jellyfinUrl, jellyfinUserId, jellyfinToken, titles) } }.orEmpty() }
                    } else null

                    val azJob = if (allowProvider("anizone")) {
                        async {
                            withTimeoutOrNull(6_000L) {
                                safeRun("anizone-list") {
                                    val azMatch = findAniZoneMatchCached(anilistId, malId, titles, seasonYear) ?: return@safeRun null
                                    val ep1 = resolveAniZoneEpisode(azMatch.first, 1.0, null)
                                    val modes = ep1.map { it.audioMode }.distinct()
                                    if (modes.isEmpty()) null else Triple(azMatch.first, azMatch.second, ep1)
                                }
                            }
                        }
                    } else null

                    val zokoSubJob = if (malId != null && allowProvider("zoko")) {
                        async { withTimeoutOrNull(5_000L) { safeRun("zoko-ep1-sub") { resolveZokoEpisode(malId, 1.0, AudioMode.SUB) } } }
                    } else null
                    val zokoDubJob = if (malId != null && allowProvider("zoko")) {
                        async { withTimeoutOrNull(5_000L) { safeRun("zoko-ep1-dub") { resolveZokoEpisode(malId, 1.0, AudioMode.DUB) } } }
                    } else null

                    val combined = linkedMapOf<Int, ProviderEpisode>()
                    val filterByExpectedCount: (List<ProviderEpisode>) -> List<ProviderEpisode> = { list ->
                        if (knownEpisodeCount != null && knownEpisodeCount > 0) {
                            val minEp = list.minOfOrNull { it.episodeNumber } ?: 1.0
                            if (minEp > knownEpisodeCount) {
                                emptyList()
                            } else {
                                list.filter { it.episodeNumber >= 1.0 && it.episodeNumber <= knownEpisodeCount }
                            }
                        } else {
                            list
                        }
                    }
                    val alEps = filterByExpectedCount(alJob?.await().orEmpty())
                    val avEps = filterByExpectedCount(avJob?.await().orEmpty())
                    val jfEps = jfJob?.await().orEmpty()
                    val azData = azJob?.await()
                    val zSub = zokoSubJob?.await()
                    val zDub = zokoDubJob?.await()

                    val discoveredRuTitle = alEps.firstOrNull()?.animeTitleRu ?: avEps.firstOrNull()?.animeTitleRu
                    alEps.forEach { mergeEpisode(combined, it) }
                    avEps.forEach { mergeEpisode(combined, it) }
                    jfEps.forEach { mergeEpisode(combined, it) }

                    if (azData != null) {
                        val (slug, epCount, ep1Servers) = azData
                        val modes = ep1Servers.map { it.audioMode }.distinct()
                        val rawCount = knownEpisodeCount ?: epCount ?: combined.size
                        val count = rawCount.coerceIn(1, 2000)
                        for (n in 1..count) {
                            mergeEpisode(
                                combined,
                                ProviderEpisode(
                                    providerId = "anizone",
                                    releaseId = slug,
                                    episodeNumber = n.toDouble(),
                                    animeTitleRu = discoveredRuTitle,
                                    availableModes = modes,
                                    servers = if (n == 1) ep1Servers else emptyList(),
                                ),
                            )
                        }
                    }

                    val zServers = listOfNotNull(zSub, zDub)
                    if (malId != null && zServers.isNotEmpty()) {
                        val zModes = zServers.map { it.audioMode }.distinct()
                        val maxEx = combined.values.maxOfOrNull { it.episodeNumber.toInt() } ?: 1
                        val rawCount = knownEpisodeCount ?: maxEx
                        val count = rawCount.coerceIn(1, 2000)
                        for (n in 1..count) {
                            mergeEpisode(
                                combined,
                                ProviderEpisode(
                                    providerId = "zoko",
                                    releaseId = malId.toString(),
                                    episodeNumber = n.toDouble(),
                                    animeTitleRu = discoveredRuTitle,
                                    availableModes = zModes,
                                    servers = if (n == 1) zServers else emptyList(),
                                ),
                            )
                        }
                    }

                    val list = combined.values.map { ep ->
                        ep.copy(animeTitleRu = ep.animeTitleRu ?: discoveredRuTitle)
                    }.sortedBy { it.episodeNumber }

                    if (list.isNotEmpty()) {
                        episodeListCache[cacheKey] = TimedEntry(list, System.currentTimeMillis() + 180_000L)
                    }
                    list
                } finally {
                    inflightEpisodeLists.remove(cacheKey)
                }
            }
        }
        deferred.await()
    }

    /**
     * Resolves a playback stream for one episode honoring the 5-tier preference hierarchy,
     * strict source locking, language canonical matching, and fastest-compatible streaming.
     */
    suspend fun resolveEpisodeForPlayback(
        anilistId: Long?,
        malId: Long?,
        titles: List<String>,
        episodeNumber: Double,
        seasonYear: Int?,
        prefs: EffectivePlaybackPreferences,
        rankingPolicy: PreferredSourcePolicy,
        cachedEpisode: ProviderEpisode? = null,
    ): PlayResolveResult = withContext(Dispatchers.IO) {
        val policy = gate.policy()
        if (policy.offlineMode) {
            return@withContext PlayResolveResult.Failure(
                ErrorCategory.OFFLINE_MODE,
                "Offline mode is enabled.",
                ServerSelectionOutcome.NoCompatibleSource(prefs.audioMode),
            )
        }
        if (!policy.allowStreaming) {
            return@withContext PlayResolveResult.Failure(
                ErrorCategory.PROVIDER_UNAVAILABLE,
                "Streaming is disabled in Privacy Settings.",
                ServerSelectionOutcome.NoCompatibleSource(prefs.audioMode),
            )
        }

        val defaults = when (prefs.audioMode) {
            AudioMode.RU_DUB -> listOf("aniliberty", "animevost", "jellyfin", "anizone")
            else -> listOf("anizone", "zoko", "jellyfin")
        }
        val rankingOrder = if (rankingPolicy != PreferredSourcePolicy.AUTOMATIC) {
            ProviderPerfTracker.rankedProviderIds(rankingPolicy, defaults)
        } else {
            defaults
        }

        // Fast path: check cachedEpisode.servers when language matches and verified
        val existingServers = cachedEpisode?.servers.orEmpty()
        val animeKey = "${anilistId ?: malId ?: titles.firstOrNull().orEmpty()}:${seasonYear ?: 0}"

        // Strict locking: ONLY query the locked provider! Zero requests to unrelated providers!
        if (prefs.isStrictProviderLock && prefs.preferredProviderId != null) {
            val lockedId = prefs.preferredProviderId!!
            val enabled = policy.enabledProviders[lockedId] ?: (lockedId == "animevost")
            if (!enabled) {
                return@withContext PlayResolveResult.Failure(
                    ErrorCategory.PROVIDER_UNAVAILABLE,
                    "Locked provider '$lockedId' is disabled in Privacy Settings.",
                    ServerSelectionOutcome.UnavailableFromPreferredSource(lockedId, prefs.audioMode),
                )
            }
            val strictServers = resolveSingleProviderEpisodeCached(
                providerId = lockedId,
                animeKey = animeKey,
                anilistId = anilistId,
                malId = malId,
                titles = titles,
                episodeNumber = episodeNumber,
                seasonYear = seasonYear,
                mode = prefs.audioMode,
            )
            val normalizedStrict = strictServers.map { srv ->
                if (srv.providerId == "animevost") AnimeVostClient.verifyReachableStreams(http, srv) else srv
            }
            return@withContext when (val outcome = PreferenceResolver.selectServerAndStream(normalizedStrict, prefs, listOf(lockedId))) {
                is ServerSelectionOutcome.Selected -> {
                    val allowSkipLookup = policy.allowSkipTimes &&
                        (prefs.skipOpeningMode != io.github.astronyd.astroanime.core.SkipActionMode.DISABLED ||
                            prefs.skipEndingMode != io.github.astronyd.astroanime.core.SkipActionMode.DISABLED)
                    val skips = resolveSkipTimesBounded(outcome.server, malId, episodeNumber, cachedEpisode?.durationSeconds ?: 1440.0, allowSkipLookup)
                    PlayResolveResult.Success(outcome.server, outcome.stream, normalizedStrict, skips)
                }
                is ServerSelectionOutcome.LanguageUnavailableFromPreferredSource -> {
                    PlayResolveResult.Failure(
                        ErrorCategory.REQUESTED_AUDIO_UNAVAILABLE,
                        "${prefs.audioMode.name} is unavailable from ${lockedId.replaceFirstChar { it.uppercase() }}.",
                        outcome,
                    )
                }
                else -> {
                    PlayResolveResult.Failure(
                        ErrorCategory.PROVIDER_UNAVAILABLE,
                        "This episode is unavailable from ${lockedId.replaceFirstChar { it.uppercase() }}.",
                        ServerSelectionOutcome.UnavailableFromPreferredSource(lockedId, prefs.audioMode),
                    )
                }
            }
        }

        // Check if existingServers already satisfies preference & preferred provider without network wait
        if (existingServers.isNotEmpty()) {
            val preOutcome = PreferenceResolver.selectServerAndStream(existingServers, prefs, rankingOrder)
            if (preOutcome is ServerSelectionOutcome.Selected) {
                val chosen = if (preOutcome.server.providerId == "animevost") {
                    AnimeVostClient.verifyReachableStreams(http, preOutcome.server)
                } else {
                    preOutcome.server
                }
                val stream = ServerFallbackSelector.selectQuality(chosen.streams, prefs.preferredQuality) ?: preOutcome.stream
                val skips = resolveSkipTimesBounded(chosen, malId, episodeNumber, cachedEpisode?.durationSeconds ?: 1440.0, policy.allowSkipTimes)
                return@withContext PlayResolveResult.Success(chosen, stream, existingServers, skips)
            }
        }

        // Preferred provider fast check first (target <2s)
        val prefId = prefs.preferredProviderId
        val allDiscovered = mutableListOf<ResolvedServer>()
        allDiscovered.addAll(existingServers)

        if (prefId != null && (policy.enabledProviders[prefId] ?: (prefId == "animevost"))) {
            val prefSrvs = withTimeoutOrNull(4_500L) {
                resolveSingleProviderEpisodeCached(prefId, animeKey, anilistId, malId, titles, episodeNumber, seasonYear, prefs.audioMode)
            }.orEmpty()
            allDiscovered.addAll(prefSrvs)
            val outcome = PreferenceResolver.selectServerAndStream(prefSrvs, prefs, rankingOrder)
            if (outcome is ServerSelectionOutcome.Selected) {
                val chosen = if (outcome.server.providerId == "animevost") {
                    AnimeVostClient.verifyReachableStreams(http, outcome.server)
                } else {
                    outcome.server
                }
                val stream = ServerFallbackSelector.selectQuality(chosen.streams, prefs.preferredQuality) ?: outcome.stream
                val skips = resolveSkipTimesBounded(chosen, malId, episodeNumber, cachedEpisode?.durationSeconds ?: 1440.0, policy.allowSkipTimes)
                return@withContext PlayResolveResult.Success(chosen, stream, allDiscovered.distinctByServer(), skips)
            }
        }

        // Concurrent fan-out over remaining compatible providers for the requested audio mode ONLY
        val candidateProviders = rankingOrder.filter { it != prefId && (policy.enabledProviders[it] ?: (it == "animevost")) }
        val resolvedBatch = coroutineScope {
            candidateProviders.map { pid ->
                async {
                    withTimeoutOrNull(5_500L) {
                        resolveSingleProviderEpisodeCached(pid, animeKey, anilistId, malId, titles, episodeNumber, seasonYear, prefs.audioMode)
                    }.orEmpty()
                }
            }.flatMap { it.await() }
        }
        allDiscovered.addAll(resolvedBatch)
        val merged = allDiscovered.distinctByServer()

        return@withContext when (val outcome = PreferenceResolver.selectServerAndStream(merged, prefs, rankingOrder)) {
            is ServerSelectionOutcome.Selected -> {
                val chosen = if (outcome.server.providerId == "animevost") {
                    AnimeVostClient.verifyReachableStreams(http, outcome.server)
                } else {
                    outcome.server
                }
                val stream = ServerFallbackSelector.selectQuality(chosen.streams, prefs.preferredQuality) ?: outcome.stream
                val skips = resolveSkipTimesBounded(chosen, malId, episodeNumber, cachedEpisode?.durationSeconds ?: 1440.0, policy.allowSkipTimes)
                PlayResolveResult.Success(chosen, stream, merged, skips)
            }
            else -> {
                PlayResolveResult.Failure(
                    ErrorCategory.REQUESTED_AUDIO_UNAVAILABLE,
                    "No compatible ${prefs.audioMode.name} source available for Episode ${episodeNumber.toInt()}.",
                    outcome,
                )
            }
        }
    }

    private suspend fun resolveSkipTimesBounded(
        srv: ResolvedServer,
        malId: Long?,
        ep: Double,
        durationSec: Double,
        allowSkipTimes: Boolean,
    ): List<SkipInterval> {
        if (srv.skipIntervals.isNotEmpty()) return srv.skipIntervals
        if (!allowSkipTimes || malId == null) return emptyList()
        return withTimeoutOrNull(2_500L) { fetchSkipTimes(malId, ep.toInt(), durationSec) }.orEmpty()
    }

    private suspend fun resolveSingleProviderEpisodeCached(
        providerId: String,
        animeKey: String,
        anilistId: Long?,
        malId: Long?,
        titles: List<String>,
        episodeNumber: Double,
        seasonYear: Int?,
        mode: AudioMode,
    ): List<ResolvedServer> {
        val canon = AudioLanguageNormalizer.canonicalForMode(mode)
        val cKey = serverCacheKey(providerId, animeKey, episodeNumber, canon)
        val now = System.currentTimeMillis()
        episodeServerCache[cKey]?.takeIf { it.expiresAtMs > now }?.let { return it.value }

        val resolved = when (providerId.lowercase()) {
            "anizone" -> safeRun("anizone-single") {
                val az = findAniZoneMatchCached(anilistId, malId, titles, seasonYear) ?: return@safeRun emptyList()
                resolveAniZoneEpisode(az.first, episodeNumber, mode)
            }.orEmpty()
            "zoko" -> if (malId == null || mode == AudioMode.RU_DUB) emptyList() else safeRun("zoko-single") {
                listOfNotNull(resolveZokoEpisode(malId, episodeNumber, mode))
            }.orEmpty()
            "aniliberty" -> if (mode != AudioMode.RU_DUB) emptyList() else safeRun("aniliberty-single") {
                val eps = resolveAniLiberty(titles, seasonYear, anilistId, malId)
                eps.firstOrNull { kotlin.math.abs(it.episodeNumber - episodeNumber) < 0.05 }?.servers.orEmpty()
            }.orEmpty()
            "animevost" -> if (mode != AudioMode.RU_DUB) emptyList() else safeRun("animevost-single") {
                val eps = AnimeVostClient.resolveSeries(http, titles, seasonYear, ::normalizeTitle)
                eps.firstOrNull { kotlin.math.abs(it.episodeNumber - episodeNumber) < 0.05 }?.servers.orEmpty()
            }.orEmpty()
            else -> emptyList()
        }
        if (resolved.isNotEmpty()) {
            episodeServerCache[cKey] = TimedEntry(resolved, System.currentTimeMillis() + 180_000L)
        }
        return resolved
    }

    suspend fun resolveAllEpisodeServers(
        anilistId: Long?,
        malId: Long?,
        titles: List<String>,
        episodeNumber: Double,
        seasonYear: Int? = null,
        strictProviderId: String? = null,
    ): List<ResolvedServer> = withContext(Dispatchers.IO) {
        val policy = gate.policy()
        if (policy.offlineMode || !policy.allowStreaming) return@withContext emptyList()
        val dedupKey = "all|${anilistId ?: malId}|${(episodeNumber * 100).toInt()}|${strictProviderId ?: "all"}"
        val allow = { id: String ->
            (policy.enabledProviders[id] ?: (id == "animevost")) &&
                (strictProviderId == null || strictProviderId.equals(id, ignoreCase = true))
        }

        val deferred = inflightServers.computeIfAbsent(dedupKey) {
            CoroutineScope(Dispatchers.IO).async {
                try {
                    coroutineScope {
                        val alJob = if (allow("aniliberty")) {
                            async { withTimeoutOrNull(4_500L) { safeRun("al-all") { resolveAniLiberty(titles, seasonYear, anilistId, malId).firstOrNull { kotlin.math.abs(it.episodeNumber - episodeNumber) < 0.05 }?.servers } }.orEmpty() }
                        } else null
                        val avJob = if (allow("animevost")) {
                            async { withTimeoutOrNull(4_500L) { safeRun("av-all") { AnimeVostClient.resolveSeries(http, titles, seasonYear, ::normalizeTitle).firstOrNull { kotlin.math.abs(it.episodeNumber - episodeNumber) < 0.05 }?.servers } }.orEmpty() }
                        } else null
                        val azJob = if (allow("anizone")) {
                            async {
                                withTimeoutOrNull(5_500L) {
                                    safeRun("az-all") {
                                        findAniZoneMatchCached(anilistId, malId, titles, seasonYear)?.let { az ->
                                            resolveAniZoneEpisode(az.first, episodeNumber, null)
                                        }
                                    }
                                }.orEmpty()
                            }
                        } else null
                        val zSubJob = if (malId != null && allow("zoko")) {
                            async { withTimeoutOrNull(4_500L) { safeRun("zk-all-sub") { resolveZokoEpisode(malId, episodeNumber, AudioMode.SUB) } } }
                        } else null
                        val zDubJob = if (malId != null && allow("zoko")) {
                            async { withTimeoutOrNull(4_500L) { safeRun("zk-all-dub") { resolveZokoEpisode(malId, episodeNumber, AudioMode.DUB) } } }
                        } else null

                        buildList {
                            addAll(alJob?.await().orEmpty())
                            addAll(avJob?.await().orEmpty())
                            addAll(azJob?.await().orEmpty())
                            zSubJob?.await()?.let { add(it) }
                            zDubJob?.await()?.let { add(it) }
                        }.distinctByServer()
                    }
                } finally {
                    inflightServers.remove(dedupKey)
                }
            }
        }
        deferred.await()
    }

    suspend fun resolveEpisodeStream(
        anilistId: Long?,
        malId: Long?,
        titles: List<String>,
        episodeNumber: Double,
        mode: AudioMode,
        dubStudio: String? = null,
        seasonYear: Int? = null,
        strictProviderId: String? = null,
    ): ResolvedServer? {
        val prefs = EffectivePlaybackPreferences(
            audioMode = mode,
            audioLanguage = AudioLanguageNormalizer.canonicalForMode(mode),
            preferredProviderId = strictProviderId,
            sourceBehavior = if (strictProviderId != null) io.github.astronyd.astroanime.core.SourceBehavior.STRICT_ONLY
            else io.github.astronyd.astroanime.core.SourceBehavior.PREFER_WITH_FALLBACK,
            isStrictProviderLock = strictProviderId != null,
            preferredQuality = "auto",
            preferredSubtitle = "en",
            preferredDubStudio = dubStudio,
            skipOpeningMode = io.github.astronyd.astroanime.core.SkipActionMode.SHOW_BUTTON,
            skipEndingMode = io.github.astronyd.astroanime.core.SkipActionMode.SHOW_BUTTON,
            skipAutoCountdownSeconds = 3,
        )
        return when (val r = resolveEpisodeForPlayback(anilistId, malId, titles, episodeNumber, seasonYear, prefs, PreferredSourcePolicy.AUTOMATIC)) {
            is PlayResolveResult.Success -> r.server
            is PlayResolveResult.Failure -> null
        }
    }

    suspend fun switchEpisodeAudioOrLoad(
        current: io.github.astronyd.astroanime.core.PlaybackRequest,
        targetEpisode: ProviderEpisode,
        targetMode: AudioMode,
        targetStudio: String?,
        targetQuality: String,
        targetPositionMs: Long,
        targetPaused: Boolean,
        targetSpeed: Float,
        targetSubtitlePref: String?,
        uiLang: String,
        explicitProviderId: String? = null,
        strictLock: Boolean = current.strictSourceOnly,
        rankingPolicy: PreferredSourcePolicy = PreferredSourcePolicy.AUTOMATIC,
    ): io.github.astronyd.astroanime.core.PlaybackRequest? {
        val prefs = EffectivePlaybackPreferences(
            audioMode = targetMode,
            audioLanguage = AudioLanguageNormalizer.canonicalForMode(targetMode),
            preferredProviderId = explicitProviderId ?: if (strictLock) current.strictProviderId else null,
            sourceBehavior = if (strictLock) io.github.astronyd.astroanime.core.SourceBehavior.STRICT_ONLY
            else io.github.astronyd.astroanime.core.SourceBehavior.PREFER_WITH_FALLBACK,
            isStrictProviderLock = strictLock && (explicitProviderId ?: current.strictProviderId) != null,
            preferredQuality = targetQuality,
            preferredSubtitle = targetSubtitlePref ?: "en",
            preferredDubStudio = targetStudio,
            skipOpeningMode = current.skipOpeningMode,
            skipEndingMode = current.skipEndingMode,
            skipAutoCountdownSeconds = current.skipAutoCountdownSeconds,
        )
        return when (
            val res = resolveEpisodeForPlayback(
                anilistId = current.anilistId,
                malId = current.malId,
                titles = current.animeTitles,
                episodeNumber = targetEpisode.episodeNumber,
                seasonYear = current.seasonYear,
                prefs = prefs,
                rankingPolicy = rankingPolicy,
                cachedEpisode = targetEpisode,
            )
        ) {
            is PlayResolveResult.Success -> {
                current.copy(
                    episodeNumber = targetEpisode.episodeNumber,
                    episodeTitle = targetEpisode.localizedTitle(uiLang),
                    sourceKind = res.server.providerId,
                    uri = res.stream.url,
                    headers = res.stream.headers,
                    externalSubtitles = res.server.subtitles.ifEmpty { current.externalSubtitles },
                    skipIntervals = res.skipIntervals,
                    startPositionMs = targetPositionMs,
                    preferredAudio = AudioLanguageNormalizer.canonicalForMode(targetMode),
                    preferredSubtitle = targetSubtitlePref,
                    availableStreams = res.server.streams,
                    availableServers = (res.allServers + res.server).distinctByServer(),
                    activeServerName = res.server.serverName,
                    currentQuality = res.stream.quality,
                    maxVideoHeight = res.stream.maxHeight,
                    isDemuxedMaster = res.stream.isDemuxedMaster,
                    audioMode = targetMode,
                    dubStudio = res.server.dubStudio ?: targetStudio,
                    startPaused = targetPaused,
                    playbackSpeed = targetSpeed,
                )
            }
            is PlayResolveResult.Failure -> null
        }
    }

    private fun resolveZokoEpisode(malId: Long, ep: Double, mode: AudioMode): ResolvedServer? {
        val t0 = System.currentTimeMillis()
        val modeStr = if (mode == AudioMode.DUB) "dub" else "sub"
        val epStr = if (ep % 1.0 == 0.0) ep.toInt().toString() else ep.toString()
        val req = Request.Builder()
            .url("https://zokoanime.video/stream/mal/$malId/$epStr/$modeStr")
            .header("Referer", "https://zokoanime.video/")
            .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "zoko"))
            .build()
        val html = safeRun("zoko-html-$malId-$modeStr") {
            http.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        } ?: run {
            ProviderPerfTracker.recordFailure("zoko", true)
            return null
        }
        val idx = html.indexOf("window.__P")
        if (idx < 0) {
            ProviderPerfTracker.recordFailure("zoko", false)
            return null
        }
        val blob = html.substring(idx).split('"').getOrNull(1) ?: return null
        val raw = runCatching { Base64.getMimeDecoder().decode(blob.trim()) }.getOrNull() ?: return null
        val key = "otaku-embed-v1".toByteArray()
        for (i in raw.indices) {
            raw[i] = (raw[i].toInt() xor key[i % key.size].toInt()).toByte()
        }
        val payload = runCatching { json.parseToJsonElement(String(raw)).asObj() }.getOrNull() ?: return null
        val masterUrl = payload["src"].asStr()?.takeIf { it.startsWith("http") }
            ?: payload["backup_src"].asStr()?.takeIf { it.startsWith("http") }
            ?: return null

        val headers = mapOf("Referer" to "https://zokoanime.video/")
        val m3u8Text = safeRun("zoko-m3u8-$malId-$modeStr") {
            http.newCall(
                Request.Builder()
                    .url(masterUrl)
                    .header("Referer", "https://zokoanime.video/")
                    .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "zoko"))
                    .build(),
            ).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        }.orEmpty()

        val parsedHls = HlsPlaylistParser.parse(masterUrl, m3u8Text, headers)
        val expectedCanonical = AudioLanguageNormalizer.canonicalForMode(mode)

        // Strict canonical language check: NEVER classify a demuxed stream lacking the requested language track as valid
        if (parsedHls.isDemuxedMaster && parsedHls.audioLanguages.isNotEmpty()) {
            val hasRequested = parsedHls.audioLanguages.any { AudioLanguageNormalizer.matches(it, expectedCanonical) }
            if (!hasRequested) {
                LocalDiagnostics.record("ZOKO_LANG", "Zoko $modeStr lacks canonical=$expectedCanonical (found=${parsedHls.audioLanguages})")
                return null
            }
        }

        // Reject if Zoko explicit `default_audio` explicitly proves opposite language on single-audio DUB/SUB
        val payloadDefCanon = AudioLanguageNormalizer.normalize(payload["default_audio"].asStr())
        if (!parsedHls.isDemuxedMaster && payloadDefCanon != null && payloadDefCanon != expectedCanonical) {
            LocalDiagnostics.record("ZOKO_MISMATCH", "Zoko $modeStr default_audio=$payloadDefCanon != expected=$expectedCanonical")
            return null
        }

        val subs = payload["subtitles"].asArr()?.mapNotNull { el ->
            val s = el.asObj() ?: return@mapNotNull null
            val u = s["src"].asStr() ?: s["url"].asStr() ?: return@mapNotNull null
            if (!u.startsWith("http")) return@mapNotNull null
            val lbl = s["label"].asStr() ?: "Subtitle"
            val l = AudioLanguageNormalizer.normalize(s["lang"].asStr()) ?: "en"
            ExternalSubtitle(u, lbl, l, "vtt")
        }.orEmpty()

        val skips = buildList {
            val skipObj = payload["skip"].asObj()
            if (skipObj != null) {
                listOf("intro" to "op", "outro" to "ed").forEach { (field, kind) ->
                    val w = skipObj[field].asObj()
                    val s = w?.get("start").asDouble()
                    val e = w?.get("end").asDouble()
                    if (s != null && e != null && e > s) add(SkipInterval(kind, s, e))
                }
            }
        }

        ProviderPerfTracker.recordSuccess("zoko", System.currentTimeMillis() - t0)
        val availLangs = parsedHls.audioLanguages.ifEmpty { listOf(expectedCanonical) }
        return ResolvedServer(
            providerId = "zoko",
            providerName = "Zoko",
            serverName = if (mode == AudioMode.DUB) "Zoko HLS (ENG DUB)" else "Zoko HLS (SUB)",
            audioMode = mode,
            audioLanguage = expectedCanonical,
            streams = parsedHls.streams,
            subtitles = subs,
            skipIntervals = skips,
            streamFormat = if (parsedHls.isDemuxedMaster) "HLS (Demuxed Audio)" else "HLS",
            availableLanguages = availLangs,
            availableQualities = parsedHls.streams.map { it.quality }.distinct(),
        )
    }

    private fun extractJsSingleQuoted(html: String, marker: String): String? {
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        var i = idx + marker.length
        if (i >= html.length || html[i] != '\'') return null
        i++
        val sb = StringBuilder()
        while (i < html.length) {
            val c = html[i]
            if (c == '\'') break
            if (c == '\\' && i + 1 < html.length) {
                when (val nxt = html[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '\'' -> { sb.append('\''); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'u' -> {
                        if (i + 5 < html.length) {
                            val cp = html.substring(i + 2, i + 6).toIntOrNull(16)
                            if (cp != null) sb.append(cp.toChar())
                            i += 6
                        } else i += 2
                    }
                    else -> { sb.append(nxt); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun normalizeTitle(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() || it.isWhitespace() }.trim().replace(Regex("\\s+"), " ")

    private fun findAniZoneMatchCached(anilistId: Long?, malId: Long?, titles: List<String>, seasonYear: Int?): Pair<String, Int?>? {
        val key = "${anilistId ?: malId ?: titles.firstOrNull().orEmpty()}:${seasonYear ?: 0}"
        val now = System.currentTimeMillis()
        azMatchCache[key]?.takeIf { it.expiresAtMs > now }?.let { return it.value }
        val found = findAniZoneMatch(titles, seasonYear)
        azMatchCache[key] = TimedEntry(found, now + 900_000L)
        return found
    }

    private fun findAniZoneMatch(titles: List<String>, seasonYear: Int? = null): Pair<String, Int?>? {
        val queries = titles.map { it.trim() }.filter { it.isNotEmpty() && it.any { c -> c.code < 128 && c.isLetterOrDigit() } }.take(2)
        for (q in queries) {
            val url = safeRun("anizone-url") {
                "https://anizone.to/anime".toHttpUrl().newBuilder().addQueryParameter("search", q).build()
            } ?: continue
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://anizone.to/")
                .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "anizone"))
                .build()
            val html = safeRun("anizone-search-$q") {
                http.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
            } ?: continue
            val raw = extractJsSingleQuoted(html, "items: JSON.parse(") ?: continue
            val arr = runCatching { json.parseToJsonElement(raw).asArr() }.getOrNull() ?: continue
            var bestScore = 0
            var best: Pair<String, Int?>? = null
            for (el in arr) {
                val obj = el.asObj() ?: continue
                val slug = obj["slug"].asStr() ?: continue
                val mainTitle = obj["main_title"].asStr().orEmpty()
                val epCount = obj["episode_count"].asInt()
                val names = buildList {
                    if (mainTitle.isNotBlank()) add(mainTitle)
                    addAll(obj["title_list"].extractStrings())
                }
                val candYear = names.firstNotNullOfOrNull { n ->
                    Regex("""\b(19\d{2}|20\d{2})\b""").find(n)?.groupValues?.get(1)?.toIntOrNull()
                }
                val score = TitleMatcher.scoreCandidate(
                    candidateNames = names,
                    targetTitles = titles,
                    expectedYear = seasonYear,
                    candidateYear = candYear,
                )
                if (score >= 55 && score > bestScore) {
                    bestScore = score
                    best = slug to epCount
                }
            }
            if (best != null) return best
        }
        return null
    }

    private fun resolveAniZoneEpisode(slug: String, ep: Double, requestedMode: AudioMode?): List<ResolvedServer> {
        val t0 = System.currentTimeMillis()
        val epStr = if (ep % 1.0 == 0.0) ep.toInt().toString() else ep.toString()
        val req = Request.Builder()
            .url("https://anizone.to/anime/$slug/$epStr")
            .header("Referer", "https://anizone.to/")
            .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "anizone"))
            .build()
        val html = safeRun("anizone-ep-$slug-$epStr") {
            http.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        } ?: run {
            ProviderPerfTracker.recordFailure("anizone", true)
            return emptyList()
        }
        val raw = extractJsSingleQuoted(html, "vidstackPlayer(JSON.parse(") ?: return emptyList()
        val playerObj = runCatching { json.parseToJsonElement(raw).asObj() }.getOrNull() ?: return emptyList()
        val masterUrl = playerObj["src"].asStr()?.takeIf { it.startsWith("http") } ?: return emptyList()
        val subs = playerObj["subtitles"].asArr()?.mapNotNull { el ->
            val s = el.asObj() ?: return@mapNotNull null
            val u = s["file"].asStr() ?: s["url"].asStr() ?: return@mapNotNull null
            if (!u.startsWith("http")) return@mapNotNull null
            val lbl = s["title"].asStr() ?: s["label"].asStr() ?: "Subtitle"
            val lang = AudioLanguageNormalizer.normalize(s["language"].asStr()) ?: "en"
            val fmt = s["format"].asStr() ?: "ass"
            ExternalSubtitle(u, lbl, lang, fmt)
        }.orEmpty()

        val azHeaders = mapOf("Referer" to "https://anizone.to/")
        val m3u8Text = safeRun("anizone-m3u8-$slug") {
            http.newCall(
                Request.Builder()
                    .url(masterUrl)
                    .header("Referer", "https://anizone.to/")
                    .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "anizone"))
                    .build(),
            ).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
        }.orEmpty()

        val parsedHls = HlsPlaylistParser.parse(masterUrl, m3u8Text, azHeaders)
        val audioLangs = parsedHls.audioLanguages
        // Only infer Japanese default when #EXT-X-MEDIA has zero audio declarations AND subtitles are present
        val hasJa = audioLangs.any { it == "ja" } || (audioLangs.isEmpty() && subs.isNotEmpty())
        val hasEn = audioLangs.any { it == "en" }
        val hasRu = audioLangs.any { it == "ru" }
        val fmtLabel = if (parsedHls.isDemuxedMaster) "HLS (Demuxed Audio)" else "HLS"
        val quals = parsedHls.streams.map { it.quality }.distinct()
        val langs = audioLangs.ifEmpty { if (hasJa) listOf("ja") else emptyList() }

        ProviderPerfTracker.recordSuccess("anizone", System.currentTimeMillis() - t0)
        return buildList {
            if (hasJa && (requestedMode == null || requestedMode == AudioMode.SUB)) {
                add(ResolvedServer("anizone", "AniZone", "AniZone HLS (SUB)", AudioMode.SUB, "ja", null, parsedHls.streams, subs, streamFormat = fmtLabel, availableLanguages = langs, availableQualities = quals))
            }
            if (hasEn && (requestedMode == null || requestedMode == AudioMode.DUB)) {
                add(ResolvedServer("anizone", "AniZone", "AniZone HLS (ENG DUB)", AudioMode.DUB, "en", null, parsedHls.streams, subs, streamFormat = fmtLabel, availableLanguages = langs, availableQualities = quals))
            }
            if (hasRu && (requestedMode == null || requestedMode == AudioMode.RU_DUB)) {
                add(ResolvedServer("anizone", "AniZone", "AniZone HLS (RU DUB)", AudioMode.RU_DUB, "ru", null, parsedHls.streams, subs, streamFormat = fmtLabel, availableLanguages = langs, availableQualities = quals))
            }
        }
    }

    suspend fun fetchSkipTimes(malId: Long, episode: Int, lengthSec: Double): List<SkipInterval> =
        withContext(Dispatchers.IO) {
            val url = "https://api.aniskip.com/v2/skip-times/$malId/$episode?types=op&types=ed&types=recap&episodeLength=${lengthSec.toInt()}"
            val req = Request.Builder()
                .url(url)
                .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.SKIP_TIMES, null))
                .build()
            runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).asObj() ?: return@use emptyList()
                    if (root["found"].asStr() != "true") return@use emptyList()
                    root["results"].asArr()?.mapNotNull { el ->
                        val o = el.asObj() ?: return@mapNotNull null
                        val kind = o["skipType"].asStr() ?: return@mapNotNull null
                        val iv = o["interval"].asObj() ?: return@mapNotNull null
                        val s = iv["startTime"].asDouble() ?: return@mapNotNull null
                        val e = iv["endTime"].asDouble() ?: return@mapNotNull null
                        if (e > s && s >= 0.0) SkipInterval(kind, s, e) else null
                    }.orEmpty()
                }
            }.getOrDefault(emptyList())
        }

    internal fun pickBestAniLibertyRelease(
        arr: JsonArray,
        titles: List<String>,
        seasonYear: Int? = null,
        expectedMalId: Long? = null,
    ): Long? {
        var bestScore = 0
        var bestId: Long? = null
        for (el in arr) {
            val o = el.asObj() ?: continue
            val id = o["id"].asLong() ?: continue
            val nameObj = o["name"].asObj()
            val year = o["year"].asInt()
            val candMalId = o["mal"].asObj()?.get("id").asLong()
            val names = listOfNotNull(
                nameObj?.get("english").asStr(),
                nameObj?.get("main").asStr(),
                nameObj?.get("alternative").asStr(),
            )
            val score = TitleMatcher.scoreCandidate(
                candidateNames = names,
                targetTitles = titles,
                expectedMalId = expectedMalId,
                candidateMalId = candMalId,
                expectedYear = seasonYear,
                candidateYear = year,
            )
            if (score >= 60 && score > bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }

    private fun resolveAniLiberty(
        titles: List<String>,
        seasonYear: Int? = null,
        anilistId: Long? = null,
        malId: Long? = null,
    ): List<ProviderEpisode> {
        val t0 = System.currentTimeMillis()
        val matchKey = "${anilistId ?: malId ?: titles.firstOrNull().orEmpty()}:${seasonYear ?: 0}"
        val now = System.currentTimeMillis()
        var releaseId: Long? = alMatchCache[matchKey]?.takeIf { it.expiresAtMs > now }?.value
        if (releaseId == null) {
            for (candidate in titles.filter { it.isNotBlank() }.take(3)) {
                val searchUrl = safeRun("al-url") {
                    "https://aniliberty.top/api/v1/app/search/releases".toHttpUrl()
                        .newBuilder()
                        .addQueryParameter("query", candidate.trim())
                        .build()
                } ?: continue
                val req = Request.Builder()
                    .url(searchUrl)
                    .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "aniliberty"))
                    .build()
                val found = safeRun("aniliberty-search-$candidate") {
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).asArr() ?: return@use null
                        pickBestAniLibertyRelease(arr, titles, seasonYear, malId)
                    }
                }
                if (found != null) {
                    releaseId = found
                    break
                }
            }
            alMatchCache[matchKey] = TimedEntry(releaseId, now + 900_000L)
        }
        val rid = releaseId ?: return emptyList()
        val relReq = Request.Builder()
            .url("https://aniliberty.top/api/v1/anime/releases/$rid")
            .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "aniliberty"))
            .build()
        val list = safeRun("aniliberty-rel-$rid") {
            http.newCall(relReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).asObj() ?: return@use emptyList()
                val animeTitleRu = root["name"].asObj()?.get("main").asStr()
                val eps = root["episodes"].asArr() ?: return@use emptyList()
                eps.mapNotNull { el ->
                    val o = el.asObj() ?: return@mapNotNull null
                    val ordinal = o["ordinal"].asDouble() ?: return@mapNotNull null
                    val streams = buildList {
                        listOf("hls_1080" to ("1080p" to 1080), "hls_720" to ("720p" to 720), "hls_480" to ("480p" to 480))
                            .forEach { (field, meta) ->
                                val u = o[field].asStr()
                                if (!u.isNullOrBlank() && u.startsWith("http")) {
                                    add(EpisodeStream(u, "hls", meta.first, meta.second, maxHeight = meta.second))
                                }
                            }
                    }
                    if (streams.isEmpty()) return@mapNotNull null
                    val skips = buildList {
                        parseSkipObj(o["opening"].asObj(), "op")?.let { add(it) }
                        parseSkipObj(o["ending"].asObj(), "ed")?.let { add(it) }
                    }
                    val server = ResolvedServer(
                        providerId = "aniliberty",
                        providerName = "AniLiberty",
                        serverName = "AniLiberty HLS",
                        audioMode = AudioMode.RU_DUB,
                        audioLanguage = "ru",
                        dubStudio = "AniLiberty",
                        streams = streams,
                        skipIntervals = skips,
                        streamFormat = "HLS",
                        availableLanguages = listOf("ru"),
                        availableQualities = streams.map { it.quality }.distinct(),
                    )
                    val epRu = o["name"].asStr()
                    val epEn = o["name_english"].asStr()
                    ProviderEpisode(
                        providerId = "aniliberty",
                        releaseId = rid.toString(),
                        episodeNumber = ordinal,
                        title = epEn,
                        titleEn = epEn,
                        titleRu = epRu,
                        animeTitleRu = animeTitleRu,
                        durationSeconds = o["duration"].asDouble(),
                        availableModes = listOf(AudioMode.RU_DUB),
                        dubStudios = listOf("AniLiberty"),
                        servers = listOf(server),
                    )
                }
            }
        }.orEmpty()
        if (list.isNotEmpty()) {
            ProviderPerfTracker.recordSuccess("aniliberty", System.currentTimeMillis() - t0)
        } else {
            ProviderPerfTracker.recordFailure("aniliberty", false)
        }
        return list
    }

    private fun resolveJellyfin(
        serverUrl: String,
        userId: String,
        token: String,
        titles: List<String>,
    ): List<ProviderEpisode> {
        val base = serverUrl.trimEnd('/')
        for (candidate in titles.filter { it.isNotBlank() }.take(2)) {
            val searchUrl = safeRun("jf-url") {
                "$base/Users/$userId/Items".toHttpUrl().newBuilder()
                    .addQueryParameter("searchTerm", candidate.trim())
                    .addQueryParameter("IncludeItemTypes", "Series")
                    .addQueryParameter("Recursive", "true")
                    .build()
            } ?: continue
            val req = Request.Builder()
                .url(searchUrl)
                .header("X-Emby-Token", token)
                .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "jellyfin"))
                .build()
            val seriesId = safeRun("jellyfin-search") {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).asObj() ?: return@use null
                    root["Items"].asArr()?.firstOrNull()?.asObj()?.get("Id").asStr()
                }
            } ?: continue

            val epsUrl = "$base/Shows/$seriesId/Episodes".toHttpUrl().newBuilder()
                .addQueryParameter("userId", userId)
                .addQueryParameter("Fields", "MediaSources,MediaStreams")
                .build()
            val epReq = Request.Builder()
                .url(epsUrl)
                .header("X-Emby-Token", token)
                .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "jellyfin"))
                .build()
            return safeRun("jellyfin-eps") {
                http.newCall(epReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).asObj() ?: return@use emptyList()
                    val items = root["Items"].asArr() ?: return@use emptyList()
                    items.mapNotNull { el ->
                        val o = el.asObj() ?: return@mapNotNull null
                        val id = o["Id"].asStr() ?: return@mapNotNull null
                        val epNum = o["IndexNumber"].asDouble() ?: 1.0
                        val name = o["Name"].asStr()
                        val hdrs = mapOf("X-Emby-Token" to token)
                        val direct = EpisodeStream("$base/Videos/$id/stream?static=true", "mp4", "source", 1080, hdrs)
                        val hls = EpisodeStream("$base/Videos/$id/master.m3u8", "hls", "auto", null, hdrs)
                        val server = ResolvedServer(
                            providerId = "jellyfin",
                            providerName = "Jellyfin",
                            serverName = "Jellyfin Direct",
                            audioMode = AudioMode.SUB,
                            audioLanguage = "ja",
                            streams = listOf(direct, hls),
                            downloadable = true,
                            streamFormat = "MP4 / HLS",
                            availableLanguages = listOf("ja"),
                            availableQualities = listOf("source", "auto"),
                        )
                        ProviderEpisode(
                            providerId = "jellyfin",
                            releaseId = seriesId,
                            episodeNumber = epNum,
                            title = name,
                            availableModes = listOf(AudioMode.SUB),
                            servers = listOf(server),
                        )
                    }
                }
            }.orEmpty()
        }
        return emptyList()
    }

    private fun parseSkipObj(obj: JsonObject?, kind: String): SkipInterval? {
        if (obj == null) return null
        val s = obj["start"].asDouble() ?: return null
        val e = obj["stop"].asDouble() ?: return null
        return if (e > s && s >= 0.0) SkipInterval(kind, s, e) else null
    }

    private fun postAniList(payload: String): String? {
        val req = Request.Builder()
            .url("https://graphql.anilist.co")
            .post(payload.toRequestBody(mediaJson))
            .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.METADATA, null))
            .build()
        return safeRun("anilist-post") {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }
    }

    private fun parseAniListList(raw: String): List<AnimeSummary> {
        return runCatching {
            val root = json.parseToJsonElement(raw).asObj() ?: return emptyList()
            val media = root["data"].asObj()?.get("Page").asObj()?.get("media").asArr()
                ?: return emptyList()
            media.mapNotNull { el ->
                val m = el.asObj() ?: return@mapNotNull null
                val id = m["id"].asLong() ?: return@mapNotNull null
                val tObj = m["title"].asObj()
                val romaji = tObj?.get("romaji").asStr()
                    ?: tObj?.get("english").asStr() ?: "Untitled"
                val cover = m["coverImage"].asObj()
                val synonymsList = m["synonyms"].asArr()?.mapNotNull { it.asStr() }.orEmpty()
                val ruSyn = synonymsList.firstOrNull { s -> s.any { ch -> ch in '\u0400'..'\u04FF' } }
                AnimeSummary(
                    id = id,
                    malId = m["idMal"].asLong(),
                    titleRomaji = romaji,
                    titleEnglish = tObj?.get("english").asStr(),
                    titleNative = tObj?.get("native").asStr(),
                    titleRu = ruSyn,
                    synonyms = synonymsList,
                    coverUrl = cover?.get("extraLarge").asStr()
                        ?: cover?.get("large").asStr(),
                    bannerUrl = m["bannerImage"].asStr(),
                    format = m["format"].asStr(),
                    status = m["status"].asStr(),
                    episodes = m["episodes"].asInt(),
                    season = m["season"].asStr(),
                    seasonYear = m["seasonYear"].asInt(),
                    averageScore = m["averageScore"].asInt(),
                    genres = m["genres"].asArr()?.mapNotNull { it.asStr() }.orEmpty(),
                    description = m["description"].asStr()
                        ?.replace("<br>", "\n")?.replace("<i>", "")?.replace("</i>", ""),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun List<ResolvedServer>.distinctByServer(): List<ResolvedServer> =
        distinctBy { "${it.providerId}|${it.serverName}|${it.audioMode}|${it.audioLanguage}|${it.dubStudio.orEmpty()}" }

    private fun mergeEpisode(map: MutableMap<Int, ProviderEpisode>, ep: ProviderEpisode) {
        val key = (ep.episodeNumber * 100).toInt()
        val prev = map[key]
        if (prev == null) {
            map[key] = ep
        } else {
            map[key] = prev.copy(
                title = prev.title ?: ep.title,
                titleEn = prev.titleEn ?: ep.titleEn,
                titleRu = prev.titleRu ?: ep.titleRu,
                animeTitleRu = prev.animeTitleRu ?: ep.animeTitleRu,
                availableModes = (prev.availableModes + ep.availableModes).distinct(),
                dubStudios = (prev.dubStudios + ep.dubStudios).distinct(),
                servers = (prev.servers + ep.servers).distinctByServer(),
            )
        }
    }

    private inline fun <T> safeRun(tag: String, block: () -> T?): T? {
        return try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LocalDiagnostics.record("PROVIDER", "$tag: ${t::class.simpleName}: ${t.message}")
            null
        }
    }
}

/**
 * Pure HLS master playlist parser that normalizes #EXT-X-MEDIA LANGUAGE/NAME metadata
 * and preserves master URL + maxHeight for demuxed audio/video streams.
 */
object HlsPlaylistParser {
    data class ParsedMaster(
        val streams: List<EpisodeStream>,
        val audioLanguages: List<String>,
        val isDemuxedMaster: Boolean,
    )

    private val audioTagRegex = Regex("""#EXT-X-MEDIA:[^\r\n]*TYPE=AUDIO[^\r\n]*""")
    private val langAttrRegex = Regex("""LANGUAGE="([^"]+)"""")
    private val nameAttrRegex = Regex("""NAME="([^"]+)"""")
    private val uriAttrRegex = Regex("""URI="([^"]+)"""")
    private val resAttrRegex = Regex("""RESOLUTION=\d+x(\d+)""")

    fun parse(masterUrl: String, m3u8Text: String, headers: Map<String, String> = emptyMap()): ParsedMaster {
        val audioLines = audioTagRegex.findAll(m3u8Text).map { it.value }.toList()
        val audioLangs = audioLines
            .mapNotNull { line ->
                val rawLang = langAttrRegex.find(line)?.groupValues?.get(1)
                val rawName = nameAttrRegex.find(line)?.groupValues?.get(1)
                AudioLanguageNormalizer.normalize(rawLang)
                    ?: AudioLanguageNormalizer.normalize(rawName)
                    ?: rawLang?.lowercase()
            }
            .distinct()
        val isDemuxed = audioLines.any { uriAttrRegex.containsMatchIn(it) }

        val streams = mutableListOf<EpisodeStream>()
        val baseHttp = runCatching { masterUrl.toHttpUrl() }.getOrNull()
        val lines = m3u8Text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val h = resAttrRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].trim().startsWith("#"))) j++
                if (h != null && j < lines.size) {
                    val qualityLabel = "${h}p"
                    if (isDemuxed) {
                        streams.add(
                            EpisodeStream(
                                url = masterUrl,
                                format = "hls",
                                quality = qualityLabel,
                                height = h,
                                headers = headers,
                                isDemuxedMaster = true,
                                maxHeight = h,
                            ),
                        )
                    } else {
                        val resolved = baseHttp?.resolve(lines[j].trim())?.toString()
                        if (resolved != null) {
                            streams.add(
                                EpisodeStream(
                                    url = resolved,
                                    format = "hls",
                                    quality = qualityLabel,
                                    height = h,
                                    headers = headers,
                                    isDemuxedMaster = false,
                                    maxHeight = h,
                                ),
                            )
                        }
                    }
                }
            }
            i++
        }

        streams.sortByDescending { it.height ?: 0 }
        val deduped = streams.distinctBy { it.quality }.toMutableList()
        deduped.add(
            EpisodeStream(
                url = masterUrl,
                format = "hls",
                quality = "auto",
                height = null,
                headers = headers,
                isDemuxedMaster = isDemuxed,
                maxHeight = null,
            ),
        )
        return ParsedMaster(
            streams = deduped,
            audioLanguages = audioLangs,
            isDemuxedMaster = isDemuxed,
        )
    }
}

internal fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
internal fun JsonElement?.asStr(): String? = (this as? JsonPrimitive)?.contentOrNull
internal fun JsonElement?.asInt(): Int? = (this as? JsonPrimitive)?.intOrNull
internal fun JsonElement?.asLong(): Long? = (this as? JsonPrimitive)?.longOrNull
internal fun JsonElement?.asDouble(): Double? = (this as? JsonPrimitive)?.doubleOrNull
internal fun JsonElement?.extractStrings(): List<String> = when (this) {
    is JsonArray -> mapNotNull { it.asStr() }
    is JsonObject -> values.mapNotNull { it.asStr() }
    else -> emptyList()
}
