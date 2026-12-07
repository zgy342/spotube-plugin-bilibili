package me.dsh.bilibili.bili

/**
 * Shared, in-memory Bilibili session state.
 *
 * The cookie string is produced by the WebView login flow (see RealCoreAPI.login) and
 * consumed by [BiliClient] for every API call, which is what unlocks the higher
 * quality tiers (Dolby / Hi-Res) that anonymous requests never see.
 */
class BiliSession {
    var cookie: String = ""
        private set

    val hasCookie: Boolean get() = cookie.isNotBlank()

    fun update(rawCookie: String) {
        cookie = rawCookie.trim()
    }

    fun clear() {
        cookie = ""
    }
}
