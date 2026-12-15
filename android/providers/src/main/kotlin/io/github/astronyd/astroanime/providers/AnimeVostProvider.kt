package io.github.astronyd.astroanime.providers

import io.github.astronyd.astroanime.core.AudioMode
import io.github.astronyd.astroanime.core.EpisodeStream
import io.github.astronyd.astroanime.core.LocalDiagnostics
import io.github.astronyd.astroanime.core.NetworkFeature
import io.github.astronyd.astroanime.core.ProviderEpisode
import io.github.astronyd.astroanime.core.ProviderPerfTracker
import io.github.astronyd.astroanime.core.ResolvedServer
import io.github.astronyd.astroanime.core.TitleMatcher
import io.github.astronyd.astroanime.network.PrivacyTag
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * AnimeVost API v1 integration (Russian Dubbed anime with direct MP4 streams).
 * Zero Cloudflare, ~400-700ms latency, verifies HD/STD availability before queuing dead URLs.
 */
internal object AnimeVostClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val bracketRegex = Regex("""\[[^\]]*]""")
    private val epNumRegex = Regex("""(\d+)""")

    fun resolveSeries(
        http: OkHttpClient,
        titles: List<String>,
        seasonYear: Int?,
        normalizeTitle: (String) -> String,
    ): List<ProviderEpisode> {
        val t0 = System.currentTimeMillis()
        var bestSeriesId: Int? = null
        var bestRuTitle: String? = null
        var bestScore = 0
        val targets = titles.map { normalizeTitle(it) }.filter { it.length >= 2 }

        for (q in titles.filter { it.isNotBlank() }.take(3)) {
            val req = Request.Builder()
                .url("https://api.animevost.org/v1/search")
                .post(FormBody.Builder().add("name", q.trim()).build())
                .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "animevost"))
                .build()
            val body = runCatching {
                http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
            }.getOrNull() ?: continue

            val dataArr = runCatching { json.parseToJsonElement(body).asObj()?.get("data").asArr() }.getOrNull()
                ?: continue
            for (el in dataArr) {
                val obj = el.asObj() ?: continue
                val sid = obj["id"].asInt() ?: continue
                val fullTitle = obj["title"].asStr() ?: continue
                val year = obj["year"].asStr()?.toIntOrNull()
                val cleaned = bracketRegex.replace(fullTitle, "").trim()
                val parts = cleaned.split("/").map { it.trim() }.filter { it.isNotEmpty() }
                val score = TitleMatcher.scoreCandidate(
                    candidateNames = parts.ifEmpty { listOf(cleaned) },
                    targetTitles = titles,
                    expectedYear = seasonYear,
                    candidateYear = year,
                )
                if (score >= 60 && score > bestScore) {
                    bestScore = score
                    bestSeriesId = sid
                    bestRuTitle = parts.firstOrNull() ?: cleaned
                }
            }
            if (bestSeriesId != null) break
        }

        val sid = bestSeriesId ?: run {
            ProviderPerfTracker.recordFailure("animevost", false)
            return emptyList()
        }

        val plReq = Request.Builder()
            .url("https://api.animevost.org/v1/playlist")
            .post(FormBody.Builder().add("id", sid.toString()).build())
            .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "animevost"))
            .build()
        val plBody = runCatching {
            http.newCall(plReq).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull() ?: run {
            ProviderPerfTracker.recordFailure("animevost", true)
            return emptyList()
        }

        val arr = runCatching { json.parseToJsonElement(plBody).asArr() }.getOrNull()
        if (arr == null || arr.isEmpty()) {
            ProviderPerfTracker.recordFailure("animevost", false)
            return emptyList()
        }

        val eps = arr.mapIndexedNotNull { idx, el ->
            val o = el.asObj() ?: return@mapIndexedNotNull null
            val name = o["name"].asStr().orEmpty().trim()
            if (isNonRegularSpecial(name)) return@mapIndexedNotNull null
            val num = epNumRegex.find(name)?.groupValues?.get(1)?.toDoubleOrNull() ?: (idx + 1).toDouble()
            val hdUrl = upgradeAnimeVostUrl(o["hd"].asStr())
            val stdUrl = upgradeAnimeVostUrl(o["std"].asStr())
            val rawStreams = buildList {
                if (hdUrl != null) add(EpisodeStream(hdUrl, "mp4", "720p", 720, maxHeight = 720))
                if (stdUrl != null) add(EpisodeStream(stdUrl, "mp4", "480p", 480, maxHeight = 480))
            }
            if (rawStreams.isEmpty()) return@mapIndexedNotNull null
            val server = ResolvedServer(
                providerId = "animevost",
                providerName = "AnimeVost",
                serverName = "AnimeVost MP4 (RU DUB)",
                audioMode = AudioMode.RU_DUB,
                audioLanguage = "ru",
                dubStudio = "AnimeVost",
                streams = rawStreams,
                downloadable = true,
                streamFormat = "MP4 Direct",
                availableLanguages = listOf("ru"),
                availableQualities = rawStreams.map { it.quality },
            )
            ProviderEpisode(
                providerId = "animevost",
                releaseId = sid.toString(),
                episodeNumber = num,
                titleRu = name.ifBlank { null },
                animeTitleRu = bestRuTitle,
                availableModes = listOf(AudioMode.RU_DUB),
                dubStudios = listOf("AnimeVost"),
                servers = listOf(server),
            )
        }.distinctBy { (it.episodeNumber * 100).toInt() }
        if (eps.isNotEmpty()) {
            ProviderPerfTracker.recordSuccess("animevost", System.currentTimeMillis() - t0)
        } else {
            ProviderPerfTracker.recordFailure("animevost", false)
        }
        return eps
    }

    internal fun isNonRegularSpecial(name: String): Boolean = TitleMatcher.isNonRegularEpisodeLabel(name)

    internal fun upgradeAnimeVostUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
        return if (trimmed.startsWith("http://", ignoreCase = true) && trimmed.contains("animetop.info", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
    }

    /** Verify MP4 URLs on demand (some older AnimeVost 720p links 404 while 480p works cleanly). */
    fun verifyReachableStreams(http: OkHttpClient, srv: ResolvedServer): ResolvedServer {
        if (srv.providerId != "animevost" || srv.streams.size <= 1) return srv
        val verified = srv.streams.filter { st ->
            runCatching {
                val headReq = Request.Builder()
                    .url(st.url)
                    .head()
                    .tag(PrivacyTag::class.java, PrivacyTag(NetworkFeature.STREAMING, "animevost"))
                    .build()
                http.newCall(headReq).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        if (verified.isEmpty()) {
            LocalDiagnostics.record("ANIMEVOST", "No reachable MP4 stream after HEAD check on ${srv.serverName}")
        }
        return if (verified.isNotEmpty()) srv.copy(streams = verified, availableQualities = verified.map { it.quality }) else srv
    }
}
