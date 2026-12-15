package io.github.astronyd.astroanime.core

import kotlin.math.abs

/**
 * Shared strict anime title & sequel-boundary matcher.
 * Prevents OG vs sequel/spinoff contamination (e.g., Naruto 2002 vs Naruto Shippuden 2007,
 * JJK S1 vs S2, Frieren S1 vs S2/OVA/Movie).
 */
object TitleMatcher {
    private val bracketMetaRegex = Regex("""\[[^\]]*]""")
    private val multiSpaceRegex = Regex("""\s+""")

    private val markerAliases = mapOf(
        "shippuuden" to "shippuuden",
        "shippuden" to "shippuuden",
        "ураганные хроники" to "shippuuden",
        "2nd season" to "season_2",
        "season 2" to "season_2",
        "s2" to "season_2",
        "второй сезон" to "season_2",
        "2 сезон" to "season_2",
        "ii" to "season_2",
        "3rd season" to "season_3",
        "season 3" to "season_3",
        "s3" to "season_3",
        "третий сезон" to "season_3",
        "3 сезон" to "season_3",
        "iii" to "season_3",
        "4th season" to "season_4",
        "season 4" to "season_4",
        "s4" to "season_4",
        "четвертый сезон" to "season_4",
        "4 сезон" to "season_4",
        "iv" to "season_4",
        "5th season" to "season_5",
        "season 5" to "season_5",
        "s5" to "season_5",
        "part 2" to "part_2",
        "cour 2" to "part_2",
        "часть 2" to "part_2",
        "part 3" to "part_3",
        "cour 3" to "part_3",
        "ova" to "ova",
        "ова" to "ova",
        "oad" to "ova",
        "ona" to "ona",
        "movie" to "movie",
        "film" to "movie",
        "фильм" to "movie",
        "special" to "special",
        "спецвыпуск" to "special",
        "recap" to "recap",
        "boruto" to "boruto",
        "brotherhood" to "brotherhood",
        "after story" to "after_story",
        "final season" to "final_season",
        "thousand year blood war" to "tybw",
        "next generations" to "next_gen",
    )

    private val specialEpisodeRegex = Regex(
        """(?:^|[^\p{L}])(ova|oad|ona|special|sp|movie|film|recap|pv|teaser|trailer|анонс|трейлер|фильм|спецвыпуск|ова)(?:$|[^\p{L}])""",
        RegexOption.IGNORE_CASE,
    )

    fun normalize(raw: String): String {
        val noBrackets = bracketMetaRegex.replace(raw, " ")
        return noBrackets
            .lowercase()
            .replace('ё', 'е')
            .map { if (it.isLetterOrDigit() || it.isWhitespace()) it else ' ' }
            .joinToString("")
            .trim()
            .replace(multiSpaceRegex, " ")
    }

    fun extractMarkers(normalizedTitle: String): Set<String> {
        val padded = " $normalizedTitle "
        return markerAliases.entries
            .filter { (needle, _) -> padded.contains(" $needle ") }
            .map { (_, canonical) -> canonical }
            .toSet()
    }

    fun hasCompatibleSequelMarkers(candidateNames: List<String>, targetTitles: List<String>): Boolean {
        val normTargets = targetTitles.map(::normalize).filter { it.length >= 2 }
        val targetMarkers = normTargets.flatMap(::extractMarkers).toSet()
        val candidateMarkers = candidateNames.map(::normalize).filter { it.length >= 2 }.flatMap(::extractMarkers).toSet()
        if (candidateMarkers.any { it !in targetMarkers }) {
            return false
        }
        val requiredTargets = targetMarkers.filter {
            it.startsWith("season_") || it.startsWith("part_") || it == "shippuuden" || it == "final_season"
        }
        if (requiredTargets.isNotEmpty() && requiredTargets.none { it in candidateMarkers }) {
            return false
        }
        return true
    }

    fun scoreCandidate(
        candidateNames: List<String>,
        targetTitles: List<String>,
        expectedMalId: Long? = null,
        candidateMalId: Long? = null,
        expectedYear: Int? = null,
        candidateYear: Int? = null,
    ): Int {
        if (expectedMalId != null && candidateMalId != null) {
            return if (expectedMalId == candidateMalId) 200 else 0
        }
        if (!hasCompatibleSequelMarkers(candidateNames, targetTitles)) {
            return 0
        }
        if (expectedYear != null && candidateYear != null && abs(candidateYear - expectedYear) > 1) {
            return 0
        }

        val normTargets = targetTitles.map(::normalize).filter { it.length >= 2 }
        if (normTargets.isEmpty()) return 0

        var best = 0
        for (raw in candidateNames) {
            val nn = normalize(raw)
            if (nn.length < 2) continue
            for (t in normTargets) {
                if (nn == t) {
                    best = maxOf(best, 100)
                } else if (nn.contains(t) || t.contains(nn)) {
                    val shorter = minOf(nn.length, t.length).toDouble()
                    val longer = maxOf(nn.length, t.length).toDouble()
                    if (shorter / longer >= 0.45) {
                        val diff = abs(nn.length - t.length).coerceAtMost(35)
                        best = maxOf(best, (82 - diff).coerceAtLeast(0))
                    }
                }
            }
        }
        if (best > 0 && expectedYear != null && candidateYear != null && abs(candidateYear - expectedYear) <= 1) {
            best += 15
        }
        return best
    }

    fun isNonRegularEpisodeLabel(label: String?): Boolean {
        val text = label?.trim().orEmpty()
        if (text.isEmpty()) return false
        return specialEpisodeRegex.containsMatchIn(text)
    }
}
