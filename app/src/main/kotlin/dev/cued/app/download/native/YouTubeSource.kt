package dev.cued.app.download.native

import dev.cued.core.download.Matcher
import dev.cued.core.share.SourceLinks
import dev.cued.app.util.DebugLog
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube Music search and audio download through NewPipeExtractor, the
 * same library the NewPipe app uses. No API key. Picks the best AAC (m4a)
 * stream so no transcoding is needed.
 */
class YouTubeSource {
    init { ensureInit() }

    data class Described(val title: String, val uploader: String?, val durationSec: Int?, val description: String?)
    data class Found(val url: String, val title: String, val uploader: String, val durationSec: Int?, val thumbnailUrl: String?)

    fun search(query: String, limit: Int = 8): List<Matcher.Candidate> {
        val extractor = ServiceList.YouTube.getSearchExtractor(query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        YouTubeGate.watch { extractor.fetchPage() }
        return extractor.initialPage.items.filterIsInstance<StreamInfoItem>().take(limit).map {
            Matcher.Candidate(it.url, it.name, it.uploaderName ?: "", it.duration.toInt().takeIf { d -> d > 0 })
        }
    }

    /** [preferM4a]: pick an AAC stream when one exists (no transcode needed for m4a output); otherwise the best bitrate wins. */
    fun info(url: String, preferM4a: Boolean = true, fresh: Boolean = false): Pair<StreamInfo, AudioStream> {
        val info = video(url, fresh)
        val audio = info.audioStreams
            .filter { it.isUrl && it.content.isNotBlank() }
            .sortedWith(compareByDescending<AudioStream> { preferM4a && it.format == org.schabi.newpipe.extractor.MediaFormat.M4A }.thenByDescending { it.averageBitrate })
            .firstOrNull() ?: error("No downloadable audio stream for $url")
        DebugLog.d("yt", "audio streams: " + info.audioStreams.joinToString { "${it.format?.suffix ?: "?"}@${it.averageBitrate}" } + " → ${audio.format?.suffix}@${audio.averageBitrate}")
        return info to audio
    }

    /**
     * The video page, remembered for a while: playing a song from the feed and downloading it, or
     * reading its credits, is one question to YouTube instead of several.
     */
    private fun video(url: String, fresh: Boolean = false): StreamInfo {
        val key = SourceLinks.trackKey(url) ?: url
        val now = System.currentTimeMillis()
        if (!fresh) synchronized(recent) { recent[key]?.takeIf { now - it.first in 0 until RECENT_MS }?.let { return it.second } }
        val info = YouTubeGate.video { StreamInfo.getInfo(ServiceList.YouTube, url) }
        synchronized(recent) { recent.remove(key); recent[key] = now to info; if (recent.size > 20) recent.remove(recent.keys.first()) }
        return info
    }

    /** What YouTube says about a video, without picking a stream: enough to work out whose song it is. */
    fun describe(url: String): Described {
        val info = video(url)
        return Described(info.name, info.uploaderName, info.duration.toInt().takeIf { it > 0 }, info.description?.content)
    }

    /**
     * The YouTube Music search result for this very video, if the search returns it.
     * Results carry the song's artist, where the video page only has the channel.
     */
    fun searchResultFor(url: String, title: String): Matcher.Candidate? {
        val key = SourceLinks.trackKey(url) ?: return null
        return search(title).firstOrNull { SourceLinks.trackKey(it.id) == key }
    }

    fun found(url: String): Found {
        val (info, _) = info(url)
        return Found(url, info.name, info.uploaderName ?: "", info.duration.toInt().takeIf { it > 0 }, info.thumbnails.maxByOrNull { it.width }?.url)
    }

    /**
     * Extension for the chosen stream's container, from the extractor's own
     * suffix. (An earlier version compared the human-readable name "WebM Opus"
     * against "WEBMA_OPUS", never matched, and saved Opus streams as .m4a.)
     */
    fun extensionOf(stream: AudioStream): String = stream.format?.suffix?.lowercase()?.takeIf { it.isNotBlank() } ?: "bin"
    fun mimeOf(stream: AudioStream): String = stream.format?.mimeType ?: "application/octet-stream"

    /** Downloads in ranged chunks (YouTube throttles single long reads). */
    fun download(stream: AudioStream, dest: File, onProgress: (Float) -> Unit) {
        val url = stream.content
        var total = -1L
        RandomAccessFile(dest, "rw").use { out ->
            out.setLength(0)
            var offset = 0L
            while (true) {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000; conn.readTimeout = 60_000
                conn.setRequestProperty("User-Agent", NewPipeHttp.USER_AGENT)
                conn.setRequestProperty("Range", "bytes=$offset-${offset + CHUNK - 1}")
                try {
                    val code = conn.responseCode
                    if (code == 416) break
                    if (code != 206 && code != 200) {
                        synchronized(recent) { recent.clear() } // the remembered address may have expired: a retry asks again
                        error("HTTP $code from YouTube")
                    }
                    if (total < 0) {
                        total = conn.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: conn.contentLengthLong.takeIf { code == 200 } ?: -1L
                    }
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    conn.inputStream.use { inp ->
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); got += n
                            if (total > 0) onProgress(((offset + got).toFloat() / total).coerceIn(0f, 0.95f))
                        }
                    }
                    offset += got
                    if (code == 200 || got == 0L || (total > 0 && offset >= total)) break
                } finally { conn.disconnect() }
            }
        }
        check(dest.length() > 100_000) { "Download too small (${dest.length()} bytes); YouTube may have changed something. Try again later or update CUEd." }
    }

    companion object {
        private const val CHUNK = 8L * 1024 * 1024
        /** Well under the six hours or so that a stream address lives. */
        private const val RECENT_MS = 30 * 60_000L
        private val recent = LinkedHashMap<String, Pair<Long, StreamInfo>>()
        @Volatile private var inited = false
        @Synchronized fun ensureInit() {
            if (!inited) { NewPipe.init(NewPipeHttp(), Localization("en", "US"), ContentCountry("US")); inited = true }
        }
        fun isYouTube(url: String) = url.contains("youtube.com/") || url.contains("youtu.be/")
    }
}
