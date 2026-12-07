package me.dsh.bilibili.bili

private val MIXIN_KEY_ENC_TAB = intArrayOf(
    46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
    27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
    37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
    22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
)

private const val HEX = "0123456789ABCDEF"

/** Bilibili WBI mixin key: reorder img_key+sub_key with the fixed table, then take 32 chars. */
internal fun mixinKeyFromKeys(imgKey: String, subKey: String): String {
    val orig = imgKey + subKey
    if (orig.length < 64) return orig.take(32)
    return buildString(32) {
        for (i in MIXIN_KEY_ENC_TAB) append(orig[i])
    }.take(32)
}

/** Percent-encode a single query value the way Bilibili's WBI signing expects. */
internal fun encodeQueryValue(value: String): String = buildString {
    for (ch in value) {
        val c = ch.code
        val safe = (c in 0x30..0x39) || (c in 0x41..0x5A) || (c in 0x61..0x7A) ||
            ch == '-' || ch == '_' || ch == '.' || ch == '~'
        if (safe) {
            append(ch)
        } else {
            for (b in ch.toString().encodeToByteArray()) {
                val v = b.toInt() and 0xFF
                append('%')
                append(HEX[v shr 4])
                append(HEX[v and 0x0F])
            }
        }
    }
}

/**
 * Builds `k=v&...&wts=...&w_rid=md5(query + mixinKey)`.
 * [md5Hex] is injected because the host provides hashing through CryptoAPI.
 */
internal fun signedWbiQuery(
    params: Map<String, String>,
    mixinKey: String,
    wts: Long,
    md5Hex: (String) -> String,
): String {
    val base = params.entries
        .sortedBy { it.key }
        .joinToString("&") { "${it.key}=${encodeQueryValue(it.value)}" } + "&wts=$wts"
    return "$base&w_rid=${md5Hex(base + mixinKey)}"
}
