package me.dsh.bilibili.bili

import org.spotube.plugin_interfaces.host_apis.HttpClientAPI
import org.spotube.plugin_interfaces.host_apis.HttpMethod
import kotlin.js.Date

/**
 * Thin Bilibili API client built on the host HttpClientAPI.
 *
 * Only read-only public endpoints are used (nav / search / view / playurl).
 * No account credentials are required; the plugin works anonymously at 132k/192k.
 */
class BiliClient(
    private val http: HttpClientAPI,
    private val session: BiliSession,
) {
    private var mixinKey: String? = null
    private var mixinFetchedAtMs: Double = 0.0
    private val cidCache = mutableMapOf<String, Long>()

    companion object {
        const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val REFERER = "https://www.bilibili.com/"
        private const val MIXIN_TTL_MS = 30.0 * 60.0 * 1000.0
    }

    // ---------------------------------------------------------------- helpers

    private fun md5Hex(input: String): String = Md5.hex(input)

    private fun nowMs(): Double = Date.now()

    private fun nowSeconds(): Long = (Date.now() / 1000.0).toLong()

    private fun apiHeaders(): Map<String, String> = buildMap {
        put("User-Agent", UA)
        put("Referer", REFERER)
        put("Accept", "application/json, text/plain, */*")
        // Signed-in sessions unlock Dolby (30250) / Hi-Res (30251) tiers.
        if (session.hasCookie) put("Cookie", session.cookie)
    }

    private suspend fun getText(url: String): String? = try {
        val resp = http.request(HttpMethod.Get, url, apiHeaders(), null)
        if (resp.statusCode in 200..299) resp.body else null
    } catch (t: Throwable) {
        null
    }

    private suspend fun ensureMixinKey(): String? {
        val cached = mixinKey
        if (cached != null && nowMs() - mixinFetchedAtMs < MIXIN_TTL_MS) return cached

        val body = getText("https://api.bilibili.com/x/web-interface/nav") ?: return cached
        val nav = runCatching { BiliJson.decodeFromString<NavResponse>(body) }.getOrNull() ?: return cached
        val img = nav.data?.wbiImg?.imgUrl?.substringAfterLast('/')?.substringBefore('.')
        val sub = nav.data?.wbiImg?.subUrl?.substringAfterLast('/')?.substringBefore('.')
        if (img.isNullOrBlank() || sub.isNullOrBlank() || img.length < 32 || sub.length < 32) return cached

        return mixinKeyFromKeys(img, sub).also {
            mixinKey = it
            mixinFetchedAtMs = nowMs()
        }
    }

    // ---------------------------------------------------------------- api

    suspend fun search(keyword: String, page: Int = 1): List<SearchItem> {
        val params = mapOf(
            "search_type" to "video",
            "keyword" to keyword,
            "page" to page.toString(),
        )

        val key = ensureMixinKey()
        if (key != null) {
            val query = signedWbiQuery(params, key, nowSeconds()) { md5Hex(it) }
            val body = getText("https://api.bilibili.com/x/web-interface/wbi/search/type?$query")
            val parsed = body?.let { runCatching { BiliJson.decodeFromString<SearchResponse>(it) }.getOrNull() }
            if (parsed != null && parsed.code == 0) return parsed.data?.result.orEmpty()
        }

        // Fallback: legacy unsigned endpoint (works while not rate-limited).
        val legacy = "https://api.bilibili.com/x/web-interface/search/type" +
            "?search_type=video&page=$page&keyword=" + encodeQueryValue(keyword)
        val body = getText(legacy) ?: return emptyList()
        return runCatching { BiliJson.decodeFromString<SearchResponse>(body) }.getOrNull()
            ?.data?.result.orEmpty()
    }

    suspend fun view(bvid: String): ViewData? {
        val body = getText("https://api.bilibili.com/x/web-interface/view?bvid=$bvid") ?: return null
        val resp = runCatching { BiliJson.decodeFromString<ViewResponse>(body) }.getOrNull() ?: return null
        if (resp.code != 0) return null
        return resp.data
    }

    suspend fun playUrl(bvid: String, cid: Long): PlayUrlData? {
        val url = "https://api.bilibili.com/x/player/playurl" +
            "?bvid=$bvid&cid=$cid&fnval=4048&fourk=1&otype=json"
        val body = getText(url) ?: return null
        val resp = runCatching { BiliJson.decodeFromString<PlayUrlResponse>(body) }.getOrNull() ?: return null
        if (resp.code != 0) return null
        return resp.data
    }

    /** Resolves bvid -> (cid, audio tracks), caching the cid per video. */
    suspend fun resolveAudio(bvid: String): List<DashAudioItem> {
        val cid = cidCache[bvid] ?: view(bvid)?.let { view ->
            val c = if (view.cid != 0L) view.cid else view.pages.firstOrNull()?.cid ?: 0L
            if (c != 0L) {
                cidCache[bvid] = c
                c
            } else {
                null
            }
        } ?: return emptyList()

        val data = playUrl(bvid, cid) ?: return emptyList()
        return data.dash?.audio.orEmpty().sortedByDescending { it.bandwidth }
    }

    /**
     * Checks whether a CDN url answers a *header-less* request.
     *
     * Spotube's player cannot attach per-stream headers, and upos hosts reject
     * requests without a Referer, so this is how we spot a playable node.
     */
    suspend fun isDirectlyFetchable(url: String): Boolean = try {
        val resp = http.request(
            HttpMethod.Get,
            url,
            mapOf("Range" to "bytes=0-0"),
            null,
        )
        resp.statusCode in 200..299
    } catch (t: Throwable) {
        false
    }

    /** Human-readable one-line report of the stage-2 pipeline, for on-device debugging. */
    suspend fun diagnose(bvid: String): String {
        val view = view(bvid) ?: return "view=FAIL"
        val cid = if (view.cid != 0L) view.cid else view.pages.firstOrNull()?.cid ?: 0L
        if (cid == 0L) return "cid=0"

        val data = playUrl(bvid, cid) ?: return "playurl=FAIL"
        val audio = data.dash?.audio.orEmpty()

        if (audio.isEmpty()) {
            return if (data.durl.isNotEmpty()) {
                "durl-only n=${data.durl.size}"
            } else {
                "no-audio-track"
            }
        }

        val top = audio.maxByOrNull { it.bandwidth } ?: return "no-audio-track"
        val urls = top.allUrls()
        if (urls.isEmpty()) return "bw=${top.bandwidth} no-url"

        val host = urls.first().substringAfter("://").substringBefore('/')
        val ok = isDirectlyFetchable(urls.first())
        return "cid=$cid ${top.label()} $host probe=${if (ok) "ok" else "BLOCKED"}"
    }

    /**
     * Progressive `mp4` fallback (muxed video+audio, qn=16).
     *
     * NOTE: this must use `fnval=1&platform=html5`; the DASH endpoint (fnval=16)
     * never returns a `durl`, which is why the earlier fallback silently did nothing.
     */
    suspend fun durlUrl(bvid: String): String? {
        val cachedCid = cidCache[bvid]
        val view = if (cachedCid == null) view(bvid) else null
        val cid = cachedCid
            ?: view?.let { if (it.cid != 0L) it.cid else it.pages.firstOrNull()?.cid ?: 0L }
            ?: 0L
        if (cid == 0L) return null
        cidCache[bvid] = cid

        val url = "https://api.bilibili.com/x/player/playurl" +
            "?bvid=$bvid&cid=$cid&fnval=1&platform=html5&otype=json"
        val body = getText(url) ?: return null
        val resp = runCatching { BiliJson.decodeFromString<PlayUrlResponse>(body) }.getOrNull() ?: return null
        if (resp.code != 0) return null
        return resp.data?.durl?.firstOrNull()?.url?.takeIf { it.isNotBlank() }
    }

    /** Probes a CDN url, optionally with a browser User-Agent (some hosts need only a UA). */
    suspend fun probe(url: String, withUserAgent: Boolean): Boolean = try {
        val headers = buildMap {
            put("Range", "bytes=0-0")
            if (withUserAgent) put("User-Agent", UA)
        }
        val resp = http.request(HttpMethod.Get, url, headers, null)
        resp.statusCode in 200..299
    } catch (t: Throwable) {
        false
    }

    /**
     * Preference: PCDN nodes (mcdn.bilivideo.cn, *.edge.*, odd high ports) serve
     * without Referer; `*.bilivideo.com` upos mirrors reject header-less requests.
     */
    fun preferPlayableOrder(urls: List<String>): List<String> = urls.sortedBy { url ->
        val host = url.substringAfter("://").substringBefore('/')
        when {
            host.contains("mcdn.") -> 0
            !host.endsWith(".bilivideo.com") -> 1
            else -> 2
        }
    }

    /** Cheap liveness check for an optional relay (used on desktop where VLC's UA is blocked). */
    suspend fun pingRelay(healthUrl: String): Boolean = try {
        val resp = http.request(HttpMethod.Get, healthUrl, null, null)
        resp.statusCode == 200
    } catch (t: Throwable) {
        false
    }

    /** Hosts that are NOT Bilibili's `upos` mirrors are PCDN nodes and need no headers. */
    fun pcdnUrls(urls: List<String>): List<String> = urls.filter { url ->
        val host = url.substringAfter("://").substringBefore('/')
        !host.endsWith(".bilivideo.com") && host != "bilivideo.com"
    }}
