package me.dsh.bilibili.audio

import me.dsh.bilibili.bili.SearchItem

/** Lowercases, strips Bilibili's <em> highlight tags and common decoration. */
internal fun normalize(input: String?): String {
    if (input.isNullOrBlank()) return ""
    var s = input
    s = s.replace(Regex("<[^>]*>"), " ")
    s = s.replace("&quot;", "\"").replace("&amp;", "&").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
    s = s.replace(Regex("""[\[\]【】《》()（）「」『』~!@#$%^&*_+=|\\/<>?,.:;'"`]"""), " ")
    s = s.replace(Regex("\\s+"), " ").trim()
    return s.lowercase()
}

/** "3:44" / "1:02:03" -> seconds */
internal fun parseDuration(raw: String?): Long? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.split(':').mapNotNull { it.trim().toLongOrNull() }
    return when (parts.size) {
        2 -> parts[0] * 60 + parts[1]
        3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
        else -> raw.toLongOrNull()
    }
}

/**
 * Heuristic score (roughly 0..100) for "does this Bilibili video hold the track
 * we are looking for". Duration is the strongest signal, then title, then author.
 */
internal fun scoreCandidate(
    item: SearchItem,
    wantedTitle: String,
    wantedArtist: String?,
    wantedDurationMs: Long?,
): Double {
    val title = normalize(item.title)
    val author = normalize(item.author)
    val wanted = normalize(wantedTitle)
    val artist = normalize(wantedArtist)

    var score = 0.0

    // --- duration ---
    val candSecs = parseDuration(item.duration)
    val wantSecs = wantedDurationMs?.takeIf { it > 0 }?.div(1000.0)
    if (candSecs != null && wantSecs != null && wantSecs > 0) {
        val diff = kotlin.math.abs(candSecs - wantSecs)
        score += when {
            diff <= 2 -> 45.0
            diff <= 5 -> 38.0
            diff <= 10 -> 28.0
            diff <= 20 -> 16.0
            diff <= 45 -> 4.0
            else -> -25.0
        }
    }

    // --- title ---
    if (wanted.isNotEmpty() && title.contains(wanted)) {
        score += 30.0
    } else if (wanted.isNotEmpty()) {
        val tokens = wanted.split(' ').filter { it.length >= 2 }
        if (tokens.isNotEmpty()) {
            val hit = tokens.count { title.contains(it) }
            score += 30.0 * hit.toDouble() / tokens.size
        }
    }

    // --- artist ---
    if (artist.isNotEmpty()) {
        if (title.contains(artist) || author.contains(artist)) score += 15.0
        else if (artist.split(' ').any { it.length >= 2 && (title.contains(it) || author.contains(it)) }) score += 8.0
    }

    // --- quality hints ---
    val boosters = listOf("官方", "mv", "无损", "hires", "hi-res", "音频", "完整版", "flac", "动态歌词")
    if (boosters.any { title.contains(it) }) score += 6.0

    // --- penalties: things that are definitely not the studio track ---
    val killers = listOf(
        "直播", "录播", "鬼畜", "翻唱", "cover", "合集", "串烧", "remix", "伴奏",
        "instrumental", "reaction", "混剪", "教程", "钢琴版", "纯音乐", "8d",
    )
    if (killers.any { title.contains(it) }) score -= 22.0
    if (candSecs != null && candSecs > 15 * 60) score -= 35.0

    // --- popularity as a weak tie-breaker (log-ish) ---
    score += when {
        item.play > 5_000_000 -> 6.0
        item.play > 500_000 -> 4.0
        item.play > 50_000 -> 2.0
        item.play > 5_000 -> 1.0
        else -> 0.0
    }

    return score
}
