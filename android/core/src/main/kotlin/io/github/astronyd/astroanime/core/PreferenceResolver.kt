package io.github.astronyd.astroanime.core

/**
 * Canonical audio language normalizer separating UI labels from actual stream/track ISO codes.
 * Never infers English from generic "dub" without provider-specific confirmation.
 */
object AudioLanguageNormalizer {
    fun normalize(raw: String?): String? {
        val clean = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val base = clean.substringBefore('-').substringBefore('_').trim()
        return when {
            clean in setOf("ja", "jp", "jpn", "japanese", "original", "sub", "ja-jp") || base in setOf("ja", "jp", "jpn") -> "ja"
            clean in setOf("en", "eng", "english", "eng dub", "english dub", "en-us", "en-gb") || base in setOf("en", "eng") -> "en"
            clean in setOf("ru", "rus", "russian", "ru dub", "russian dub", "ru-ru") || base in setOf("ru", "rus") -> "ru"
            clean == "dub" -> null // Generic "dub" alone is ambiguous without provider context
            base == "de" || base == "ger" || base == "deu" -> "de"
            base == "fr" || base == "fra" || base == "fre" -> "fr"
            base == "es" || base == "spa" -> if (clean == "es-419") "es-419" else "es"
            base == "pt" || base == "por" -> if (clean == "pt-br") "pt-br" else "pt"
            base == "it" || base == "ita" -> "it"
            base == "pl" || base == "pol" -> "pl"
            base == "hi" || base == "hin" -> "hi"
            base == "ta" || base == "tam" -> "ta"
            base == "te" || base == "tel" -> "te"
            base == "th" || base == "tha" -> "th"
            else -> clean
        }
    }

    fun canonicalForMode(mode: AudioMode): String = when (mode) {
        AudioMode.SUB -> "ja"
        AudioMode.DUB -> "en"
        AudioMode.RU_DUB -> "ru"
    }

    fun modeForCanonical(lang: String?): AudioMode = when (normalize(lang)) {
        "ru" -> AudioMode.RU_DUB
        "en" -> AudioMode.DUB
        else -> AudioMode.SUB
    }

    fun matches(candidateLang: String?, desiredCanonicalLang: String?): Boolean {
        val c = normalize(candidateLang) ?: return false
        val d = normalize(desiredCanonicalLang) ?: return false
        return c == d
    }
}

data class EffectivePlaybackPreferences(
    val audioMode: AudioMode,
    val audioLanguage: String,
    val preferredProviderId: String?,
    val sourceBehavior: SourceBehavior,
    val isStrictProviderLock: Boolean,
    val preferredQuality: String,
    val preferredSubtitle: String,
    val preferredDubStudio: String?,
    val skipOpeningMode: SkipActionMode,
    val skipEndingMode: SkipActionMode,
    val skipAutoCountdownSeconds: Int,
)

sealed class ServerSelectionOutcome {
    data class Selected(val server: ResolvedServer, val stream: EpisodeStream) : ServerSelectionOutcome()
    data class UnavailableFromPreferredSource(val providerId: String, val mode: AudioMode) : ServerSelectionOutcome()
    data class LanguageUnavailableFromPreferredSource(val providerId: String, val mode: AudioMode) : ServerSelectionOutcome()
    data class NoCompatibleSource(val mode: AudioMode) : ServerSelectionOutcome()
}

/**
 * Resolves the strict 5-tier preference hierarchy:
 * 1. Explicit current playback selection
 * 2. Saved per-anime override
 * 3. Language-specific preference
 * 4. Global preference
 * 5. Compatible automatic selection (only when not STRICT_ONLY)
 */
object PreferenceResolver {
    fun resolveEffective(
        settings: AppSettings,
        anilistId: Long? = null,
        explicitAudioMode: AudioMode? = null,
        explicitProviderId: String? = null,
        explicitQuality: String? = null,
        explicitSubtitle: String? = null,
        explicitStudio: String? = null,
    ): EffectivePlaybackPreferences {
        val streaming = settings.streaming
        val animePref = if (streaming.rememberPerAnime && anilistId != null) {
            settings.perAnimePrefs[anilistId]
        } else {
            null
        }

        val globalAudioMode = AudioLanguageNormalizer.modeForCanonical(settings.languages.primaryAudio)
        val audioMode = explicitAudioMode ?: animePref?.preferredAudioMode ?: globalAudioMode
        val audioLang = AudioLanguageNormalizer.canonicalForMode(audioMode)
        val langOverride = streaming.languageOverrides[audioLang]

        val rawProvider = explicitProviderId
            ?: animePref?.preferredProviderId
            ?: langOverride?.preferredProviderId
            ?: streaming.preferredProviderId

        val providerId = rawProvider?.takeIf { it.isNotBlank() && it != "auto" }

        val effectiveBehavior = when {
            explicitProviderId != null && providerId != null -> SourceBehavior.PREFER_WITH_FALLBACK
            animePref?.preferredProviderId != null -> langOverride?.sourceBehavior ?: streaming.sourceBehavior
            langOverride?.preferredProviderId != null -> langOverride.sourceBehavior
            else -> streaming.sourceBehavior
        }

        val strictLock = (effectiveBehavior == SourceBehavior.STRICT_ONLY) && providerId != null
        val quality = explicitQuality
            ?: animePref?.preferredQuality
            ?: settings.languages.preferredQuality
        val subtitle = explicitSubtitle
            ?: animePref?.preferredSubtitle
            ?: langOverride?.preferredSubtitle
            ?: settings.languages.primarySubtitle
        val studio = explicitStudio
            ?: animePref?.preferredDubStudio
            ?: langOverride?.preferredDubStudio
            ?: streaming.preferredDubStudio
        val skipOp = animePref?.skipOpeningMode ?: streaming.skipOpeningMode
        val skipEd = animePref?.skipEndingMode ?: streaming.skipEndingMode

        return EffectivePlaybackPreferences(
            audioMode = audioMode,
            audioLanguage = audioLang,
            preferredProviderId = providerId,
            sourceBehavior = effectiveBehavior,
            isStrictProviderLock = strictLock,
            preferredQuality = quality,
            preferredSubtitle = subtitle,
            preferredDubStudio = studio,
            skipOpeningMode = skipOp,
            skipEndingMode = skipEd,
            skipAutoCountdownSeconds = streaming.skipAutoCountdownSeconds.coerceIn(1, 10),
        )
    }

    /**
     * Selects a server strictly honoring requested AudioMode/language and strictSourceLock.
     * NEVER silently substitutes SUB <-> ENG DUB <-> RU DUB, and NEVER escapes STRICT_ONLY provider lock.
     */
    fun selectServerAndStream(
        servers: List<ResolvedServer>,
        prefs: EffectivePlaybackPreferences,
        rankingOrder: List<String> = emptyList(),
        failedServerKeys: Set<String> = emptySet(),
    ): ServerSelectionOutcome {
        val targetLang = prefs.audioLanguage
        val nonFailed = servers.filter { srv ->
            srv.streams.isNotEmpty() && !failedServerKeys.contains("${srv.providerId}:${srv.serverName}")
        }

        if (prefs.isStrictProviderLock && prefs.preferredProviderId != null) {
            val lockedId = prefs.preferredProviderId
            val providerServers = nonFailed.filter { it.providerId.equals(lockedId, ignoreCase = true) }
            if (providerServers.isEmpty()) {
                val ruOnlyProvider = lockedId.equals("aniliberty", ignoreCase = true) ||
                    lockedId.equals("animevost", ignoreCase = true)
                return if (ruOnlyProvider && prefs.audioMode != AudioMode.RU_DUB) {
                    ServerSelectionOutcome.LanguageUnavailableFromPreferredSource(lockedId, prefs.audioMode)
                } else {
                    ServerSelectionOutcome.UnavailableFromPreferredSource(lockedId, prefs.audioMode)
                }
            }
            val langMatching = providerServers.filter { srv ->
                srv.audioMode == prefs.audioMode &&
                    AudioLanguageNormalizer.matches(srv.audioLanguage, targetLang)
            }
            if (langMatching.isEmpty()) {
                return ServerSelectionOutcome.LanguageUnavailableFromPreferredSource(lockedId, prefs.audioMode)
            }
            val chosen = pickByStudio(langMatching, prefs.preferredDubStudio)
            val stream = ServerFallbackSelector.selectQuality(chosen.streams, prefs.preferredQuality)
                ?: return ServerSelectionOutcome.UnavailableFromPreferredSource(lockedId, prefs.audioMode)
            return ServerSelectionOutcome.Selected(chosen, stream)
        }

        val matching = nonFailed.filter { srv ->
            srv.audioMode == prefs.audioMode &&
                AudioLanguageNormalizer.matches(srv.audioLanguage, targetLang)
        }
        if (matching.isEmpty()) {
            return ServerSelectionOutcome.NoCompatibleSource(prefs.audioMode)
        }

        // 1. Honor preferred provider first when set
        if (prefs.preferredProviderId != null) {
            val prefMatches = matching.filter { it.providerId.equals(prefs.preferredProviderId, ignoreCase = true) }
            if (prefMatches.isNotEmpty()) {
                val chosen = pickByStudio(prefMatches, prefs.preferredDubStudio)
                val stream = ServerFallbackSelector.selectQuality(chosen.streams, prefs.preferredQuality)
                if (stream != null) return ServerSelectionOutcome.Selected(chosen, stream)
            }
        }

        // 2. Otherwise rank by local reliability/speed order when available
        val ordered = if (rankingOrder.isNotEmpty()) {
            matching.sortedBy { srv ->
                val idx = rankingOrder.indexOf(srv.providerId)
                if (idx >= 0) idx else Int.MAX_VALUE
            }
        } else {
            matching
        }

        val chosen = pickByStudio(ordered, prefs.preferredDubStudio)
        val stream = ServerFallbackSelector.selectQuality(chosen.streams, prefs.preferredQuality)
            ?: return ServerSelectionOutcome.NoCompatibleSource(prefs.audioMode)
        return ServerSelectionOutcome.Selected(chosen, stream)
    }

    private fun pickByStudio(servers: List<ResolvedServer>, studio: String?): ResolvedServer {
        if (!studio.isNullOrBlank() && studio != "any") {
            servers.firstOrNull { it.dubStudio.equals(studio, ignoreCase = true) }?.let { return it }
        }
        return servers.first()
    }
}
