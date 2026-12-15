package io.github.astronyd.astroanime.core

import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class NetworkFeature {
    METADATA,
    STREAMING,
    SKIP_TIMES,
    REMOTE_ARTWORK,
    DOWNLOADS,
}

class PrivacyBlockedException(message: String) : Exception(message)

class PrivacyGate(initial: PrivacyPolicy = PrivacyPolicy()) {
    private val policyRef = AtomicReference(initial)
    private val blockedCounter = AtomicLong(0L)

    fun policy(): PrivacyPolicy = policyRef.get()

    fun update(policy: PrivacyPolicy) {
        policyRef.set(policy)
    }

    fun blockedRequests(): Long = blockedCounter.get()

    @Throws(PrivacyBlockedException::class)
    fun check(feature: NetworkFeature, providerId: String?, targetUrl: String) {
        val uri = try {
            URI(targetUrl)
        } catch (_: Exception) {
            throw PrivacyBlockedException("Invalid URL")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            throw PrivacyBlockedException("Disallowed URL scheme: $scheme")
        }
        val host = uri.host?.lowercase().orEmpty()
        if (scheme == "http") {
            val localAllowed = isAllowedLocalCleartextHost(host) &&
                (providerId == null || providerId == "jellyfin" || providerId == "direct_url")
            if (!localAllowed) {
                blockedCounter.incrementAndGet()
                throw PrivacyBlockedException("Cleartext HTTP blocked for non-local host: $host")
            }
        }
        val p = policyRef.get()
        if (p.offlineMode) {
            blockedCounter.incrementAndGet()
            throw PrivacyBlockedException("Offline mode is enabled")
        }
        val allowed = when (feature) {
            NetworkFeature.METADATA -> p.allowMetadata
            NetworkFeature.STREAMING -> p.allowStreaming
            NetworkFeature.SKIP_TIMES -> p.allowSkipTimes
            NetworkFeature.REMOTE_ARTWORK -> p.allowRemoteArtwork
            NetworkFeature.DOWNLOADS -> p.allowDownloads
        }
        if (!allowed) {
            blockedCounter.incrementAndGet()
            throw PrivacyBlockedException("Network feature $feature is disabled")
        }
        if (providerId != null) {
            val enabled = p.enabledProviders[providerId] ?: (providerId == "animevost")
            if (!enabled) {
                blockedCounter.incrementAndGet()
                throw PrivacyBlockedException("Provider $providerId is disabled")
            }
        }
    }

    companion object {
        fun isAllowedLocalCleartextHost(host: String?): Boolean {
            val h = host?.trim()?.lowercase()?.trim('[', ']') ?: return false
            if (h.isEmpty()) return false
            if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "10.0.2.2") return true
            if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
            if (h == "local" || h == "lan" || h == "home.arpa") return true
            val parts = h.split('.')
            if (parts.size == 4) {
                val a = parts[0].toIntOrNull()
                val b = parts[1].toIntOrNull()
                val c = parts[2].toIntOrNull()
                val d = parts[3].toIntOrNull()
                if (a != null && b != null && c != null && d != null &&
                    a in 0..255 && b in 0..255 && c in 0..255 && d in 0..255
                ) {
                    if (a == 10 || a == 127) return true
                    if (a == 192 && b == 168) return true
                    if (a == 172 && b in 16..31) return true
                    if (a == 169 && b == 254) return true
                }
            }
            return false
        }

        fun isCredentialHeader(name: String): Boolean {
            val l = name.lowercase()
            return l.contains("authorization") ||
                l.contains("token") ||
                l.contains("cookie") ||
                l.contains("x-emby") ||
                l.contains("x-mediabrowser") ||
                l.contains("api-key")
        }

        fun redactUrl(raw: String): String {
            return try {
                val uri = URI(raw)
                val query = uri.rawQuery ?: return raw
                val clean = query.split("&").joinToString("&") { pair ->
                    val idx = pair.indexOf('=')
                    val key = if (idx > 0) pair.substring(0, idx) else pair
                    val kl = key.lowercase()
                    if (kl.contains("token") || kl.contains("key") || kl.contains("auth") || kl.contains("pass") || kl.contains("secret")) {
                        "$key=REDACTED"
                    } else {
                        pair
                    }
                }
                URI(uri.scheme, uri.authority, uri.path, clean, uri.fragment).toString()
            } catch (_: Exception) {
                "<invalid-url>"
            }
        }

        fun redactHeader(name: String, value: String): String {
            val l = name.lowercase()
            return if (l.contains("authorization") || l.contains("token") || l.contains("cookie") || l.contains("x-emby") || l.contains("api-key")) {
                "<REDACTED>"
            } else {
                value
            }
        }
    }
}

object ServerFallbackSelector {
    /**
     * Language-preserving server fallback: never silently switches audio language during failover.
     */
    fun select(
        servers: List<ResolvedServer>,
        requestedMode: AudioMode,
        requestedLanguage: String,
        failedServerKeys: Set<String> = emptySet(),
        dubStudio: String? = null,
    ): ResolvedServer? {
        val matching = servers.filter { srv ->
            srv.audioMode == requestedMode &&
                srv.audioLanguage.equals(requestedLanguage, ignoreCase = true) &&
                srv.streams.isNotEmpty() &&
                !failedServerKeys.contains("${srv.providerId}:${srv.serverName}")
        }
        if (!dubStudio.isNullOrBlank()) {
            matching.firstOrNull { it.dubStudio.equals(dubStudio, ignoreCase = true) }?.let { return it }
        }
        return matching.firstOrNull()
    }

    fun listMatching(
        servers: List<ResolvedServer>,
        requestedMode: AudioMode? = null,
        failedServerKeys: Set<String> = emptySet(),
    ): List<ResolvedServer> {
        return servers.filter { srv ->
            srv.streams.isNotEmpty() &&
                (requestedMode == null || srv.audioMode == requestedMode) &&
                !failedServerKeys.contains("${srv.providerId}:${srv.serverName}")
        }.distinctBy { "${it.providerId}|${it.serverName}|${it.audioMode}|${it.dubStudio.orEmpty()}" }
    }

    fun selectQuality(streams: List<EpisodeStream>, preferredQuality: String): EpisodeStream? {
        if (streams.isEmpty()) return null
        if (preferredQuality.equals("auto", ignoreCase = true)) {
            return streams.firstOrNull { it.quality.equals("auto", ignoreCase = true) }
                ?: streams.maxByOrNull { it.height ?: 0 }
        }
        if (preferredQuality.equals("highest", ignoreCase = true)) {
            return streams.filter { it.height != null }.maxByOrNull { it.height ?: 0 }
                ?: streams.firstOrNull()
        }
        if (preferredQuality.equals("data_saver", ignoreCase = true)) {
            return streams.filter { it.height != null }.minByOrNull { it.height ?: 9999 }
                ?: streams.firstOrNull()
        }
        streams.firstOrNull { it.quality.equals(preferredQuality, ignoreCase = true) }?.let { return it }
        val target = preferredQuality.removeSuffix("p").toIntOrNull() ?: 1080
        return streams.minByOrNull { kotlin.math.abs((it.height ?: 720) - target) }
    }
}

object AstroStrings {
    private val en = mapOf(
        "nav.home" to "Home",
        "nav.discover" to "Discover",
        "nav.library" to "Library",
        "nav.local" to "Local & Streams",
        "nav.settings" to "Settings",
        "nav.about" to "About",
        "home.continue" to "Continue Watching",
        "home.trending" to "Trending Now",
        "home.seasonal" to "This Season",
        "home.favorites" to "Favorites",
        "home.featured" to "FEATURED",
        "home.episodes_details" to "Episodes & Details",
        "home.offline" to "Offline Mode Active — Local library & cached data only",
        "discover.search_placeholder" to "Search anime (EN / RU / Romaji / 日本語)...",
        "discover.search" to "Search",
        "detail.back" to "← Back",
        "detail.save_watching" to "Save Watching",
        "detail.favorite" to "Favorite",
        "detail.resolving" to "Resolving streams...",
        "detail.no_streams" to "No matching provider streams for this title yet. Local files & Direct URLs remain available.",
        "detail.play" to "Play",
        "detail.episode" to "Episode",
        "player.quality" to "Quality",
        "player.audio" to "Audio Tracks",
        "player.audio_menu" to "Audio & Language",
        "player.stream_versions" to "Audio Versions (Stream)",
        "player.embedded_audio" to "Embedded Audio Tracks (Instant)",
        "player.dub_studio" to "Russian Dub Studio",
        "player.subtitles" to "Subtitles",
        "player.off" to "Off",
        "player.close" to "Close",
        "player.prev_ep" to "Prev Ep",
        "player.next_ep" to "Next Ep",
        "player.switching" to "Switching audio...",
        "player.switch_failed" to "Stream failed — restored previous working audio",
        "player.unavailable_title" to "Preferred audio unavailable for this episode",
        "player.sources" to "Sources",
        "player.episodes" to "Episodes",
        "player.speed" to "Speed",
        "player.aspect" to "Aspect",
        "player.settings" to "Settings",
        "player.no_audio_track" to "Selected source has no playable audio track. Try another source.",
        "player.eng_audio_unavailable" to "English audio is unavailable on this source. Try another source.",
        "player.source_switched" to "Switched source",
        "detail.retry" to "Retry",
        "detail.unreleased" to "Not yet aired — episodes are not available yet.",
        "detail.no_episodes_available" to "No episodes matched on enabled providers. Try switching audio mode or checking Local & Streams.",
        "detail.timeout" to "Provider timed out. Check connection or retry.",
        "detail.error" to "Could not resolve streams cleanly.",
        "detail.seasons" to "Seasons & Groups",
        "tv.density" to "UI Density",
        "tv.density_compact" to "Compact",
        "tv.density_standard" to "Standard",
        "tv.density_comfortable" to "Comfortable",
        "diag.title" to "Local Diagnostics (Redacted)",
        "diag.copy" to "Copy Report",
        "diag.clear" to "Clear Logs",
        "settings.streaming" to "Streaming & Playback",
        "settings.pref_audio" to "Preferred Audio",
        "settings.pref_sub" to "Preferred Subtitles",
        "settings.pref_source" to "Preferred Source",
        "settings.source_behavior" to "Source Behavior",
        "settings.pref_quality" to "Preferred Quality",
        "settings.pref_studio" to "Preferred Dub Studio",
        "settings.lang_fallback" to "Language Fallback Policy",
        "settings.skip_op" to "Skip Opening",
        "settings.skip_ed" to "Skip Ending",
        "settings.autoplay_next" to "Autoplay Next Episode",
        "settings.preload_next" to "Preload Next Episode",
        "settings.preload_wifi" to "Preload Wi-Fi Only",
        "settings.quick_play" to "Quick Play",
        "settings.remember_per_anime" to "Remember Preferences Per Anime",
        "settings.local_ranking" to "Local Provider Ranking",
        "settings.reset_ranking" to "Reset Source Stats",
        "settings.reset_defaults" to "Reset Defaults",
        "settings.lang_overrides" to "Per-Language Source Overrides",
        "player.remember_anime" to "Remember for this anime",
        "player.set_global" to "Set as global default",
        "player.reset_anime" to "Use global preferences",
        "player.undo_skip" to "Undo Skip",
        "player.skip_intro" to "Skip Intro",
        "player.skip_outro" to "Skip Ending",
        "player.next_ep_starting" to "Next Episode",
        "player.play_now" to "Play Now",
        "player.cancel" to "Cancel",
        "strict.ep_unavailable" to "This episode is unavailable from your preferred source.",
        "strict.lang_unavailable" to "Requested audio is unavailable from your preferred source.",
        "strict.change_prefs" to "Source Preferences",
        "strict.pick_other" to "Pick Another Source",
        "detail.quick_play" to "Quick Play",
        "settings.offline" to "Fully Offline Mode",
        "settings.privacy" to "Privacy & Settings",
        "settings.providers" to "Streaming Providers",
        "settings.language" to "Interface Language",
        "settings.backup_title" to "Local Backup & Restore (JSON)",
        "settings.backup_desc" to "Export or restore Favorites, Library, Watch History, Settings, Per-Anime & Language preferences. Passwords, tokens, and signed URLs are excluded.",
        "settings.backup_export" to "Export Backup JSON",
        "settings.backup_import" to "Import Backup JSON",
    )
    private val ru = mapOf(
        "nav.home" to "Главная",
        "nav.discover" to "Обзор",
        "nav.library" to "Библиотека",
        "nav.local" to "Локальные",
        "nav.settings" to "Настройки",
        "nav.about" to "О программе",
        "home.continue" to "Продолжить просмотр",
        "home.trending" to "В тренде",
        "home.seasonal" to "Текущий сезон",
        "home.favorites" to "Избранное",
        "home.featured" to "РЕКОМЕНДУЕМ",
        "home.episodes_details" to "Серии и описание",
        "home.offline" to "Автономный режим — только локальная библиотека и кэш",
        "discover.search_placeholder" to "Поиск аниме (EN / RU / Romaji / 日本語)...",
        "discover.search" to "Найти",
        "detail.back" to "← Назад",
        "detail.save_watching" to "Смотрю",
        "detail.favorite" to "В избранное",
        "detail.resolving" to "Загрузка потоков...",
        "detail.no_streams" to "Для этого тайтла пока нет потоков. Локальные файлы и прямые URL доступны.",
        "detail.play" to "Смотреть",
        "detail.episode" to "Серия",
        "player.quality" to "Качество",
        "player.audio" to "Аудиодорожки",
        "player.audio_menu" to "Аудио и озвучка",
        "player.stream_versions" to "Версии озвучки (потоки)",
        "player.embedded_audio" to "Встроенные дорожки (мгновенно)",
        "player.dub_studio" to "Студия русской озвучки",
        "player.subtitles" to "Субтитры",
        "player.off" to "Выкл",
        "player.close" to "Закрыть",
        "player.prev_ep" to "Пред. серия",
        "player.next_ep" to "След. серия",
        "player.switching" to "Переключение аудио...",
        "player.switch_failed" to "Ошибка потока — возвращён предыдущий источник",
        "player.unavailable_title" to "Выбранная озвучка недоступна для этой серии",
        "player.sources" to "Источники",
        "player.episodes" to "Серии",
        "player.speed" to "Скорость",
        "player.aspect" to "Формат",
        "player.settings" to "Настройки",
        "player.no_audio_track" to "В этом источнике отсутствует аудиодорожка. Выберите другой источник.",
        "player.eng_audio_unavailable" to "Английская озвучка недоступна на этом источнике. Попробуйте другой.",
        "player.source_switched" to "Источник изменён",
        "detail.retry" to "Повторить",
        "detail.unreleased" to "Ещё не вышло — серии пока недоступны.",
        "detail.no_episodes_available" to "Серии не найдены на активных провайдерах. Попробуйте сменить озвучку.",
        "detail.timeout" to "Превышено время ожидания провайдера. Повторите попытку.",
        "detail.error" to "Не удалось загрузить потоки.",
        "detail.seasons" to "Сезоны и разделы",
        "tv.density" to "Плотность интерфейса",
        "tv.density_compact" to "Компактный",
        "tv.density_standard" to "Стандартный",
        "tv.density_comfortable" to "Крупный",
        "diag.title" to "Локальная диагностика (без секретов)",
        "diag.copy" to "Копировать отчёт",
        "diag.clear" to "Очистить логи",
        "settings.streaming" to "Потоки и воспроизведение",
        "settings.pref_audio" to "Предпочитаемое аудио",
        "settings.pref_sub" to "Предпочитаемые субтитры",
        "settings.pref_source" to "Предпочитаемый источник",
        "settings.source_behavior" to "Режим источника",
        "settings.pref_quality" to "Предпочитаемое качество",
        "settings.pref_studio" to "Студия озвучки",
        "settings.lang_fallback" to "Политика замены языка",
        "settings.skip_op" to "Пропуск опенинга",
        "settings.skip_ed" to "Пропуск эндинга",
        "settings.autoplay_next" to "Автозапуск следующей серии",
        "settings.preload_next" to "Предзагрузка след. серии",
        "settings.preload_wifi" to "Предзагрузка только по Wi-Fi",
        "settings.quick_play" to "Быстрый запуск",
        "settings.remember_per_anime" to "Запоминать настройки для аниме",
        "settings.local_ranking" to "Локальный рейтинг источников",
        "settings.reset_ranking" to "Сброс статистики",
        "settings.reset_defaults" to "Сбросить настройки",
        "settings.lang_overrides" to "Источники для каждого языка",
        "player.remember_anime" to "Запомнить для этого аниме",
        "player.set_global" to "Сделать по умолчанию",
        "player.reset_anime" to "Сбросить к общим",
        "player.undo_skip" to "Вернуть",
        "player.skip_intro" to "Пропустить опенинг",
        "player.skip_outro" to "Пропустить эндинг",
        "player.next_ep_starting" to "Следующая серия",
        "player.play_now" to "Смотреть сейчас",
        "player.cancel" to "Отмена",
        "strict.ep_unavailable" to "Эта серия недоступна на выбранном источнике.",
        "strict.lang_unavailable" to "Выбранная озвучка недоступна на этом источнике.",
        "strict.change_prefs" to "Настройки источника",
        "strict.pick_other" to "Другой источник",
        "detail.quick_play" to "Быстрый старт",
        "settings.offline" to "Полный автономный режим",
        "settings.privacy" to "Приватность и настройки",
        "settings.providers" to "Провайдеры потоков",
        "settings.language" to "Язык интерфейса",
        "settings.backup_title" to "Локальная копия и восстановление (JSON)",
        "settings.backup_desc" to "Экспорт и импорт избранного, библиотеки, истории, настроек и правил аниме. Токены, пароли и временные ссылки исключаются.",
        "settings.backup_export" to "Экспортировать копию JSON",
        "settings.backup_import" to "Импортировать копию JSON",
    )

    fun get(lang: String, key: String): String {
        val map = if (lang == "ru") ru else en
        return map[key] ?: en[key] ?: key
    }
}
