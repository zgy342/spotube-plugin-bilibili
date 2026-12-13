package me.dsh.bilibili.audio

import kotlinx.coroutines.delay
import me.dsh.bilibili.bili.BiliClient
import me.dsh.bilibili.bili.BiliConfig
import me.dsh.bilibili.bili.DashAudioItem
import me.dsh.bilibili.bili.encodeQueryValue
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioAPI
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioFormat
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioQuality
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioSource
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioStream
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack

/**
 * Audio-only plugin: Spotify (or any metadata provider) keeps owning search,
 * playlists and library; this class only resolves a track to a Bilibili stream.
 *
 * v0.4.0 returns `AudioSource.Streamed` straight from stage 1, so playback does not
 * depend on the host calling stage 2 (which some builds appear not to do).
 */
class RealAudioAPI(
    private val client: BiliClient,
    private val config: BiliConfig,
) : AudioAPI {

    /**
     * Remembers a bvid's playable URL for the session, so scrubbing the progress bar
     * does not trigger another `playurl` round trip (and another chance of hitting
     * only upos nodes).
     */
    private val playableCache = mutableMapOf<String, List<AudioStream>>()

    override val supportedQualities: List<AudioFormat> = listOf(
        AudioFormat(
            codec = "aac",
            container = "mp4",
            qualities = listOf(
                AudioQuality.Lossy(64_000),
                AudioQuality.Lossy(132_000),
                AudioQuality.Lossy(192_000),
            ),
        ),
    )

    // ------------------------------------------------------------ stage 1: match + stream

    override suspend fun getStreamsByTrack(track: MetadataTrack): List<AudioSource> {
        val artist = track.artists.firstOrNull()?.name
        val keyword = buildString {
            append(track.title)
            if (!artist.isNullOrBlank()) {
                append(' ')
                append(artist)
            }
        }

        val items = client.search(keyword)
        if (items.isEmpty()) return emptyList()

        val scored = items
            .map { it to scoreCandidate(it, track.title, artist, track.durationMs) }
            .filter { it.second > 0.0 }
            .sortedByDescending { it.second }
            .take(MAX_CANDIDATES)

        val out = mutableListOf<AudioSource>()

        for ((index, pair) in scored.withIndex()) {
            val item = pair.first
            val score = pair.second
            val bvid = item.bvid?.takeIf { it.isNotBlank() } ?: continue
            val title = stripTags(item.title) ?: track.title
            val confidence = (score / 100.0).coerceIn(0.05, 1.0).toFloat()
            val thumbs = track.thumbnails.orEmpty()
            val uri = "https://www.bilibili.com/video/$bvid"

            // Resolve inline for the best candidate only (keeps latency down for the
            // alternatives) and hand back a ready-to-play Streamed source.
            if (index == 0) {
                val streams = runCatching { buildStreams(bvid) }.getOrElse { emptyList() }
                if (streams.isNotEmpty()) {
                    out += AudioSource.Streamed(
                        id = bvid,
                        title = title,
                        artist = item.author ?: artist,
                        album = track.album?.title,
                        thumbnails = thumbs,
                        externalUri = uri,
                        confidence = confidence,
                        streams = streams,
                    )
                    continue
                }
            }

            out += AudioSource.Basic(
                id = bvid,
                title = title,
                artist = item.author ?: artist,
                album = track.album?.title,
                thumbnails = thumbs,
                externalUri = uri,
                confidence = confidence,
            )
        }

        return out
    }

    // ------------------------------------------------------------ stage 2 (fallback path)

    override suspend fun getStreamsOfAudioSource(source: AudioSource.Basic): List<AudioSource.Streamed> {
        val streams = buildStreams(source.id)
        if (streams.isEmpty()) {
            throw IllegalStateException("Bilibili: no playable stream for ${source.id}")
        }
        return listOf(
            AudioSource.Streamed(
                id = source.id,
                title = source.title,
                artist = source.artist,
                album = source.album,
                thumbnails = source.thumbnails,
                externalUri = source.externalUri,
                confidence = source.confidence,
                streams = streams,
            ),
        )
    }

    override suspend fun search(query: String): List<AudioSource> {
        if (query.isBlank()) return emptyList()
        return client.search(query).take(MAX_CANDIDATES).mapNotNull { item ->
            val bvid = item.bvid?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AudioSource.Basic(
                id = bvid,
                title = stripTags(item.title) ?: bvid,
                artist = item.author,
                album = null,
                thumbnails = emptyList(),
                externalUri = "https://www.bilibili.com/video/$bvid",
                confidence = 0.5f,
            )
        }
    }

    // ------------------------------------------------------------ stream ladder

    private suspend fun buildStreams(bvid: String): List<AudioStream> {
        playableCache[bvid]?.let { return it }
        val built = buildStreamsUncached(bvid)
        if (built.isNotEmpty()) playableCache[bvid] = built
        return built
    }

    private suspend fun buildStreamsUncached(bvid: String): List<AudioStream> {
        // ---- Tier 1: relay -----------------------------------------------------
        // Unchanged: exactly one playurl round trip, because a relay can fetch any
        // node (it supplies the Referer + browser UA the player cannot).
        if (config.hasRelay() && client.pingRelay(config.healthUrl())) {
            val audios = client.resolveAudio(bvid)
            val relayed = mutableListOf<AudioStream>()
            for (audio in audios) {
                val url = client.preferPlayableOrder(audio.allUrls()).firstOrNull() ?: continue
                relayed += AudioStream.Lossy(
                    url = config.relayTarget(url),
                    codec = "aac",
                    container = "mp4",
                    protocol = StreamProtocol.PROGRESSIVE,
                    bitrate = bitrateOf(audio),
                )
            }
            if (relayed.isEmpty()) {
                client.durlUrl(bvid)?.let { durl ->
                    relayed += AudioStream.Lossy(
                        url = config.relayTarget(durl),
                        codec = "aac",
                        container = "mp4",
                        protocol = StreamProtocol.PROGRESSIVE,
                        bitrate = 96_000,
                    )
                }
            }
            if (relayed.isNotEmpty()) {
                return relayed.sortedByDescending { (it as? AudioStream.Lossy)?.bitrate ?: 0 }
            }
        }

        // ---- Tier 2: direct (no relay) ------------------------------------------
        // Only PCDN nodes survive without headers, and Bilibili hands them out at
        // random — roughly one playurl call in five includes one. Desktop players
        // (VLC) are rejected on every upos host, so retry a few times with backoff
        // before giving up.
        repeat(DIRECT_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_BACKOFF_MS[attempt - 1])

            val audios = client.resolveAudio(bvid)
            val pcdn = mutableListOf<AudioStream>()
            for (audio in audios) {
                val url = client.pcdnUrls(audio.allUrls()).firstOrNull() ?: continue
                pcdn += AudioStream.Lossy(
                    url = url,
                    codec = "aac",
                    container = "mp4",
                    protocol = StreamProtocol.PROGRESSIVE,
                    bitrate = bitrateOf(audio),
                )
            }
            if (pcdn.isNotEmpty()) {
                return pcdn.sortedByDescending { (it as? AudioStream.Lossy)?.bitrate ?: 0 }
            }
        }

        // ---- Tier 3: html5 progressive mp4 (muxed) ------------------------------
        // Android/iOS players accept it; desktop VLC does not. Still worth returning
        // because the same plugin ships to every platform.
        client.durlUrl(bvid)?.let { durl ->
            return listOf(
                AudioStream.Lossy(
                    url = durl,
                    codec = "aac",
                    container = "mp4",
                    protocol = StreamProtocol.PROGRESSIVE,
                    bitrate = 96_000,
                ),
            )
        }

        // ---- Tier 4: give up with an actionable message -------------------------
        // Previously this returned an empty list, which surfaced as silent silence.
        throw IllegalStateException(
            "Bilibili: ${bvid} 的音频节点全部被 CDN 拒绝（B 站只封播放器 UA）。" +
                "桌面端请在插件设置里配置中转；手机端可忽略此提示。"
        )
    }
    private fun bitrateOf(audio: DashAudioItem): Int = when (audio.id) {
        30216 -> 64_000
        30232 -> 132_000
        30280 -> 192_000
        30250 -> 256_000
        30251 -> 320_000
        else -> audio.bandwidth.toInt().takeIf { it > 0 } ?: 132_000
    }

    private fun stripTags(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw.replace(Regex("<[^>]*>"), "")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { null }
    }

    private companion object {
        const val MAX_CANDIDATES = 4

        /**
         * Direct mode only. Bilibili hands out PCDN nodes (the only hosts that accept
         * a player's User-Agent) at random, so a single `playurl` call often returns
         * upos-only URLs that VLC cannot fetch. Retry with a short backoff.
         */
        const val DIRECT_ATTEMPTS = 3
        val RETRY_BACKOFF_MS = longArrayOf(0L, 250L, 600L)
    }
}
