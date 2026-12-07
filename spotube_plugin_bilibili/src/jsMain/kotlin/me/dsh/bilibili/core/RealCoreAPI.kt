package me.dsh.bilibili.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.dsh.bilibili.bili.BiliConfig
import me.dsh.bilibili.bili.BiliSession
import net.swiftzer.semver.SemVer
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI
import org.spotube.plugin_interfaces.host_apis.HttpMethod
import org.spotube.plugin_interfaces.host_apis.PersistedStorageAPI
import org.spotube.plugin_interfaces.host_apis.WebViewAPI
import org.spotube.plugin_interfaces.plugin_apis.core.CoreAPI
import org.spotube.plugin_interfaces.plugin_apis.core.PluginUpdateInfo

/**
 * Settings + optional Bilibili login, implemented the same way as the working Spotify
 * plugin: a WebView we navigate, and a **URL-driven** state machine.
 *
 * The previous version polled `getCookies` / `evaluateJavaScript` while our own HTML page
 * was the current page; that page's origin is not `bilibili.com`, so the host threw
 * `InsufficientPermissionException` across the Zipline boundary and the app crashed.
 *
 * Now nothing is read from the page: the panel is a plain HTML form that *navigates* to
 * `https://www.bilibili.com/?relay=<url>` on save, and we simply parse that URL change.
 */
class RealCoreAPI(
    private val http: HttpClientAPI,
    private val webView: WebViewAPI,
    private val storage: PersistedStorageAPI,
    private val session: BiliSession,
    private val config: BiliConfig,
) : CoreAPI {

    private val loggedIn = MutableStateFlow(false)
    private val scope = CoroutineScope(Dispatchers.Main)

    private var watching = false
    private var panelFinished = false

    override val requiresAuthentication: Boolean = true
    override val loggedInFlow: StateFlow<Boolean> = loggedIn

    suspend fun restore() {
        val cookie = runCatching { storage.getString(KEY_COOKIE) }.getOrNull()
        if (!cookie.isNullOrBlank()) {
            session.update(cookie)
            loggedIn.value = true
        }
        val relay = runCatching { storage.getString(KEY_RELAY) }.getOrNull()
        if (!relay.isNullOrBlank()) config.updateRelay(relay)
    }

    override suspend fun login() {
        panelFinished = false

        if (!watching) {
            watching = true
            webView.urlChangeFlow()
                .onEach { url -> runCatching { onUrlChanged(url) } }
                .launchIn(scope)
        }

        runCatching { webView.navigateToHTML(settingsHtml()) }

        // The URL collector finishes the flow; this is only a safety timeout.
        var waited = 0L
        while (!panelFinished && waited < PANEL_TIMEOUT_MS) {
            delay(1000)
            waited += 1000
        }
        if (!panelFinished) runCatching { webView.exitWebView() }
    }

    private suspend fun onUrlChanged(url: String) {
        if (url.isBlank()) return

        // 1) Relay saved: the panel's form submitted to bilibili with ?relay=<value>.
        val relayParam = url.substringAfter("relay=", "").substringBefore('&')
        if (relayParam.isNotBlank()) {
            val decoded = runCatching { percentDecode(relayParam) }.getOrDefault(relayParam)
            config.updateRelay(decoded)
            runCatching { storage.putString(KEY_RELAY, config.relayOrigin) }
            finishPanel()
            return
        }

        // 2) Login finished: we are on a bilibili page (not the login page) — read cookies.
        //    Safe here, because the WebView's current origin really is bilibili.com.
        val isBilibili = url.contains("bilibili.com") && !url.contains("passport.bilibili.com")
        if (!isBilibili) return

        val cookies = runCatching { webView.getCookies("https://www.bilibili.com") }.getOrNull()
        val sessData = cookies?.firstOrNull { it.name == "SESSDATA" }?.value
        if (sessData.isNullOrBlank()) return

        val header = cookies.joinToString("; ") { "${it.name}=${it.value}" }
        session.update(header)
        runCatching { storage.putString(KEY_COOKIE, header) }
        loggedIn.value = true
        finishPanel()
    }

    private fun finishPanel() {
        panelFinished = true
        runCatching { webView.exitWebView() }
    }

    override suspend fun logout() {
        session.clear()
        runCatching { storage.remove(KEY_COOKIE) }
        loggedIn.value = false
    }

    /**
     * Deliberately a plain form: the "save" button is a GET submit to bilibili.com carrying
     * `relay`, which the URL collector picks up. No JS evaluation, no cross-origin reads.
     */
    private fun settingsHtml(): String {
        val relay = config.relayOrigin.replace("\"", "&quot;")
        return """
<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
body{font-family:system-ui,sans-serif;background:#0b1b33;color:#eaf2ff;padding:22px;margin:0}
h2{font-size:18px;margin:0 0 16px}
label{display:block;font-size:13px;opacity:.85;margin:14px 0 6px}
input{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #35618f;
      background:#122a4a;color:#fff;font-size:15px}
button{width:100%;margin-top:14px;padding:13px;border-radius:10px;border:0;font-size:15px;
       background:#2f7fd8;color:#fff}
a.login{display:block;text-align:center;margin-top:14px;padding:13px;border-radius:10px;
        background:#1b3f6b;color:#eaf2ff;text-decoration:none;font-size:15px}
p.hint{font-size:12px;opacity:.6;line-height:1.6}
</style></head><body>
<h2>Bilibili Audio 设置</h2>
<form action="https://www.bilibili.com/" method="get">
  <label>中转地址（留空 = 直连）</label>
  <input name="relay" value="$relay" placeholder="https://your-worker.workers.dev">
  <button type="submit">保存中转地址</button>
</form>
<p class="hint">中转是你自己部署的 Cloudflare Worker，用来补 Referer 与浏览器 UA，从而在手机上拿到 192k。留空则直连。</p>
<a class="login" href="https://passport.bilibili.com/login">登录 B 站</a>
<p class="hint">登录打开官方页面；插件随后只读取该站点的 cookie，不接触密码。</p>
</body></html>
        """.trimIndent()
    }

    private fun percentDecode(value: String): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    sb.append(hex.toChar())
                    i += 3
                    continue
                }
            }
            if (c == '+') sb.append(' ') else sb.append(c)
            i++
        }
        return sb.toString()
    }

    override suspend fun checkPluginUpdates(currentVersion: SemVer): PluginUpdateInfo? {
        if (GITHUB_REPO.startsWith("OWNER/")) return null
        return try {
            val resp = http.request(
                HttpMethod.Get,
                "https://api.github.com/repos/$GITHUB_REPO/releases/latest",
                mapOf(
                    "Accept" to "application/vnd.github+json",
                    "User-Agent" to "spotube-plugin-bilibili",
                ),
                null,
            )
            if (resp.statusCode != 200) return null

            val root = Json.parseToJsonElement(resp.body ?: "{}").jsonObject
            val tag = root["tag_name"]?.jsonPrimitive?.content?.removePrefix("v") ?: return null
            val notes = root["body"]?.jsonPrimitive?.content.orEmpty()
            val assetUrl = root["assets"]?.jsonArray
                ?.mapNotNull { it.jsonObject["browser_download_url"]?.jsonPrimitive?.content }
                ?.firstOrNull { it.endsWith(".smplug") }
                ?: return null

            val latest = runCatching { SemVer.parse(tag) }.getOrNull() ?: return null
            if (latest > currentVersion) {
                PluginUpdateInfo(
                    latestVersion = tag,
                    directDownloadUrl = assetUrl,
                    releaseNotes = notes,
                )
            } else {
                null
            }
        } catch (t: Throwable) {
            null
        }
    }

    override fun supportMarkdownText(currentVersion: SemVer): String = """
        # Bilibili Audio

        Audio source plugin: playlists, search and library stay on Spotify (or any other
        metadata provider), playback is resolved to Bilibili.

        ## 设置（插件卡片上的登录按钮）

        - **中转地址**：你自己部署的 Cloudflare Worker（见仓库 relay/ 目录），用于补
          `Referer` 与浏览器 `User-Agent`，让手机也能拿到 192k 纯音频。留空即直连。
          插件不内置任何公共中转，避免所有用户共用同一个额度。
        - **登录 B 站**：打开官方登录页，插件随后只读取该站点 cookie，不接触密码。
          登录后 B 站才会返回 Dolby / Hi-Res 档位。

        Version: ${currentVersion}
    """.trimIndent()

    private companion object {
        const val KEY_COOKIE = "bilibili.cookie"
        const val KEY_RELAY = "bilibili.relay"
        const val PANEL_TIMEOUT_MS = 5 * 60 * 1000L
        const val GITHUB_REPO = "zgy342/spotube-plugin-bilibili"
    }
}
