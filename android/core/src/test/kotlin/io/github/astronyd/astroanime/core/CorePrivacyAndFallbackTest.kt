package io.github.astronyd.astroanime.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorePrivacyAndFallbackTest {

    @Test
    fun offlineModeBlocksAllOutboundRequests() {
        val gate = PrivacyGate(PrivacyPolicy(offlineMode = true))
        var blocked = false
        try {
            gate.check(NetworkFeature.METADATA, null, "https://graphql.anilist.co")
        } catch (_: PrivacyBlockedException) {
            blocked = true
        }
        assertTrue(blocked)
        assertEquals(1L, gate.blockedRequests())
    }

    @Test
    fun canonicalAudioNormalizerNeverAssumesGenericDubIsEnglish() {
        assertEquals("ja", AudioLanguageNormalizer.normalize("JPN"))
        assertEquals("ja", AudioLanguageNormalizer.normalize("Japanese"))
        assertEquals("ja", AudioLanguageNormalizer.normalize("Original"))
        assertEquals("en", AudioLanguageNormalizer.normalize("ENG"))
        assertEquals("en", AudioLanguageNormalizer.normalize("eng dub"))
        assertEquals("en", AudioLanguageNormalizer.normalize("en-US"))
        assertEquals("ru", AudioLanguageNormalizer.normalize("rus"))
        assertEquals("ru", AudioLanguageNormalizer.normalize("ru dub"))
        // Crucial: bare "dub" without provider context must NOT assume English
        assertNull(AudioLanguageNormalizer.normalize("dub"))
        assertTrue(AudioLanguageNormalizer.matches("jpn", "ja"))
        assertFalse(AudioLanguageNormalizer.matches("ja", "en"))
    }

    @Test
    fun preferenceHierarchyAndStrictLockingWorkAccurately() {
        val base = AppSettings(
            languages = LanguagePreferences(primaryAudio = "ja", primarySubtitle = "en", preferredQuality = "1080p"),
            streaming = StreamingPlaybackPreferences(
                preferredProviderId = "anizone",
                sourceBehavior = SourceBehavior.STRICT_ONLY,
                languageOverrides = mapOf(
                    "ru" to LanguageSourceOverride(
                        preferredProviderId = "animevost",
                        sourceBehavior = SourceBehavior.STRICT_ONLY,
                        preferredSubtitle = "no",
                    ),
                ),
            ),
            perAnimePrefs = mapOf(
                42L to PerAnimePlaybackPrefs(
                    anilistId = 42L,
                    preferredAudioMode = AudioMode.DUB,
                    preferredProviderId = "zoko",
                    preferredQuality = "720p",
                ),
            ),
        )

        // Tier 2: Per-anime override beats global & language override
        val effAnime = PreferenceResolver.resolveEffective(base, anilistId = 42L)
        assertEquals(AudioMode.DUB, effAnime.audioMode)
        assertEquals("en", effAnime.audioLanguage)
        assertEquals("zoko", effAnime.preferredProviderId)
        assertEquals("720p", effAnime.preferredQuality)

        // Tier 1: Explicit user override beats per-anime
        val effExplicit = PreferenceResolver.resolveEffective(base, anilistId = 42L, explicitAudioMode = AudioMode.RU_DUB)
        assertEquals(AudioMode.RU_DUB, effExplicit.audioMode)
        assertEquals("ru", effExplicit.audioLanguage)

        // Tier 3: Unsaved anime asking for RU DUB uses RU language override (animevost STRICT_ONLY)
        val effRu = PreferenceResolver.resolveEffective(base, anilistId = 999L, explicitAudioMode = AudioMode.RU_DUB)
        assertEquals("animevost", effRu.preferredProviderId)
        assertEquals("no", effRu.preferredSubtitle)
        assertTrue(effRu.isStrictProviderLock)

        // Strict locking: returns Unavailable instead of silently falling back to Zoko/AniZone
        val anizoneOnly = ResolvedServer("anizone", "AniZone", "AZ", AudioMode.SUB, "ja", streams = listOf(EpisodeStream("https://e/s.m3u8", "hls", "1080p", 1080)))
        val outcome = PreferenceResolver.selectServerAndStream(listOf(anizoneOnly), effRu)
        assertTrue(outcome is ServerSelectionOutcome.UnavailableFromPreferredSource)
    }

    @Test
    fun streamReloadKeyStaysConstantAcrossEmbeddedAudioToggle() {
        val req1 = PlaybackRequest("anilist:1", "Anime", episodeNumber = 1.0, sourceKind = "anizone", uri = "https://cdn/master.m3u8", audioMode = AudioMode.SUB, preferredAudio = "ja")
        val req2 = req1.copy(audioMode = AudioMode.DUB, preferredAudio = "en")
        assertEquals(req1.streamReloadKey(), req2.streamReloadKey())
        val reqOtherServer = req1.copy(uri = "https://cdn/other.m3u8")
        assertNotEquals(req1.streamReloadKey(), reqOtherServer.streamReloadKey())
    }

    @Test
    fun providerPerfTrackerRanksReliableAndResetsCleanly() {
        ProviderPerfTracker.reset()
        ProviderPerfTracker.recordSuccess("anizone", 1200)
        ProviderPerfTracker.recordSuccess("anizone", 1100)
        ProviderPerfTracker.recordSuccess("zoko", 350)
        ProviderPerfTracker.recordSuccess("zoko", 400)
        ProviderPerfTracker.recordFailure("bad", isTimeout = true)
        val ranked = ProviderPerfTracker.rankedProviderIds(PreferredSourcePolicy.FASTEST, listOf("anizone", "zoko", "bad"))
        assertEquals("zoko", ranked.first())
        ProviderPerfTracker.reset()
        assertTrue(ProviderPerfTracker.snapshots().isEmpty())
    }

    @Test
    fun redactsTokensHeadersAndDiagnostics() {
        val redacted = PrivacyGate.redactUrl("https://jf.local:8096/stream?api_key=secret123&quality=1080")
        assertFalse(redacted.contains("secret123"))
        assertTrue(redacted.contains("REDACTED"))
        assertEquals("<REDACTED>", PrivacyGate.redactHeader("X-Emby-Token", "abc"))
        assertEquals("application/json", PrivacyGate.redactHeader("Accept", "application/json"))

        LocalDiagnostics.clear()
        LocalDiagnostics.record("STREAM", "Failed Bearer superSecretToken99 at https://ex.com?token=mySecret")
        val exported = LocalDiagnostics.exportText()
        assertFalse(exported.contains("superSecretToken99"))
        assertFalse(exported.contains("mySecret"))
        assertTrue(exported.contains("REDACTED"))
        LocalDiagnostics.clear()
    }

    @Test
    fun formatPlaybackTimeFormatsMinutesAndHoursCleanly() {
        assertEquals("00:00", formatPlaybackTime(0L))
        assertEquals("06:35", formatPlaybackTime(395_000L))
        assertEquals("1:06:35", formatPlaybackTime(3_995_000L))
    }

    @Test
    fun settingsBackwardCompatDefaultsCompactTvDensity() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<AppSettings>("""{"autoplayNext":false}""")
        assertEquals(TvDensity.COMPACT, decoded.tvDensity)
        assertFalse(decoded.autoplayNext)
        assertEquals(SourceBehavior.PREFER_WITH_FALLBACK, decoded.streaming.sourceBehavior)
        assertEquals(SkipActionMode.SHOW_BUTTON, decoded.streaming.skipOpeningMode)
    }

    @Test
    fun creatorSignatureAndVersionMatchSpec() {
        assertEquals("Made with ❤️ by Justin", CreatorBranding.FULL_SIGNATURE)
        assertEquals("https://github.com/astronyd", CreatorBranding.GITHUB_URL)
        assertEquals("0.1.4", CreatorBranding.APP_VERSION)
    }

    @Test
    fun defaultDenyCleartextBlocksPublicHttpAndAllowsLocalJellyfin() {
        val gate = PrivacyGate(PrivacyPolicy())
        // Public cleartext HTTP must always be denied
        assertTrue(runCatching { gate.check(NetworkFeature.STREAMING, "animevost", "http://video.animetop.info/1.mp4") }.isFailure)
        assertTrue(runCatching { gate.check(NetworkFeature.STREAMING, null, "http://example.com/ep1.mp4") }.isFailure)
        // Local/LAN Jellyfin & direct local streams are permitted explicitly
        gate.check(NetworkFeature.STREAMING, "jellyfin", "http://192.168.1.50:8096/System/Info")
        gate.check(NetworkFeature.STREAMING, "jellyfin", "http://jellyfin.local:8096/Items")
        gate.check(NetworkFeature.STREAMING, null, "http://localhost:8096/video.mp4")

        assertTrue(PrivacyGate.isAllowedLocalCleartextHost("localhost"))
        assertTrue(PrivacyGate.isAllowedLocalCleartextHost("127.0.0.1"))
        assertTrue(PrivacyGate.isAllowedLocalCleartextHost("192.168.10.20"))
        assertTrue(PrivacyGate.isAllowedLocalCleartextHost("172.16.0.5"))
        assertTrue(PrivacyGate.isAllowedLocalCleartextHost("media.local"))
        assertFalse(PrivacyGate.isAllowedLocalCleartextHost("172.32.0.1"))
        assertFalse(PrivacyGate.isAllowedLocalCleartextHost("192.169.1.1"))
        assertFalse(PrivacyGate.isAllowedLocalCleartextHost("video.animetop.info"))
    }

    @Test
    fun titleMatcherPreventsNarutoShippudenAndSequelContamination() {
        // Naruto (2002, MAL 20) vs Naruto Shippuden (2007, MAL 1735)
        assertEquals(
            0,
            TitleMatcher.scoreCandidate(
                candidateNames = listOf("Наруто Ураганные хроники", "Naruto: Shippuuden"),
                targetTitles = listOf("Naruto"),
                expectedMalId = 20L,
                candidateMalId = 1735L,
                expectedYear = 2002,
                candidateYear = 2007,
            ),
        )
        assertEquals(
            0,
            TitleMatcher.scoreCandidate(
                candidateNames = listOf("Naruto: Shippuuden"),
                targetTitles = listOf("Naruto"),
                expectedMalId = 20L,
                candidateMalId = null,
                expectedYear = 2002,
                candidateYear = 2007,
            ),
        )
        assertTrue(
            TitleMatcher.scoreCandidate(
                candidateNames = listOf("Наруто / Naruto [1-220]"),
                targetTitles = listOf("Naruto"),
                expectedMalId = 20L,
                candidateMalId = 20L,
                expectedYear = 2002,
                candidateYear = 2002,
            ) >= 100,
        )
        // JJK S1 vs S2
        assertEquals(
            0,
            TitleMatcher.scoreCandidate(
                candidateNames = listOf("Jujutsu Kaisen 2nd Season"),
                targetTitles = listOf("Jujutsu Kaisen"),
                expectedYear = 2020,
                candidateYear = 2023,
            ),
        )
        // Specials / OVAs
        assertTrue(TitleMatcher.isNonRegularEpisodeLabel("OVA 1"))
        assertTrue(TitleMatcher.isNonRegularEpisodeLabel("Special Recap"))
        assertFalse(TitleMatcher.isNonRegularEpisodeLabel("Episode 220"))
    }

    @Test
    fun backupPayloadSanitizesCredentialsAndSettings() {
        assertEquals("", AstroBackupPayload.sanitizeSourceRef("zoko", "https://signed.cdn.example/master.m3u8?token=abc"))
        assertEquals("", AstroBackupPayload.sanitizeSourceRef("jellyfin", "http://192.168.1.50:8096/Videos/1/stream?api_key=secret"))
        assertEquals("/storage/emulated/0/Anime/ep1.mkv", AstroBackupPayload.sanitizeSourceRef("local", "/storage/emulated/0/Anime/ep1.mkv"))

        val dirty = AppSettings(
            jellyfinServerUrl = "http://192.168.1.50:8096",
            jellyfinUsername = "justin",
            jellyfinUserId = "uid-123",
            languages = LanguagePreferences(primaryAudio = "ru"),
        )
        val clean = AstroBackupPayload.sanitizeSettingsForExport(dirty)
        assertNull(clean.jellyfinServerUrl)
        assertNull(clean.jellyfinUsername)
        assertNull(clean.jellyfinUserId)
        assertEquals("ru", clean.languages.primaryAudio)
    }
}
