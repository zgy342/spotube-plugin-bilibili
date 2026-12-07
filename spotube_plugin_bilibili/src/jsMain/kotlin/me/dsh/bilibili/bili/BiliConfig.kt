package me.dsh.bilibili.bili

/**
 * Runtime configuration shared between the CoreAPI (settings panel) and the audio API.
 *
 * [relayOrigin] is a URL the *user* provides — their own Cloudflare Worker / server that
 * re-adds `User-Agent: Chrome` and `Referer: bilibili.com`. It is deliberately empty by
 * default: shipping the author's relay would make every install share one quota.
 */
class BiliConfig {
    var relayOrigin: String = ""
        private set

    /** "https://foo.workers.dev" + "/p?u=<url>" ; empty when unset. */
    fun relayTarget(upstream: String): String {
        val base = relayOrigin.trimEnd('/')
        if (base.isEmpty()) return upstream
        return "$base/p?u=${me.dsh.bilibili.bili.encodeQueryValue(upstream)}"
    }

    fun healthUrl(): String = relayOrigin.trimEnd('/') + "/health"

    fun hasRelay(): Boolean = relayOrigin.isNotBlank()

    fun updateRelay(raw: String) {
        var v = raw.trim()
        if (v.isEmpty()) {
            relayOrigin = ""
            return
        }
        if (!v.startsWith("http://") && !v.startsWith("https://")) v = "https://$v"
        relayOrigin = v.trimEnd('/')
    }
}
