package me.dsh.bilibili

import app.cash.zipline.Zipline
import kotlin.js.ExperimentalJsExport
import kotlin.js.JsExport
import me.dsh.bilibili.audio.RealAudioAPI
import me.dsh.bilibili.bili.BiliClient
import me.dsh.bilibili.core.RealCoreAPI
import org.spotube.plugin_interfaces.core.runPluginInitialized
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI_SERVICE_NAME
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioAPI
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioAPI_SERVICE_NAME
import org.spotube.plugin_interfaces.plugin_apis.core.CoreAPI
import org.spotube.plugin_interfaces.plugin_apis.core.CoreAPI_SERVICE_NAME

private val zipline by lazy { Zipline.get() }

@OptIn(ExperimentalJsExport::class)
@JsExport
fun main() {
    runPluginInitialized {
        // Only HttpClientAPI is taken, matching the known-good audio plugins.
        val httpClient = zipline.take<HttpClientAPI>(HttpClientAPI_SERVICE_NAME)
        val client = BiliClient(httpClient)

        zipline.bind<CoreAPI>(CoreAPI_SERVICE_NAME, RealCoreAPI(httpClient))
        zipline.bind<AudioAPI>(AudioAPI_SERVICE_NAME, RealAudioAPI(client))
    }
}
