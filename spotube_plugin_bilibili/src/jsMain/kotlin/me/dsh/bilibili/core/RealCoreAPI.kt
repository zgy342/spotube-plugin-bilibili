package me.dsh.bilibili.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.swiftzer.semver.SemVer
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI
import org.spotube.plugin_interfaces.host_apis.HttpMethod
import org.spotube.plugin_interfaces.plugin_apis.core.CoreAPI
import org.spotube.plugin_interfaces.plugin_apis.core.PluginUpdateInfo

/**
 * No authentication: the anonymous Bilibili endpoints already serve the audio we
 * need, so there is nothing to sign into.
 */
class RealCoreAPI(
    private val http: HttpClientAPI,
) : CoreAPI {
    private val loggedIn = MutableStateFlow(false)

    override val requiresAuthentication: Boolean = false
    override val loggedInFlow: StateFlow<Boolean> = loggedIn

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

        Audio source plugin: playlists, search and library stay on Spotify (or any
        other metadata provider), playback is resolved to Bilibili.

        ## How it works
        1. Your metadata provider gives the plugin a track (title + artist + duration).
        2. The plugin searches Bilibili and scores candidates by duration, title,
           uploader and popularity; covers, live clips and compilations lose points.
        3. The chosen video is resolved to an audio stream.

        ## Playback notes
        - No Bilibili account needed.
        - Bilibili's CDN rejects VLC's User-Agent, so on desktop the plugin prefers
          PCDN nodes and, when a local relay is running on 127.0.0.1:8791, routes
          through it to get full 192k DASH audio.
        - Android and iOS players send a User-Agent Bilibili accepts, so no relay is
          needed there.

        Version: ${currentVersion}
    """.trimIndent()

    override suspend fun login() {
        loggedIn.value = false
    }

    override suspend fun logout() {
        loggedIn.value = false
    }

    private companion object {
        /** Set to "your-github-name/spotube-plugin-bilibili" to enable update checks. */
        const val GITHUB_REPO = "zgy342/spotube-plugin-bilibili"
    }
}
