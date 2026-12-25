package dev.cued.app.download.native

import android.content.Context
import dev.cued.app.data.db.DownloadJobEntity
import dev.cued.app.data.db.TrackEntity
import dev.cued.app.download.DownloadManager
import dev.cued.app.download.LinkResolver
import dev.cued.core.download.Duplicates
import dev.cued.core.download.Matcher
import dev.cued.core.download.Recording
import dev.cued.core.download.SongNames
import dev.cued.core.share.SourceLinks
import dev.cued.core.share.SourceLinks.LinkType
import dev.cued.core.share.SourceLinks.Platform
import dev.cued.app.util.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The built-in downloader: spotdl's pipeline in Kotlin, no Python.
 *
 *   link or search → metadata (Spotify API / embed page / YouTube) → YouTube
 *   Music search → best match by title, artist and duration → AAC stream →
 *   tags + cover → Music/CUEd.
 *
 * Albums and playlists are expanded into one job per track by [expand] so
 * each shows its own progress and can be retried on its own.
 */
class NativeDownloader(private val context: Context, spotifyClientId: String?, spotifyClientSecret: String?, private val enrichOnline: Boolean = true) {
    private val spotify = SpotifyClient(spotifyClientId, spotifyClientSecret)
    private val youtube = YouTubeSource()
    private val musicBrainz = dev.cued.app.genre.MusicBrainzClient("CUEd/${dev.cued.app.BuildConfig.VERSION_NAME} (https://github.com/ShinobiHanzo/CUEd)")

    /** For collections: the per-track items. Null when [source] is a single track or a search. */
    suspend fun expand(source: String): LinkResolver.Result.Expanded? = withContext(Dispatchers.IO) {
        val link = SourceLinks.parse(source) ?: return@withContext null
        val id = link.id
        when {
            link.platform == Platform.SPOTIFY && link.type == LinkType.ALBUM && id != null -> {
                val c = spotify.album(id)
                val albumArtist = c.tracks.firstOrNull()?.let { it.albumArtist ?: it.artists.firstOrNull() }
                LinkResolver.Result.Expanded(c.tracks.map { item(it) }, "Album \"${c.name}\": ${c.tracks.size} tracks", playlistName = listOfNotNull(albumArtist, c.name).joinToString(" – "))
            }
            link.platform == Platform.SPOTIFY && link.type == LinkType.PLAYLIST && id != null -> {
                val c = spotify.playlist(id)
                LinkResolver.Result.Expanded(c.tracks.map { item(it) }, "Playlist \"${c.name}\": ${c.tracks.size} tracks", playlistName = c.name)
            }
            (link.platform == Platform.YOUTUBE || link.platform == Platform.YOUTUBE_MUSIC) && link.type == LinkType.PLAYLIST -> {
                val ex = org.schabi.newpipe.extractor.ServiceList.YouTube.getPlaylistExtractor(link.url)
                YouTubeGate.watch { ex.fetchPage() }
                val items = ArrayList<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
                var page = ex.initialPage
                items += page.items.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
                var guard = 0
                while (page.hasNextPage() && items.size < 300 && guard++ < 10) { val next = page.nextPage; page = YouTubeGate.watch { ex.getPage(next) }; items += page.items.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>() }
                // No artist: a playlist item only knows its channel, which is not one. The job works it out.
                LinkResolver.Result.Expanded(items.map { LinkResolver.Item(it.url, it.name, null, it.thumbnails.maxByOrNull { th -> th.width }?.url) }, "YouTube playlist \"${ex.name}\": ${items.size} videos", playlistName = ex.name)
            }
            else -> null
        }
    }

    private fun item(t: SpotifyClient.Track) = LinkResolver.Item(
        if (t.id != null) "https://open.spotify.com/track/${t.id}" else "${t.artists.joinToString(", ")} - ${t.title}", t.title, t.artists.joinToString(", "), t.coverUrl,
    )

    /**
     * Downloads one track or the best match for a search. [format] "mp3" transcodes; anything else keeps the m4a stream.
     * [findCopy] is asked once the song is known and before any audio is fetched; the copy it returns ends the job.
     */
    suspend fun download(
        job: DownloadJobEntity, source: String, format: String, onProgress: (Float) -> Unit, onArtwork: (String) -> Unit = {},
        findCopy: suspend (Duplicates.Owned) -> TrackEntity? = { null },
    ): DownloadManager.Outcome = withContext(Dispatchers.IO) {
        DebugLog.i(TAG, "download job #${job.id} source=$source format=$format keys=${spotify.hasKeys}")
        val link = SourceLinks.parse(source)
        val spotifyId = link?.id
        val meta: SpotifyClient.Track?
        val ytUrl: String
        var found: Matcher.Candidate? = null
        when {
            link != null && link.platform == Platform.SPOTIFY && link.type == LinkType.TRACK && spotifyId != null -> {
                meta = spotify.track(spotifyId)
                DebugLog.d(TAG, "spotify meta: ${meta.artists} - ${meta.title} (${meta.durationMs} ms) album=${meta.album}")
                meta.coverUrl?.let(onArtwork)
                onProgress(0.05f)
                ytUrl = findOnYouTube(meta) ?: error("No convincing match on YouTube Music for \"${meta.artists.joinToString(", ")} - ${meta.title}\"")
                DebugLog.d(TAG, "matched -> $ytUrl")
            }
            link != null && (link.platform == Platform.YOUTUBE || link.platform == Platform.YOUTUBE_MUSIC) -> { meta = null; ytUrl = link.url }
            link != null -> error("The built-in downloader takes Spotify and YouTube links or a search; this was ${link.label}")
            else -> {
                meta = null
                val q = source.trim()
                val cands = youtube.search(q)
                val wanted = Matcher.Wanted(q, emptyList(), null)
                val best = Matcher.best(wanted, cands, minScore = 1.0f)?.candidate ?: cands.firstOrNull { !Matcher.isOtherRecording(wanted, it) }
                found = best
                ytUrl = best?.id ?: error("Nothing found on YouTube Music for \"$q\"")
            }
        }
        onProgress(0.1f)
        val (info, stream) = youtube.info(ytUrl, preferM4a = format != "mp3")
        DebugLog.d(TAG, "stream: ${stream.format?.name} ${stream.averageBitrate} kbps for \"${info.name}\" (${info.duration}s)")
        if (meta?.coverUrl == null) info.thumbnails.maxByOrNull { it.width }?.url?.let(onArtwork)
        var ext = youtube.extensionOf(stream)
        val videoId = SourceLinks.parse(ytUrl)?.id ?: ytUrl.substringAfter("v=").substringBefore('&')
        // Title and artist, in order of trust: see SongNames. Then MusicBrainz for whatever is still blank
        // (album, album artist, year, track number, cover).
        val seconds = info.duration.toInt().takeIf { it > 0 }
        val facts = SongNames.Facts(
            videoTitle = info.name, channel = info.uploaderName, spotifyTitle = meta?.title, spotifyArtists = meta?.artists.orEmpty(),
            askedTitle = job.title, askedArtist = job.artist, foundTitle = found?.title, foundArtist = found?.uploader, description = info.description?.content,
        )
        var names = SongNames.pick(facts)
        if (names.from == SongNames.From.CHANNEL || names.from == SongNames.From.NOTHING) {
            // Only the channel is known. The song's own search result, when it has one, names the artist.
            runCatching { youtube.searchResultFor(ytUrl, names.title) }.onFailure { DebugLog.w(TAG, "name search failed", it) }.getOrNull()
                ?.let { names = SongNames.pick(facts.copy(foundTitle = it.title, foundArtist = it.uploader)) }
        }
        DebugLog.d(TAG, "names: ${names.artists} - ${names.title} (from ${names.from}, channel \"${info.uploaderName}\")")
        val sourceLink = if (link?.platform == Platform.SPOTIFY) link.url else ytUrl
        for (l in listOf(sourceLink, ytUrl).distinct()) findCopy(Duplicates.Owned(0L, names.title, names.artists.joinToString(", "), seconds, l))
            ?.let { return@withContext DownloadManager.Outcome.AlreadyHave(it, sourceLink) }
        var title = names.title; var artists = names.artists; var album = meta?.album; var albumArtist = meta?.albumArtist
        var trackNumber = meta?.trackNumber; var year = meta?.year
        val coverUrls = ArrayList<String>()
        meta?.coverUrl?.let { coverUrls += it }
        val missing = album.isNullOrBlank() || year.isNullOrBlank() || (trackNumber ?: 0) == 0
        if (enrichOnline && missing) runCatching { musicBrainz.lookup(artists.first(), title, seconds) }
            .onFailure { DebugLog.w(TAG, "MusicBrainz lookup failed", it) }.getOrNull()?.let { r ->
                DebugLog.d(TAG, "MusicBrainz: ${r.artist} - ${r.title} on ${r.album?.let { "\"$it\"" } ?: "no album that fits"} (${r.year}, #${r.trackNo}, score ${r.score})")
                if (SongNames.mayCorrect(names, seconds, r.title, r.lengthMs)) { title = r.title; artists = Recording.splitArtists(r.artist).ifEmpty { artists } }
                if (album.isNullOrBlank()) { album = r.album; if (albumArtist.isNullOrBlank()) albumArtist = r.albumArtist }
                if (year.isNullOrBlank() && r.year > 0) year = r.year.toString()
                if ((trackNumber ?: 0) == 0 && r.trackNo > 0) trackNumber = r.trackNo
                coverUrls += r.coverUrls
            }
        coverUrls += CoverFinder.youtubeCandidates(videoId)
        val cover = CoverFinder.fetchFirst(coverUrls)
        if (cover == null) DebugLog.w(TAG, "no cover found among ${coverUrls.size} candidates")
        val tmp = File(context.cacheDir, "dl").apply { mkdirs() }.let { File(it, "${System.currentTimeMillis()}.$ext") }
        var fileToImport = tmp
        val mp3 = if (format == "mp3") File(tmp.parentFile, tmp.nameWithoutExtension + ".mp3") else null
        // m4a wanted but YouTube only had Opus/WebM: decode and re-encode to AAC so the result is a real m4a.
        val aac = if (format != "mp3" && ext != "m4a") File(tmp.parentFile, tmp.nameWithoutExtension + ".aac.m4a") else null
        try {
            youtube.download(stream, tmp) { p -> onProgress(0.1f + (if (mp3 != null) 0.4f else 0.8f) * p) }
            DebugLog.d(TAG, "downloaded ${tmp.length()} bytes")
            if (mp3 != null) {
                Mp3Encoder.encode(tmp, mp3) { p -> onProgress(0.5f + 0.4f * p) }
                DebugLog.d(TAG, "mp3 ${mp3.length()} bytes")
                fileToImport = mp3; ext = "mp3"
            } else if (aac != null) {
                val wav = File(tmp.parentFile, tmp.nameWithoutExtension + ".wav")
                try {
                    Mp3Encoder.decodeToWav(tmp, wav) { p -> onProgress(0.5f + 0.2f * p) }
                    AacEncoder.encode(wav, aac) { p -> onProgress(0.7f + 0.2f * p) }
                } finally { wav.delete() }
                DebugLog.d(TAG, "transcoded $ext → aac: ${aac.length()} bytes")
                fileToImport = aac; ext = "m4a"
            } else if (ext == "m4a" && dev.cued.core.tag.Mp4Tags.isFragmented(tmp)) {
                // YouTube's m4a is a DASH fragment stream; store a plain MP4 so every player and tagger can read it.
                val plain = File(tmp.parentFile, tmp.nameWithoutExtension + ".plain.m4a")
                dev.cued.app.tagging.Remux.toPlainMp4(tmp, plain)
                tmp.delete(); plain.renameTo(tmp)
                DebugLog.d(TAG, "remuxed to plain mp4: ${tmp.length()} bytes")
            }
            if (ext == "m4a" || ext == "mp3") runCatching {
                Tagger.write(fileToImport, Tagger.Meta(
                    title = title, artists = artists, album = album, albumArtist = albumArtist,
                    trackNumber = trackNumber, year = year, genres = meta?.genres.orEmpty(),
                    coverUrl = null, cover = cover, lyrics = null,
                    comment = sourceLink,
                ))
            }.onFailure { DebugLog.w(TAG, "tagging failed (file kept untagged)", it) }
            var tagNote = ""
            if (ext == "m4a" || ext == "mp3") {
                val v = Tagger.verify(fileToImport)
                if (v.contains("NONE") || v.contains("failed")) DebugLog.w(TAG, v) else DebugLog.i(TAG, v)
                tagNote = when {
                    v.contains("failed") -> " · tags unreadable"
                    v.contains("title=-") -> " · tags missing"
                    v.contains("cover=NONE") -> " · no cover"
                    else -> " · tags ✓ cover ✓"
                }
            }
            // Never import something the phone cannot play.
            val probe = Tagger.probe(fileToImport)
            if (!probe.first) error("The downloaded file isn't playable (${probe.second}); nothing was added to the library")
            onProgress(0.95f)
            val name = safe("${artists.joinToString(", ")} - $title") + ".$ext"
            val (uri, id) = DownloadManager.createPendingAudio(context, name, when (ext) { "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; else -> youtube.mimeOf(stream) })
            try {
                context.contentResolver.openOutputStream(uri)!!.use { out -> fileToImport.inputStream().use { it.copyTo(out) } }
            } catch (e: Exception) { context.contentResolver.delete(uri, null, null); throw e }
            DownloadManager.finishPending(context, uri)
            onProgress(1f)
            DownloadManager.Outcome.Done(
                listOf(id), "${artists.first()} - $title · from YouTube Music" + (if (meta != null) " (Spotify metadata)" else "") + tagNote,
                genresByMediaStoreId = mapOf(id to meta?.genres.orEmpty()),
                metaByMediaStoreId = mapOf(id to DownloadManager.KnownMeta(title, artists.joinToString(", "), album, albumArtist ?: artists.firstOrNull(), trackNumber ?: 0, year?.take(4)?.toIntOrNull() ?: 0)),
                sourceLink = sourceLink,
            )
        } finally { tmp.delete(); mp3?.delete(); aac?.delete() }
    }

    /**
     * Station listening: fetch one entry into [base] (extension added) without
     * touching the library. Same source resolution as [download], no
     * transcoding; covers and basic tags are written when the file allows it.
     */
    suspend fun fetchTemp(t: dev.cued.core.station.StationTrack, base: File, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val source = t.source
        val link = SourceLinks.parse(source)
        val ytUrl: String = when {
            link != null && link.platform == Platform.SPOTIFY && link.type == LinkType.TRACK && link.id != null -> {
                val meta = runCatching { spotify.track(link.id!!) }.getOrNull()
                (meta?.let { findOnYouTube(it) }) ?: searchBest("${t.artist} ${t.title}")
            }
            link != null && (link.platform == Platform.YOUTUBE || link.platform == Platform.YOUTUBE_MUSIC) -> link.url
            else -> searchBest(if (link != null) "${t.artist} ${t.title}" else source)
        }
        onProgress(0.05f)
        val (info, stream) = youtube.info(ytUrl, preferM4a = true)
        val ext = youtube.extensionOf(stream)
        val file = File(base.parentFile, base.name + "." + ext)
        youtube.download(stream, file) { p -> onProgress(0.05f + 0.85f * p) }
        if (ext == "m4a" && dev.cued.core.tag.Mp4Tags.isFragmented(file)) {
            val plain = File(file.parentFile, file.nameWithoutExtension + ".plain.m4a")
            dev.cued.app.tagging.Remux.toPlainMp4(file, plain)
            file.delete(); plain.renameTo(file)
        }
        if (ext == "m4a" || ext == "mp3") runCatching {
            val videoId = SourceLinks.parse(ytUrl)?.id ?: ytUrl.substringAfter("v=").substringBefore('&')
            val cover = CoverFinder.fetchFirst(listOfNotNull(t.cover) + CoverFinder.youtubeCandidates(videoId))
            Tagger.write(file, Tagger.Meta(title = t.title, artists = listOf(t.artist), album = t.album.ifBlank { null }, albumArtist = null, trackNumber = null, year = null, genres = emptyList(), coverUrl = null, cover = cover, lyrics = null, comment = t.link))
        }.onFailure { DebugLog.w(TAG, "station tag failed (file kept)", it) }
        onProgress(1f)
        DebugLog.d(TAG, "station fetch: ${info.name} -> ${file.name} (${file.length()} bytes)")
        file
    }

    private fun searchBest(q: String): String {
        val cands = youtube.search(q)
        val wanted = Matcher.Wanted(q, emptyList(), null)
        val best = Matcher.best(wanted, cands, minScore = 1.0f)?.candidate ?: cands.firstOrNull { !Matcher.isOtherRecording(wanted, it) }
        return best?.id ?: error("Nothing found on YouTube Music for \"$q\"")
    }

    /** Quick health check: search + stream probe, no download. */
    suspend fun selfTest(): String = withContext(Dispatchers.IO) {
        val out = StringBuilder()
        runCatching {
            val cands = youtube.search("daft punk around the world")
            out.append("search: ${cands.size} results\n")
            cands.take(3).forEach { out.append("  ${it.title} · ${it.uploader} · ${it.durationSec}s\n") }
            val best = Matcher.best(Matcher.Wanted("Around the World", listOf("Daft Punk"), 429), cands)
            out.append("match: ${best?.candidate?.title ?: "none"} (score ${"%.1f".format(best?.score ?: 0f)})\n")
            best?.let { val (_, s) = youtube.info(it.candidate.id, fresh = true); out.append("stream: ${s.format?.name} ${s.averageBitrate} kbps · url ok\n") }
            runCatching { spotify.track("0DiWol3AO6WpXZgp0goxAV") }.onSuccess { out.append("spotify embed: ${it.artists} - ${it.title}\n") }.onFailure { out.append("spotify embed: FAILED ${it.message}\n") }
            out.append("OK")
        }.onFailure { out.append("FAILED: ${it}\n${it.stackTrace.take(6).joinToString("\n")}"); DebugLog.e(TAG, "self-test failed", it) }
        DebugLog.i(TAG, "self-test:\n$out")
        out.toString()
    }

    private fun findOnYouTube(t: SpotifyClient.Track): String? {
        val artist = t.artists.firstOrNull().orEmpty()
        val wanted = Matcher.Wanted(t.title, t.artists, t.durationMs?.let { (it / 1000).toInt() })
        for (q in listOf("$artist - ${t.title}", "${t.artists.joinToString(" ")} ${t.title}", t.title)) {
            val cands = runCatching { youtube.search(q) }.onFailure { DebugLog.w(TAG, "search failed for \"$q\"", it) }.getOrDefault(emptyList())
            val ranked = Matcher.rank(wanted, cands)
            DebugLog.d(TAG, "search \"$q\": " + ranked.take(3).joinToString(" | ") { "${it.candidate.title} [${"%.1f".format(it.score)}]" })
            ranked.firstOrNull { !it.otherRecording }?.takeIf { it.score >= 2.5f }?.let { return it.candidate.id }
        }
        return null
    }

    companion object { private const val TAG = "native" }

    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim().take(120)
}
