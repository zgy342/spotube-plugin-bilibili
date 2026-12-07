package me.dsh.bilibili

import app.cash.zipline.Zipline
import kotlin.js.ExperimentalJsExport
import kotlin.js.JsExport
import me.dsh.bilibili.audio.RealAudioAPI
import me.dsh.bilibili.bili.BiliClient
import me.dsh.bilibili.bili.BiliConfig
import me.dsh.bilibili.bili.BiliSession
import me.dsh.bilibili.core.RealCoreAPI
import org.spotube.plugin_interfaces.core.runPluginInitialized
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI_SERVICE_NAME
import org.spotube.plugin_interfaces.host_apis.PersistedStorageAPI
import org.spotube.plugin_interfaces.host_apis.PersistedStorageAPI_SERVICE_NAME
import org.spotube.plugin_interfaces.host_apis.WebViewAPI
import org.spotube.plugin_interfaces.host_apis.WebViewAPI_SERVICE_NAME
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioAPI
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioAPI_SERVICE_NAME
import org.spotube.plugin_interfaces.plugin_apis.core.CoreAPI
import org.spotube.plugin_interfaces.plugin_apis.core.CoreAPI_SERVICE_NAME

private val zipline by lazy { Zipline.get() }

@OptIn(ExperimentalJsExport::class)
@JsExport
fun main() {
    runPluginInitialized {
        val httpClient = zipline.take<HttpClientAPI>(HttpClientAPI_SERVICE_NAME)
        val webView = zipline.take<WebViewAPI>(WebViewAPI_SERVICE_NAME)
        val storage = zipline.take<PersistedStorageAPI>(PersistedStorageAPI_SERVICE_NAME)

        val session = BiliSession()
        val config = BiliConfig()
        val client = BiliClient(httpClient, session)
        val core = RealCoreAPI(httpClient, webView, storage, session, config)

        // Restore saved Bilibili cookie / user relay before binding the services.
        runCatching { core.restore() }

        zipline.bind<CoreAPI>(CoreAPI_SERVICE_NAME, core)
        zipline.bind<AudioAPI>(AudioAPI_SERVICE_NAME, RealAudioAPI(client, config))
    }
}
