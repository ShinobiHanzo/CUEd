package dev.cued.core.download

import dev.cued.core.download.Duplicates.Owned
import dev.cued.core.share.SourceLinks

/**
 * Finds songs that were saved under the wrong artist, from what the phone
 * already knows: the download list (which kept the artist that was asked for)
 * and the track lists of followed artists. Suggests only; nothing is changed.
 */
object NameAudit {
    /**
     * A finished download. [trackIds] are the songs that appeared while it ran.
     * [fromPlaylist] marks YouTube playlist items, whose artist was the channel.
     */
    data class Asked(val source: String, val title: String?, val artist: String?, val trackIds: Set<Long>, val fromPlaylist: Boolean)

    /** One line of a release's track list. */
    data class Listed(val title: String, val artist: String, val durationSec: Int?)

    data class Fix(val id: Long, val title: String, val artist: String)

    fun fixes(songs: List<Owned>, asked: List<Asked>, listed: List<Listed>): List<Fix> {
        val usable = asked.filter { !it.fromPlaylist && it.title != null && !SongNames.isGeneric(it.artist) }
        val lists = listed.groupBy { Recording.titleKey(it.title) }
        return songs.mapNotNull { s ->
            val key = SourceLinks.trackKey(s.link)
            if (key?.startsWith("spotify:") == true) return@mapNotNull null // named by Spotify, the best source there is
            val title = Recording.titleKey(s.title)
            val jobs = usable.filter { a -> Recording.titleKey(a.title!!) == title && (s.id in a.trackIds || (key != null && SourceLinks.trackKey(a.source) == key)) }
            if (jobs.isNotEmpty()) {
                if (jobs.any { Recording.sameArtist(it.artist!!, s.artist) }) return@mapNotNull null
                return@mapNotNull jobs.distinctBy { Recording.key(it.artist!!) }.singleOrNull()?.let { Fix(s.id, it.title!!.trim(), it.artist!!.trim()) }
            }
            val lines = lists[title].orEmpty().filter { Recording.sameLength(it.durationSec, s.durationSec) && !SongNames.isGeneric(it.artist) }
            if (lines.any { Recording.sameArtist(it.artist, s.artist) }) return@mapNotNull null
            lines.distinctBy { Recording.key(it.artist) }.singleOrNull()?.takeIf { looksLikeAChannelOf(s.artist, it.artist) }?.let { Fix(s.id, s.title, it.artist) }
        }
    }

    /** "Release" for anyone, or "bbnogames" for bbno$: a real, different artist is never taken for a mistake. */
    private fun looksLikeAChannelOf(saved: String, artist: String): Boolean {
        if (SongNames.isGeneric(saved)) return true
        val lead = Recording.key(Recording.splitArtists(artist).first()).replace(" ", "")
        return lead.length >= 3 && Recording.key(saved).replace(" ", "").startsWith(lead)
    }

    /** Songs an online lookup could still explain: YouTube downloads, and nameless ones without a link. */
    fun worthLookup(songs: List<Owned>, fixed: Set<Long>): List<Owned> = songs.filter { s ->
        val key = SourceLinks.trackKey(s.link)
        s.id !in fixed && (key?.startsWith("yt:") == true || (s.link == null && SongNames.isGeneric(s.artist)))
    }
}
