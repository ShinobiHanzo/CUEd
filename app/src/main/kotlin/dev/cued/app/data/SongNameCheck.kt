package dev.cued.app.data

import androidx.room.withTransaction
import dev.cued.app.BuildConfig
import dev.cued.app.Graph
import dev.cued.app.data.db.PlaylistTrackEntity
import dev.cued.app.data.db.TrackEntity
import dev.cued.app.download.DownloadManager
import dev.cued.app.download.DownloadManager.Companion.asOwned
import dev.cued.app.download.native.Tagger
import dev.cued.app.download.native.YouTubeBlocked
import dev.cued.app.download.native.YouTubeSource
import dev.cued.app.tagging.TrackFile
import dev.cued.app.util.DebugLog
import dev.cued.core.download.Duplicates
import dev.cued.core.download.NameAudit
import dev.cued.core.download.Recording
import dev.cued.core.download.SongNames
import dev.cued.core.share.SourceLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "Check song names": finds downloads that were saved under a channel's name
 * and songs that were saved twice. [check] works offline, from the download
 * list, the track lists of followed artists and the links inside the files;
 * [lookUp] asks YouTube about the rest. Nothing changes until [rename] or
 * [remove] is called for something the user ticked.
 */
class SongNameCheck(private val graph: Graph) {
    private val db get() = graph.db
    private val files = TrackFile(graph.app, "CUEd/${BuildConfig.VERSION_NAME} (https://github.com/ShinobiHanzo/CUEd)")

    data class Rename(val track: TrackEntity, val title: String, val artist: String)
    data class Copies(val keep: TrackEntity, val extra: List<TrackEntity>)
    data class Report(val renames: List<Rename>, val copies: List<Copies>, val lookUp: List<TrackEntity>)

    /** [found] are the answers of earlier lookups; [asked] the songs already looked up, answered or not. */
    suspend fun check(found: List<NameAudit.Fix> = emptyList(), asked: Set<Long> = emptySet()): Report = withContext(Dispatchers.IO) {
        val tracks = db.tracks().all().filter { it.path == null || File(it.path).exists() }
        val byId = tracks.associateBy { it.id }
        val songs = tracks.map { t -> t.asOwned(t.sourceLink ?: if (t.path?.contains("/${DownloadManager.RELATIVE_DIR}/") == true) files.storedLink(t) else null) }
        val jobs = db.downloads().done().map { j ->
            val during = (j.createdAt - 2_000L)..((j.finishedAt ?: j.createdAt) + 60_000L)
            NameAudit.Asked(j.source, j.title, j.artist, tracks.filter { it.addedAt in during }.mapTo(HashSet()) { it.id },
                fromPlaylist = j.playlistId != null && YouTubeSource.isYouTube(j.source))
        }
        val listed = db.feed().allTracks().map { NameAudit.Listed(it.title, it.artist, (it.durationMs / 1000).toInt().takeIf { s -> s > 0 }) }
        val offline = NameAudit.fixes(songs, jobs, listed)
        val known = offline.mapTo(HashSet()) { it.id }
        val fixes = offline + found.filter { f -> f.id !in known && byId[f.id]?.let { !Recording.sameArtist(it.artist, f.artist) } == true }
        val fixById = fixes.associateBy { it.id }
        // Two copies under one wrong name only show as copies once the name is right.
        val named = songs.map { s -> fixById[s.id]?.let { s.copy(title = it.title, artist = it.artist) } ?: s }
        val copies = Duplicates.groups(named).map { group ->
            val rows = group.map { byId.getValue(it.id) }
            val keep = Duplicates.keep(rows.map { Duplicates.History(it.id, it.playCount, it.favourite, db.playlists().rowsOf(it.id).size, it.sourceLink != null, it.addedAt) })
            Copies(byId.getValue(keep), rows.filter { it.id != keep })
        }
        Report(
            fixes.mapNotNull { f -> byId[f.id]?.let { Rename(it, f.title, f.artist) } }, copies,
            NameAudit.worthLookup(songs, fixById.keys + asked).mapNotNull { byId[it.id] },
        )
    }

    /** What YouTube says about [track]'s artist, when that differs from the saved one; null when it agrees or does not know. */
    suspend fun lookUp(track: TrackEntity): NameAudit.Fix? = withContext(Dispatchers.IO) {
        val yt = YouTubeSource()
        val seconds = (track.durationMs / 1000).toInt()
        val link = (track.sourceLink ?: files.storedLink(track))?.takeIf { SourceLinks.trackKey(it)?.startsWith("yt:") == true }
        val artists = if (link != null) {
            val v = yt.describe(link)
            val facts = SongNames.Facts(videoTitle = v.title, channel = v.uploader, description = v.description)
            SongNames.creditedArtists(v.description).ifEmpty {
                val result = yt.searchResultFor(link, SongNames.pick(facts).title)
                SongNames.pick(facts.copy(foundTitle = result?.title, foundArtist = result?.uploader)).takeIf { it.from == SongNames.From.SEARCH_RESULT }?.artists.orEmpty()
            }
        } else {
            // No link left: only an answer when every result with this title and length names one artist.
            yt.search(track.title).filter { Recording.titleKey(it.title) == Recording.titleKey(track.title) && Recording.sameLength(it.durationSec, seconds) && !SongNames.isGeneric(it.uploader) }
                .distinctBy { Recording.key(it.uploader) }.singleOrNull()?.let { Recording.splitArtists(it.uploader) }.orEmpty()
        }
        delay(300) // a long list must not look like a flood to YouTube
        val artist = artists.filterNot { SongNames.isGeneric(it) }.joinToString(", ")
        if (artist.isBlank() || Recording.sameArtist(artist, track.artist)) null else NameAudit.Fix(track.id, track.title, artist)
    }

    /** Writes the right name into the file, then the library. The file's other tags, cover and link stay. */
    suspend fun rename(r: Rename): TrackFile.WriteResult = withContext(Dispatchers.IO) {
        val t = db.tracks().byId(r.track.id) ?: return@withContext TrackFile.WriteResult.Failed("The song is no longer in the library")
        val inFile = files.read(android.net.Uri.parse(t.uri))
        val artists = Recording.splitArtists(r.artist)
        val lead = artists.firstOrNull() ?: r.artist
        // The album artist was the same wrong guess; one that names somebody else (a compilation) stays.
        val albumArtist = (inFile?.albumArtist ?: t.albumArtist)?.takeIf { it.isNotBlank() && !Recording.sameArtist(it, t.artist) } ?: lead
        val link = t.sourceLink ?: files.storedLink(t)
        val result = files.write(t, Tagger.Meta(
            title = r.title, artists = artists, album = inFile?.album, albumArtist = albumArtist, trackNumber = inFile?.trackNo?.takeIf { it > 0 },
            year = inFile?.year?.takeIf { it > 0 }?.toString(), genres = db.tracks().genresOf(t.id), coverUrl = null, lyrics = null, comment = link,
        ))
        // Only after the file took it: a library row that disagrees with its file is undone by the next scan.
        if (result is TrackFile.WriteResult.Done) graph.library.updateDetails(t.id, r.title, r.artist, t.album, albumArtist, t.trackNo, t.year, link)
        DebugLog.i(TAG, "rename #${t.id} ${t.artist} - ${t.title} → ${r.artist} - ${r.title}: $result")
        result
    }

    /** One question for all of [tracks] instead of one each, for files CUEd no longer owns (after a reinstall); null before Android 11. */
    fun writeConsent(tracks: List<TrackEntity>): android.content.IntentSender? =
        if (android.os.Build.VERSION.SDK_INT < 30 || tracks.isEmpty()) null
        else android.provider.MediaStore.createWriteRequest(graph.app.contentResolver, tracks.map { android.net.Uri.parse(it.uri) }).intentSender

    /** What a removed copy leaves to the one that stays: its places in playlists, plays and star. */
    private data class Legacy(val keep: Long, val gone: TrackEntity, val rows: List<PlaylistTrackEntity>)

    sealed class Removal {
        data class Done(val removed: List<Long>, val failed: Int) : Removal()
        /** Android asks first; call [confirmed] when the user agreed. */
        class NeedsConsent(val sender: android.content.IntentSender, val confirmed: suspend () -> List<Long>) : Removal()
    }

    /** Deletes the extra copies from the phone and hands their history to the copies that stay. */
    suspend fun remove(copies: List<Copies>): Removal = withContext(Dispatchers.IO) {
        // Read first: deleting a song takes its playlist places with it.
        val legacies = copies.flatMap { c -> c.extra.map { e -> Legacy(c.keep.id, db.tracks().byId(e.id) ?: e, db.playlists().rowsOf(e.id)) } }
        when (val r = graph.library.deleteFromDevice(legacies.map { it.gone.id })) {
            is LibraryRepository.DeleteOutcome.Done -> Removal.Done(settle(legacies), r.failed)
            is LibraryRepository.DeleteOutcome.NeedsConsent -> {
                settle(legacies) // some may have gone without asking
                Removal.NeedsConsent(r.sender) { withContext(Dispatchers.IO) { graph.library.confirmDeleted(r.ids); settle(legacies.filter { it.gone.id in r.ids }) } }
            }
        }
    }

    /** Hands over the history of every copy that is really gone; returns those. */
    private suspend fun settle(legacies: List<Legacy>): List<Long> {
        val gone = legacies.filter { db.tracks().byId(it.gone.id) == null }
        db.withTransaction {
            for (l in gone) {
                if (db.tracks().byId(l.keep) == null) continue
                for (row in l.rows) db.playlists().insertRow(row.copy(trackId = l.keep)) // ignored where the kept copy is already in
                db.tracks().addHistory(l.keep, l.gone.playCount, l.gone.skipCount, l.gone.favourite, l.gone.lastPlayedAt)
                db.playEvents().move(l.gone.id, l.keep)
            }
        }
        if (gone.isNotEmpty()) DebugLog.i(TAG, "removed copies ${gone.map { "#${it.gone.id} → #${it.keep}" }}")
        return gone.map { it.gone.id }
    }

    /** Runs [lookUp] over [tracks]; a song that cannot be checked is counted, not fatal. Once YouTube refuses the network the rest is left for later. */
    suspend fun lookUpAll(tracks: List<TrackEntity>, onProgress: (Int) -> Unit, onAnswer: (TrackEntity, NameAudit.Fix?) -> Unit): Int {
        var failed = 0
        for ((i, t) in tracks.withIndex()) {
            onProgress(i)
            try { onAnswer(t, lookUp(t)) } catch (e: CancellationException) { throw e } catch (e: YouTubeBlocked) { return failed + tracks.size - i } catch (e: Exception) { failed++; DebugLog.w(TAG, "lookup failed for #${t.id}", e) }
        }
        return failed
    }

    private companion object { const val TAG = "names" }
}
