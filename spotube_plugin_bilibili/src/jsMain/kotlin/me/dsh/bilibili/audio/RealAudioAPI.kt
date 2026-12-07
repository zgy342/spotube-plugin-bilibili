package me.dsh.bilibili.audio

import me.dsh.bilibili.bili.BiliClient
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
) : AudioAPI {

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
        val audios = client.resolveAudio(bvid)

        // Optional relay: only desktop (VLC) needs it, and only when it is actually
        // running — Android/iOS players send a UA that Bilibili accepts, so the
        // same .smplug stays relay-free on those platforms.
        if (RELAY_BASE.isNotEmpty() && client.pingRelay(RELAY_HEALTH)) {
            val relayed = mutableListOf<AudioStream>()
            for (audio in audios) {
                val url = client.preferPlayableOrder(audio.allUrls()).firstOrNull() ?: continue
                relayed += AudioStream.Lossy(
                    url = relay(url),
                    codec = "aac",
                    container = "mp4",
                    protocol = StreamProtocol.PROGRESSIVE,
                    bitrate = bitrateOf(audio),
                )
            }
            if (relayed.isEmpty()) {
                client.durlUrl(bvid)?.let { durl ->
                    relayed += AudioStream.Lossy(
                        url = relay(durl),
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

        // No relay: only PCDN nodes survive without headers, and their hostname tells
        // us so — no probing needed. This keeps per-track cost at 3-4 HTTP calls.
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

        // html5 progressive mp4: audio+video muxed. Android/iOS players accept it.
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

        // Last resort: best DASH url, unverified.
        audios.firstOrNull()?.let { audio ->
            client.preferPlayableOrder(audio.allUrls()).firstOrNull()?.let { url ->
                return listOf(
                    AudioStream.Lossy(
                        url = url,
                        codec = "aac",
                        container = "mp4",
                        protocol = StreamProtocol.PROGRESSIVE,
                        bitrate = bitrateOf(audio),
                    ),
                )
            }
        }
        return emptyList()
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

    private fun relay(upstream: String): String = RELAY_BASE + encodeQueryValue(upstream)

    private companion object {
        const val MAX_CANDIDATES = 4

        /**
         * Local relay (relay/bili-relay.ps1) that re-adds `User-Agent: Chrome` and
         * `Referer: https://www.bilibili.com/` — the two headers Bilibili's CDN
         * demands and that neither VLC nor Spotube's StreamProxy provides.
         * Empty string disables the relay (direct URLs only).
         */
        const val RELAY_BASE = "http://127.0.0.1:8791/p?u="
        const val RELAY_HEALTH = "http://127.0.0.1:8791/health"
    }
}
