package dev.cued.app.genre

import dev.cued.core.feed.ReleaseFeed
import dev.cued.core.genre.GenreNormalizer
import dev.cued.core.library.AlbumChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * MusicBrainz lookup for tracks whose files carry no genre at all. Open data,
 * no key, one request per second by their rules. Genres come from the
 * community's votes on the recording, falling back to the artist's genres.
 * Off unless enabled in Settings → Genres.
 */
class MusicBrainzClient(private val userAgent: String) {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable private data class Named(val name: String, val count: Int = 0)
    @Serializable private data class ArtistRef(val id: String, val name: String = "")
    @Serializable private data class Credit(val artist: ArtistRef)
    @Serializable private data class Recording(
        val id: String, val score: Int = 0, val title: String = "",
        @SerialName("artist-credit") val artistCredit: List<Credit> = emptyList(),
        val genres: List<Named> = emptyList(), val tags: List<Named> = emptyList(),
    )
    @Serializable private data class SearchResult(val recordings: List<Recording> = emptyList())
    @Serializable private data class RgRef(val id: String = "", @SerialName("primary-type") val primaryType: String? = null, @SerialName("secondary-types") val secondaryTypes: List<String> = emptyList())
    @Serializable private data class TrackRef(val number: String? = null, val title: String = "")
    @Serializable private data class Medium(val format: String? = null, @SerialName("track-count") val trackCount: Int = 0, val track: List<TrackRef> = emptyList())
    @Serializable private data class ReleaseRef(
        val id: String, val title: String = "", val status: String? = null, val date: String? = null, val country: String? = null,
        @SerialName("release-group") val releaseGroup: RgRef? = null, val media: List<Medium> = emptyList(),
        @SerialName("artist-credit") val artistCredit: List<Credit> = emptyList(),
    )
    @Serializable private data class RecordingWithReleases(
        val id: String, val score: Int = 0, val title: String = "", val length: Long? = null, val disambiguation: String = "",
        @SerialName("artist-credit") val artistCredit: List<Credit> = emptyList(),
        val releases: List<ReleaseRef> = emptyList(),
    )
    @Serializable private data class SearchWithReleases(val recordings: List<RecordingWithReleases> = emptyList())

    /** What a recording lookup gives back: enough to tag a file and find its cover. */
    data class Release(
        val title: String, val artist: String, val album: String?, val albumArtist: String?, val year: Int, val trackNo: Int,
        val releaseId: String?, val releaseGroupId: String?, val score: Int, val lengthMs: Long? = null,
    ) {
        /** Cover Art Archive URLs, most specific first; each may 404. */
        val coverUrls: List<String> get() = listOfNotNull(
            releaseId?.let { "https://coverartarchive.org/release/$it/front-500" },
            releaseGroupId?.let { "https://coverartarchive.org/release-group/$it/front-500" },
        )
    }

    /**
     * The album, year and track number for a song, so a YouTube download can carry real ones instead
     * of the folder name. [durationSec] is the length of the file: it tells the album version from
     * live takes and edits. Which release wins is up to [AlbumChoice]; when none fits, the album stays null.
     */
    suspend fun lookup(artist: String, title: String, durationSec: Int? = null): Release? = withContext(Dispatchers.IO) {
        val q = "recording:\"${esc(title)}\" AND artist:\"${esc(artist)}\""
        // A much-taped band has hundreds of live recordings of one song, enough to crowd the studio one out:
        // ask for officially released ones of the right length first, and for everything only if that finds no album.
        val length = durationSec?.takeIf { it > 0 }?.let { " AND dur:[${(it - NEAR_SEC).coerceAtLeast(0) * 1000L} TO ${(it + NEAR_SEC) * 1000L}]" }.orEmpty()
        val narrow = choose(title, durationSec, recordings("$q AND status:official$length", 25))
        val pick = narrow?.takeIf { it.release != null } ?: choose(title, durationSec, recordings(q, 50)) ?: narrow ?: return@withContext null
        val rec = pick.recording
        val rel = pick.release
        val from = rec.artistCredit.joinToString(", ") { it.artist.name }.ifBlank { artist }
        val year = rel?.date?.take(4)?.toIntOrNull() ?: 0
        val trackNo = rel?.media?.firstOrNull()?.track?.firstOrNull()?.number?.toIntOrNull() ?: 0
        Release(
            title = rec.title.ifBlank { title }, artist = from, album = rel?.title, albumArtist = rel?.artistCredit?.joinToString(", ") { it.artist.name }?.ifBlank { null } ?: from,
            year = year, trackNo = trackNo, releaseId = rel?.id, releaseGroupId = rel?.releaseGroup?.id, score = rec.score, lengthMs = rec.length,
        )
    }

    /** [release] is null when the song is known but no release of it fits. */
    private class Chosen(val recording: RecordingWithReleases, val release: ReleaseRef?)

    private fun recordings(query: String, limit: Int): List<RecordingWithReleases> =
        get("$BASE/recording?query=${enc(query)}&fmt=json&limit=$limit")?.let { runCatching { json.decodeFromString<SearchWithReleases>(it) }.getOrNull() }?.recordings.orEmpty()

    private fun choose(title: String, durationSec: Int?, found: List<RecordingWithReleases>): Chosen? {
        val takes = found.map { r ->
            r to AlbumChoice.Take(r.title, r.length?.let { (it / 1000).toInt() }, r.disambiguation, r.score, r.releases.map { e ->
                AlbumChoice.Edition(e.title, e.status, e.releaseGroup?.primaryType, e.releaseGroup?.secondaryTypes.orEmpty(), e.date, e)
            })
        }
        val pick = AlbumChoice.pick(title, durationSec, takes.map { it.second }) ?: return null
        return Chosen(takes.first { it.second === pick.take }.first, pick.edition?.item)
    }

    @Serializable private data class Artist(val genres: List<Named> = emptyList(), val tags: List<Named> = emptyList())

    /** Normalised genre labels for the track, best first; empty if MusicBrainz has nothing. */
    suspend fun genresFor(artist: String, title: String): List<String> = withContext(Dispatchers.IO) {
        val q = "recording:\"${esc(title)}\" AND artist:\"${esc(artist)}\""
        val search = get("$BASE/recording?query=${enc(q)}&fmt=json&limit=3")?.let { runCatching { json.decodeFromString<SearchResult>(it) }.getOrNull() }
        val best = search?.recordings?.filter { it.score >= 80 }?.maxByOrNull { it.score } ?: return@withContext emptyList()
        delay(RATE_MS)
        val rec = get("$BASE/recording/${best.id}?inc=genres+tags&fmt=json")?.let { runCatching { json.decodeFromString<Recording>(it) }.getOrNull() }
        val fromRecording = pick(rec?.genres, rec?.tags)
        if (fromRecording.isNotEmpty()) return@withContext fromRecording
        val artistId = best.artistCredit.firstOrNull()?.artist?.id ?: return@withContext emptyList()
        delay(RATE_MS)
        val art = get("$BASE/artist/$artistId?inc=genres+tags&fmt=json")?.let { runCatching { json.decodeFromString<Artist>(it) }.getOrNull() }
        pick(art?.genres, art?.tags)
    }

    private fun pick(genres: List<Named>?, tags: List<Named>?): List<String> {
        val src = genres?.takeIf { it.isNotEmpty() } ?: tags.orEmpty()
        return src.filter { it.count >= 1 }.sortedByDescending { it.count }.take(3)
            .flatMap { GenreNormalizer.normalize(it.name) }.distinct()
    }

    // ---- release feed ---------------------------------------------------------------------

    @Serializable private data class ArtistHit(val id: String, val name: String = "", val score: Int = 0, val disambiguation: String = "")
    @Serializable private data class ArtistSearch(val artists: List<ArtistHit> = emptyList())
    @Serializable private data class ReleaseGroup(
        val id: String, val title: String = "", @SerialName("primary-type") val primaryType: String? = null,
        @SerialName("secondary-types") val secondaryTypes: List<String> = emptyList(), @SerialName("first-release-date") val firstReleaseDate: String = "",
    )
    @Serializable private data class ReleaseGroupBrowse(@SerialName("release-group-count") val count: Int = 0, @SerialName("release-groups") val releaseGroups: List<ReleaseGroup> = emptyList())
    @Serializable private data class RecordingRef(val id: String = "", val title: String = "", val length: Long? = null)
    @Serializable private data class BrowseTrack(
        val position: Int = 0, val number: String? = null, val title: String = "", val length: Long? = null, val recording: RecordingRef? = null,
        @SerialName("artist-credit") val artistCredit: List<Credit> = emptyList(),
    )
    @Serializable private data class BrowseMedium(val position: Int = 0, val format: String? = null, @SerialName("track-count") val trackCount: Int = 0, val tracks: List<BrowseTrack> = emptyList())
    @Serializable private data class BrowseRelease(
        val id: String, val title: String = "", val status: String? = null, val date: String? = null, val country: String? = null,
        val media: List<BrowseMedium> = emptyList(), @SerialName("artist-credit") val artistCredit: List<Credit> = emptyList(),
    )
    @Serializable private data class ReleaseBrowse(val releases: List<BrowseRelease> = emptyList())

    /** One release group: an album, EP or single, with the date MusicBrainz knows (possibly just a year). */
    data class FeedRelease(val id: String, val title: String, val type: String, val date: String)
    data class FeedTrack(val position: Int, val title: String, val artist: String, val durationMs: Long, val recordingId: String?)

    /** The MusicBrainz artist behind a name, or null when no candidate is convincing. */
    suspend fun findArtist(name: String): ReleaseFeed.ArtistCandidate? = withContext(Dispatchers.IO) {
        val q = "artist:\"${esc(name)}\""
        val res = get("$BASE/artist?query=${enc(q)}&fmt=json&limit=5")?.let { runCatching { json.decodeFromString<ArtistSearch>(it) }.getOrNull() } ?: return@withContext null
        ReleaseFeed.pickArtist(name, res.artists.map { ReleaseFeed.ArtistCandidate(it.id, it.name, it.score, it.disambiguation) })
    }

    /** Every album, EP and single of an artist (compilations, live and remix sets left out), up to 300. */
    suspend fun releaseGroups(artistMbid: String): List<FeedRelease> = withContext(Dispatchers.IO) {
        val out = ArrayList<FeedRelease>()
        var offset = 0
        while (true) {
            val page = get("$BASE/release-group?artist=$artistMbid&type=album%7Cep%7Csingle&limit=100&offset=$offset&fmt=json")
                ?.let { runCatching { json.decodeFromString<ReleaseGroupBrowse>(it) }.getOrNull() } ?: break
            for (rg in page.releaseGroups) {
                val type = ReleaseFeed.typeLabel(rg.primaryType, rg.secondaryTypes) ?: continue
                out += FeedRelease(rg.id, rg.title, type, rg.firstReleaseDate)
            }
            offset += page.releaseGroups.size
            if (page.releaseGroups.isEmpty() || offset >= page.count || offset >= 300) break
        }
        out
    }

    /** The track list of a release group, read from its best (official, earliest) release. */
    suspend fun releaseTracks(releaseGroupId: String, fallbackArtist: String): List<FeedTrack> = withContext(Dispatchers.IO) {
        val res = get("$BASE/release?release-group=$releaseGroupId&inc=recordings+artist-credits&limit=25&fmt=json")
            ?.let { runCatching { json.decodeFromString<ReleaseBrowse>(it) }.getOrNull() } ?: return@withContext emptyList()
        fun rank(r: BrowseRelease): Int {
            var s = 0
            if (r.status?.equals("Official", true) != true) s += 4
            if (r.country != null && r.country !in setOf("XW", "US", "GB", "XE")) s += 1
            return s
        }
        val best = res.releases.filter { it.media.any { m -> m.tracks.isNotEmpty() } }
            .sortedWith(compareBy<BrowseRelease> { rank(it) }.thenBy { it.date ?: "9999" }).firstOrNull() ?: return@withContext emptyList()
        val releaseArtist = best.artistCredit.joinToString(", ") { it.artist.name }.ifBlank { fallbackArtist }
        val out = ArrayList<FeedTrack>()
        var pos = 0
        for (m in best.media.sortedBy { it.position }) for (t in m.tracks.sortedBy { it.position }) {
            pos += 1
            val credit = t.artistCredit.joinToString(", ") { it.artist.name }.ifBlank { releaseArtist }
            out += FeedTrack(pos, t.title.ifBlank { t.recording?.title.orEmpty() }, credit, t.length ?: t.recording?.length ?: 0L, t.recording?.id?.takeIf { it.isNotBlank() })
        }
        out
    }

    /** Cover Art Archive front cover for a release group (redirects; may 404 for obscure releases). */
    fun coverUrl(releaseGroupId: String) = "https://coverartarchive.org/release-group/$releaseGroupId/front-250"

    private fun get(url: String): String? {
        throttle()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000; conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", userAgent)
        conn.setRequestProperty("Accept", "application/json")
        return try {
            when (conn.responseCode) {
                in 200..299 -> conn.inputStream.bufferedReader().readText()
                404 -> null
                503 -> { Thread.sleep(2_000); null } // rate limited: back off, caller moves on
                else -> null
            }
        } finally { conn.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun esc(s: String) = s.replace("\"", "\\\"")

    /** MusicBrainz allows one request per second per client; every caller in the app shares this gate. */
    private fun throttle() {
        synchronized(LOCK) {
            val wait = lastRequestAt + RATE_MS - System.currentTimeMillis()
            if (wait > 0) Thread.sleep(wait)
            lastRequestAt = System.currentTimeMillis()
        }
    }

    companion object {
        const val BASE = "https://musicbrainz.org/ws/2"
        const val RATE_MS = 1_100L
        /** How far MusicBrainz and YouTube may disagree on a length before a search leaves a recording out. */
        private const val NEAR_SEC = 5
        private val LOCK = Any()
        @Volatile private var lastRequestAt = 0L
    }
}
