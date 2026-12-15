package io.github.astronyd.astroanime.providers

import io.github.astronyd.astroanime.core.AnimeSummary
import io.github.astronyd.astroanime.core.AppSettings
import io.github.astronyd.astroanime.core.AudioMode
import io.github.astronyd.astroanime.core.EffectivePlaybackPreferences
import io.github.astronyd.astroanime.core.LanguagePreferences
import io.github.astronyd.astroanime.core.PreferredSourcePolicy
import io.github.astronyd.astroanime.core.PrivacyGate
import io.github.astronyd.astroanime.core.PrivacyPolicy
import io.github.astronyd.astroanime.core.ResolutionState
import io.github.astronyd.astroanime.core.ServerSelectionOutcome
import io.github.astronyd.astroanime.core.SkipActionMode
import io.github.astronyd.astroanime.core.SourceBehavior
import io.github.astronyd.astroanime.core.StreamingPlaybackPreferences
import io.github.astronyd.astroanime.database.AstroDao
import io.github.astronyd.astroanime.database.AstroRepository
import io.github.astronyd.astroanime.database.KvSettingEntity
import io.github.astronyd.astroanime.database.LibraryEntity
import io.github.astronyd.astroanime.database.MetadataCacheEntity
import io.github.astronyd.astroanime.database.SearchHistoryEntity
import io.github.astronyd.astroanime.database.WatchHistoryEntity
import io.github.astronyd.astroanime.network.AstroHttpClientFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

class ProvidersRegressionTest {

    @Test
    fun hlsDemuxedAniZoneOutOfOrderAudioIndexesDetectsBothJaAndEn() {
        // Real AniZone afo5al90/1 ordering: es-419 is index 0, en is index 2, ja is index 5
        val masterUrl = "https://cdn.example.invalid/afo5al90/master.m3u8"
        val azM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Spanish - Latin American",DEFAULT=NO,LANGUAGE="es-419",URI="audio/0_es/playlist.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="English",DEFAULT=NO,LANGUAGE="en",URI="audio/2_en/playlist.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",NAME="Japanese",DEFAULT=YES,LANGUAGE="ja",URI="audio/5_ja/playlist.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=3476000,RESOLUTION=1920x1080,AUDIO="g"
            video/1080/playlist.m3u8
        """.trimIndent()

        val parsed = HlsPlaylistParser.parse(masterUrl, azM3u8)
        assertTrue(parsed.isDemuxedMaster)
        assertEquals(listOf("es-419", "en", "ja"), parsed.audioLanguages)
        assertTrue(parsed.streams.all { it.url == masterUrl && it.isDemuxedMaster })
    }

    @Test
    fun hlsDemuxedDubMasterPreservesMasterUrlForAudioTracks() {
        val masterUrl = "https://hls.example.invalid/p/61987/master.m3u8?v=123"
        val demuxedM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Japanese",LANGUAGE="ja",DEFAULT=NO,URI="aud/a0/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="aud/a1/index.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,AUDIO="aud"
            360/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5300000,RESOLUTION=1920x1080,AUDIO="aud"
            1080/index.m3u8
        """.trimIndent()

        val parsed = HlsPlaylistParser.parse(masterUrl, demuxedM3u8)
        assertTrue(parsed.isDemuxedMaster)
        assertEquals(listOf("1080p", "360p", "auto"), parsed.streams.map { it.quality })
        assertTrue(parsed.streams.all { it.url == masterUrl && it.isDemuxedMaster })
    }

    @Test
    fun zokoMismatchedDefaultAudioIsRejectedNeverReversingSubAndDub() = runBlocking {
        // Simulate Zoko /dub returning a stream tagged default_audio="Japanese" without EN demuxed tracks
        val gate = PrivacyGate(PrivacyPolicy())
        val dao = FakeAstroDao()
        val rawJson = """{"src":"https://hls.example.invalid/p/1/master.m3u8","default_audio":"Japanese","subtitles":[]}""".toByteArray()
        val key = "otaku-embed-v1".toByteArray()
        for (i in rawJson.indices) rawJson[i] = (rawJson[i].toInt() xor key[i % key.size].toInt()).toByte()
        val blob = Base64.getEncoder().encodeToString(rawJson)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = when {
                    url.contains("zokoanime.video") -> """<html>window.__P="$blob";</html>"""
                    url.contains("master.m3u8") -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=1280x720\n720/index.m3u8"
                    else -> ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (body.isNotEmpty()) 200 else 404)
                    .message("OK")
                    .body(body.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()

        val hub = AstroProviderHub(client, gate, dao)
        val srv = hub.resolveEpisodeStream(null, 52991L, listOf("Frieren"), 1.0, AudioMode.DUB, strictProviderId = "zoko")
        // Must reject instead of playing Japanese audio under ENG DUB!
        assertEquals(null, srv)
    }

    @Test
    fun strictSourceLockMakesZeroCallsToUnrelatedProvidersAndRespectsCacheIsolation() = runBlocking {
        val gate = PrivacyGate(PrivacyPolicy())
        val dao = FakeAstroDao()
        val visitedHosts = CopyOnWriteArrayList<String>()

        val alSearch = """[{"id":777,"year":2023,"name":{"main":"Провожающая в последний путь Фрирен","english":"Frieren: Beyond Journey's End"}}]"""
        val alRelease = """{"id":777,"name":{"main":"Фрирен"},"episodes":[{"ordinal":1,"name":"Конец пути","name_english":"The Journey's End","hls_1080":"https://al.example.invalid/ep1_1080.m3u8"}]}"""

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                visitedHosts.add(chain.request().url.host)
                val (code, body) = when {
                    url.contains("aniliberty.top/api/v1/app/search") -> 200 to alSearch
                    url.contains("aniliberty.top/api/v1/anime/releases/777") -> 200 to alRelease
                    else -> 404 to ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val hub = AstroProviderHub(client, gate, dao)
        val frieren = AnimeSummary(id = 154587L, malId = 52991L, titleRomaji = "Sousou no Frieren", titleEnglish = "Frieren: Beyond Journey's End", seasonYear = 2023)

        val ruStrictPrefs = EffectivePlaybackPreferences(
            audioMode = AudioMode.RU_DUB,
            audioLanguage = "ru",
            preferredProviderId = "aniliberty",
            sourceBehavior = SourceBehavior.STRICT_ONLY,
            isStrictProviderLock = true,
            preferredQuality = "1080p",
            preferredSubtitle = "no",
            preferredDubStudio = null,
            skipOpeningMode = SkipActionMode.SHOW_BUTTON,
            skipEndingMode = SkipActionMode.SHOW_BUTTON,
            skipAutoCountdownSeconds = 3,
        )
        val okRes = hub.resolveEpisodeForPlayback(frieren.id, frieren.malId, listOf("Frieren: Beyond Journey's End"), 1.0, 2023, ruStrictPrefs, PreferredSourcePolicy.SPECIFIC)
        assertTrue(okRes is PlayResolveResult.Success)
        assertTrue(visitedHosts.any { it == "aniliberty.top" })
        assertFalse(visitedHosts.any { it.contains("zoko") || it.contains("anizone") || it.contains("animevost") })

        // Now ask for ENG DUB on locked AniLiberty (only has RU DUB) -> MUST fail cleanly with LanguageUnavailableFromPreferredSource!
        val engLocked = ruStrictPrefs.copy(audioMode = AudioMode.DUB, audioLanguage = "en")
        val failRes = hub.resolveEpisodeForPlayback(frieren.id, frieren.malId, listOf("Frieren: Beyond Journey's End"), 1.0, 2023, engLocked, PreferredSourcePolicy.SPECIFIC)
        assertTrue(failRes is PlayResolveResult.Failure)
        assertTrue((failRes as PlayResolveResult.Failure).outcome is ServerSelectionOutcome.LanguageUnavailableFromPreferredSource)
    }

    @Test
    fun animeVostResolvesRuDubAndFiltersBrokenHdUrls() = runBlocking {
        val gate = PrivacyGate(PrivacyPolicy())
        val dao = FakeAstroDao()
        val avSearch = """{"state":{"status":"ok"},"data":[{"id":7,"title":"Наруто / Naruto [1-220]","year":"2002"}]}"""
        val avPlaylist = """[{"name":"1 серия","hd":"http://video.animetop.info/720/1.mp4","std":"http://video.animetop.info/1.mp4"}]"""

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val (code, body) = when {
                    url.contains("api.animevost.org/v1/search") -> 200 to avSearch
                    url.contains("api.animevost.org/v1/playlist") -> 200 to avPlaylist
                    req.method == "HEAD" && url == "https://video.animetop.info/720/1.mp4" -> 404 to ""
                    req.method == "HEAD" && url == "https://video.animetop.info/1.mp4" -> 200 to ""
                    else -> 404 to ""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val hub = AstroProviderHub(client, gate, dao)
        val naruto = AnimeSummary(id = 20L, malId = 20L, titleRomaji = "Naruto", titleEnglish = "Naruto", seasonYear = 2002)
        val prefs = EffectivePlaybackPreferences(
            audioMode = AudioMode.RU_DUB,
            audioLanguage = "ru",
            preferredProviderId = "animevost",
            sourceBehavior = SourceBehavior.STRICT_ONLY,
            isStrictProviderLock = true,
            preferredQuality = "720p",
            preferredSubtitle = "no",
            preferredDubStudio = "AnimeVost",
            skipOpeningMode = SkipActionMode.SHOW_BUTTON,
            skipEndingMode = SkipActionMode.SHOW_BUTTON,
            skipAutoCountdownSeconds = 3,
        )
        val res = hub.resolveEpisodeForPlayback(naruto.id, naruto.malId, listOf("Naruto"), 1.0, 2002, prefs, PreferredSourcePolicy.SPECIFIC)
        assertTrue(res is PlayResolveResult.Success)
        val suc = res as PlayResolveResult.Success
        assertEquals("animevost", suc.server.providerId)
        // Broken 720p HEAD=404 was pruned, returning reachable HTTPS-upgraded 480p STD MP4 cleanly!
        assertEquals("https://video.animetop.info/1.mp4", suc.stream.url)
        assertEquals("480p", suc.stream.quality)
    }

    @Test
    fun safeJsonHandlesAniZoneTitleListAsJsonObjectAndQuickPlayAdvancesWhenCompleted() {
        val objJson = Json.parseToJsonElement(
            """{"slug":"tcqul04r","main_title":"Jujutsu Kaisen","title_list":{"English":"JUJUTSU KAISEN","Japanese":"呪術廻戦"}}""",
        ).asObj()!!
        assertEquals(listOf("JUJUTSU KAISEN", "呪術廻戦"), objJson["title_list"].extractStrings())

        val ep1 = io.github.astronyd.astroanime.core.ProviderEpisode("anizone", "s", 1.0, availableModes = listOf(AudioMode.SUB), servers = emptyList())
        val ep2 = ep1.copy(episodeNumber = 2.0)
        val histCompleted = WatchHistoryEntity("anilist:10", 1.0, "Show", sourceKind = "anizone", sourceRef = "u", positionSeconds = 1380.0, durationSeconds = 1440.0, audioLanguage = "en")
        val target = PlaybackCoordinator.pickQuickPlayTarget(10L, listOf(ep1, ep2), listOf(histCompleted), AudioMode.SUB)
        assertEquals(2.0, target?.first?.episodeNumber ?: 0.0, 0.01)

        val resumed = PlaybackCoordinator.resumeHistoryRequest(histCompleted, AppSettings(languages = LanguagePreferences(primaryAudio = "ja"), streaming = StreamingPlaybackPreferences()))
        assertEquals(AudioMode.DUB, resumed.audioMode)
        assertEquals("en", resumed.preferredAudio)
    }

    @Test
    fun slowProviderDoesNotBlockFastProviderResolution() = runBlocking {
        val gate = PrivacyGate(PrivacyPolicy())
        val dao = FakeAstroDao()
        val jjkAzHtml = """<html><script>items: JSON.parse('[{"slug":"tcqul04r","main_title":"Jujutsu Kaisen","episode_count":24,"title_list":{"English":"JUJUTSU KAISEN"}}]')</script></html>"""
        val epHtml = """<html><script>vidstackPlayer(JSON.parse('{"src":"https://cdn.example.invalid/jjk/master.m3u8","subtitles":[]}'))</script></html>"""
        val azMaster = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"g\",LANGUAGE=\"ja\",URI=\"a0.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=1920x1080,AUDIO=\"g\"\nv1080.m3u8"

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("zokoanime.video")) Thread.sleep(6_000L) // Slow provider
                val (code, body) = when {
                    url.contains("anizone.to/anime?search=") -> 200 to jjkAzHtml
                    url.contains("anizone.to/anime/tcqul04r/1") -> 200 to epHtml
                    url.contains("cdn.example.invalid/jjk/master.m3u8") -> 200 to azMaster
                    else -> 404 to ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()

        val hub = AstroProviderHub(client, gate, dao)
        val jjk = AnimeSummary(id = 113415L, malId = 40748L, titleRomaji = "Jujutsu Kaisen", episodes = 24, seasonYear = 2020)
        val t0 = System.currentTimeMillis()
        val state = hub.resolveEpisodesState(jjk)
        val dt = System.currentTimeMillis() - t0
        assertTrue(state is ResolutionState.Ready)
        assertTrue("Expected < 9500ms despite slow provider, got ${dt}ms", dt < 9_500L)
        assertEquals(24, (state as ResolutionState.Ready).data.size)
    }

    @Test
    fun narutoDoesNotContaminateWithShippudenOrExceed220Episodes() = runBlocking {
        val gate = PrivacyGate(PrivacyPolicy())
        val dao = FakeAstroDao()
        val alSearch = """[
            {"id":413,"year":2007,"mal":{"id":1735},"name":{"main":"Наруто: Ураганные хроники","english":"Naruto: Shippuuden"}},
            {"id":107,"year":2002,"mal":{"id":20},"name":{"main":"Наруто","english":"Naruto"}}
        ]"""
        val ogEps = (1..220).joinToString(",") {
            """{"ordinal":$it,"name":"Серия $it","name_english":"Episode $it","hls_720":"https://al.example.invalid/og/$it.m3u8"}"""
        }
        val shippudenEps = (370..500).joinToString(",") {
            """{"ordinal":$it,"name":"Серия $it","name_english":"Shippuden $it","hls_720":"https://al.example.invalid/sh/$it.m3u8"}"""
        }
        val azHtml = """<html><script>items: JSON.parse('[{"slug":"naruto-og","main_title":"Naruto","episode_count":220,"title_list":{"English":"Naruto"}}]')</script></html>"""
        val avSearch = """{"state":{"status":"ok"},"data":[{"id":7,"title":"Наруто / Naruto [1-220]","year":"2002"}]}"""
        val avPlaylist = "[" + (1..220).joinToString(",") {
            """{"name":"$it серия","hd":"http://video.animetop.info/720/$it.mp4","std":"http://video.animetop.info/$it.mp4"}"""
        } + """,{"name":"OVA 1 Special","std":"http://video.animetop.info/ova1.mp4"}]"""

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (code, body) = when {
                    url.contains("anizone.to/anime?search=") -> 200 to azHtml
                    url.contains("aniliberty.top/api/v1/app/search") -> 200 to alSearch
                    url.contains("aniliberty.top/api/v1/anime/releases/107") -> 200 to """{"id":107,"episodes":[$ogEps]}"""
                    url.contains("aniliberty.top/api/v1/anime/releases/413") -> 200 to """{"id":413,"episodes":[$shippudenEps]}"""
                    url.contains("api.animevost.org/v1/search") -> 200 to avSearch
                    url.contains("api.animevost.org/v1/playlist") -> 200 to avPlaylist
                    else -> 404 to ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val hub = AstroProviderHub(client, gate, dao)
        val naruto = AnimeSummary(
            id = 20L,
            malId = 20L,
            titleRomaji = "Naruto",
            titleEnglish = "Naruto",
            episodes = 220,
            seasonYear = 2002,
        )
        val state = hub.resolveEpisodesState(naruto)
        assertTrue(state is ResolutionState.Ready)
        val resolved = (state as ResolutionState.Ready).data
        assertEquals(220, resolved.size)
        assertTrue(resolved.all { it.episodeNumber in 1.0..220.0 })
    }

    @Test
    fun privacyNetworkInterceptorStripsCrossHostCredentialsAndBlocksPublicRedirect() {
        val gate = PrivacyGate(PrivacyPolicy())
        val client = AstroHttpClientFactory.create(gate)
        val targetHeaders = CopyOnWriteArrayList<String>()

        java.net.ServerSocket(0).use { redirectServer ->
            java.net.ServerSocket(0).use { targetServer ->
                val redirectPort = redirectServer.localPort
                val targetPort = targetServer.localPort

                val t1 = Thread {
                    repeat(2) {
                        runCatching {
                            redirectServer.accept().use { sock ->
                                val reqLines = sock.getInputStream().bufferedReader().readLine() ?: ""
                                val location = if (reqLines.contains("/to-public")) {
                                    "http://public.example.invalid/leak"
                                } else {
                                    "http://127.0.0.1:$targetPort/final"
                                }
                                val resp = "HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\n\r\n"
                                sock.getOutputStream().write(resp.toByteArray())
                            }
                        }
                    }
                }
                val t2 = Thread {
                    runCatching {
                        targetServer.accept().use { sock ->
                            val reader = sock.getInputStream().bufferedReader()
                            var line: String?
                            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                                targetHeaders.add(line!!)
                            }
                            val resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
                            sock.getOutputStream().write(resp.toByteArray())
                        }
                    }
                }
                t1.start()
                t2.start()

                // 1) Local localhost -> 127.0.0.1 redirect MUST strip Authorization & X-Emby-Token cross-host
                val crossHostReq = okhttp3.Request.Builder()
                    .url("http://localhost:$redirectPort/to-local-other-host")
                    .header("X-Feature", "jellyfin")
                    .header("Authorization", "Bearer super-secret")
                    .header("X-Emby-Token", "emby-secret")
                    .build()
                client.newCall(crossHostReq).execute().use { res ->
                    assertEquals(200, res.code)
                }
                assertFalse(targetHeaders.any { it.contains("super-secret") || it.contains("emby-secret") })

                // 2) Redirect to public HTTP URL MUST be blocked by PrivacyGate
                val publicRedirectReq = okhttp3.Request.Builder()
                    .url("http://localhost:$redirectPort/to-public")
                    .header("X-Feature", "jellyfin")
                    .build()
                val blocked = runCatching { client.newCall(publicRedirectReq).execute().close() }.isFailure
                assertTrue(blocked)

                t1.join(2000)
                t2.join(2000)
            }
        }
    }

    @Test
    fun backupExportImportPreservesUserDataExcludesSecretsAndRejectsInvalidPayloads() = runBlocking {
        val dao1 = FakeAstroDao()
        dao1.upsertLibrary(
            LibraryEntity(
                mediaKey = "anilist:20",
                anilistId = 20L,
                malId = 20L,
                title = "Naruto",
                status = "WATCHING",
                favorite = true,
                progressEpisodes = 42,
                totalEpisodes = 220,
            ),
        )
        dao1.upsertHistory(
            WatchHistoryEntity(
                mediaKey = "anilist:20",
                episodeNumber = 42.0,
                title = "Naruto",
                sourceKind = "animevost",
                sourceRef = "https://video.animetop.info/42.mp4?token=secret",
                positionSeconds = 321.5,
                durationSeconds = 1440.0,
                audioLanguage = "ru",
                subtitleLanguage = "no",
            ),
        )
        dao1.putRawSetting(
            KvSettingEntity(
                "app_settings",
                Json { encodeDefaults = true }.encodeToString(
                    AppSettings.serializer(),
                    AppSettings(
                        jellyfinServerUrl = "http://192.168.1.50:8096",
                        jellyfinUsername = "justin",
                        jellyfinUserId = "secret-uid",
                        languages = LanguagePreferences(uiLanguage = "ru", primaryAudio = "ru"),
                        streaming = StreamingPlaybackPreferences(preferredProviderId = "animevost", sourceBehavior = SourceBehavior.STRICT_ONLY),
                    ),
                ),
            ),
        )

        val exported = AstroRepository.exportBackupJsonFromDao(dao1, "0.1.4")
        assertFalse(exported.contains("secret-uid"))
        assertFalse(exported.contains("justin"))
        assertFalse(exported.contains("token=secret"))

        val dao2 = FakeAstroDao()
        val res = AstroRepository.importBackupJsonIntoDao(dao2, exported)
        assertEquals(1, res.libraryRestored)
        assertEquals(1, res.historyRestored)
        assertTrue(res.settingsRestored)
        assertEquals(1, dao2.listLibrary().size)
        assertTrue(dao2.listLibrary().first().favorite)
        assertEquals(42, dao2.listLibrary().first().progressEpisodes)
        assertEquals(1, dao2.listHistory(10).size)
        assertEquals(321.5, dao2.listHistory(10).first().positionSeconds, 0.01)

        // Unsupported schemaVersion & malformed JSON fail without corrupting existing DAO data
        assertTrue(runCatching { AstroRepository.importBackupJsonIntoDao(dao2, """{"schemaVersion":99,"library":[],"watchHistory":[]}""") }.isFailure)
        assertTrue(runCatching { AstroRepository.importBackupJsonIntoDao(dao2, """{not-valid-json""") }.isFailure)
        assertEquals(1, dao2.listLibrary().size)
    }

    private class FakeAstroDao : AstroDao {
        private val cache = mutableMapOf<String, MetadataCacheEntity>()
        private val libs = linkedMapOf<String, LibraryEntity>()
        private val hist = linkedMapOf<String, WatchHistoryEntity>()
        private var rawSettingsJson: String? = null
        override fun observeLibrary(): Flow<List<LibraryEntity>> = emptyFlow()
        override suspend fun listLibrary(): List<LibraryEntity> = libs.values.toList()
        override fun observeFavorites(): Flow<List<LibraryEntity>> = emptyFlow()
        override suspend fun getLibraryByStatus(status: String): List<LibraryEntity> = libs.values.filter { it.status == status }
        override suspend fun upsertLibrary(entry: LibraryEntity) { libs[entry.mediaKey] = entry }
        override suspend fun deleteLibrary(mediaKey: String) { libs.remove(mediaKey) }
        override fun observeHistory(limit: Int): Flow<List<WatchHistoryEntity>> = emptyFlow()
        override suspend fun listHistory(limit: Int): List<WatchHistoryEntity> = hist.values.take(limit)
        override suspend fun getProgress(mediaKey: String, ep: Double): WatchHistoryEntity? = hist["$mediaKey|$ep"]
        override suspend fun upsertHistory(entry: WatchHistoryEntity) { hist["${entry.mediaKey}|${entry.episodeNumber}"] = entry }
        override suspend fun clearHistory() { hist.clear() }
        override suspend fun getCache(key: String): MetadataCacheEntity? = cache[key]
        override suspend fun putCache(entry: MetadataCacheEntity) { cache[entry.cacheKey] = entry }
        override suspend fun clearCache() { cache.clear() }
        override suspend fun recordSearch(entry: SearchHistoryEntity) {}
        override suspend fun listSearchHistory(): List<String> = emptyList()
        override suspend fun clearSearchHistory() {}
        override suspend fun getRawSettings(): String? = rawSettingsJson
        override suspend fun putRawSetting(entry: KvSettingEntity) { rawSettingsJson = entry.valueJson }
        override suspend fun wipeLibrary() { libs.clear() }
        override suspend fun wipeSettings() { rawSettingsJson = null }
    }
}
