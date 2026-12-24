package dev.cued.core.download

import dev.cued.core.share.SourceLinks

/** Finds songs that are already queued or already saved, and copies that were saved twice. */
object Duplicates {
    /** What a queued download asks for: a link or search text, with the names when the caller knew them. */
    data class Request(val source: String, val title: String?, val artist: String?)

    /** A song in the library, or one about to be; [link] is where it was downloaded from. */
    data class Owned(val id: Long, val title: String, val artist: String, val durationSec: Int?, val link: String?)

    data class History(val id: Long, val plays: Int, val favourite: Boolean, val playlists: Int, val hasLink: Boolean, val addedAt: Long)

    /** Same download asked for twice, e.g. play and then the download button. Links to two different tracks never match here. */
    fun sameRequest(a: Request, b: Request): Boolean {
        val ka = SourceLinks.trackKey(a.source); val kb = SourceLinks.trackKey(b.source)
        if (ka != null && kb != null) return ka == kb
        if (a.title != null && a.artist != null && b.title != null && b.artist != null && Recording.sameNames(a.title, a.artist, b.title, b.artist)) return true
        val text = a.source.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return text.isNotEmpty() && text == b.source.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }

    /**
     * The library's copy of [song]: the same link whatever it was named, else the same names, version and length.
     * A link is not believed when both lengths are known and disagree: older versions could note one job's link on several songs.
     */
    fun find(song: Owned, library: List<Owned>): Owned? {
        val key = SourceLinks.trackKey(song.link)
        return library.firstOrNull {
            key != null && SourceLinks.trackKey(it.link) == key && (song.durationSec == null || it.durationSec == null || Recording.sameLength(song.durationSec, it.durationSec))
        } ?: library.firstOrNull { sameSong(song, it) }
    }

    private fun sameSong(a: Owned, b: Owned) = !SongNames.isGeneric(a.artist) && !SongNames.isGeneric(b.artist) &&
        Recording.same(Recording.Song(a.title, a.artist, a.durationSec), Recording.Song(b.title, b.artist, b.durationSec))

    /** Songs saved more than once; every group has at least two copies and no song is in two groups. */
    fun groups(songs: List<Owned>): List<List<Owned>> {
        val group = HashMap<Long, MutableList<Owned>>()
        fun join(a: Owned, b: Owned) {
            val ga = group.getOrPut(a.id) { mutableListOf(a) }; val gb = group.getOrPut(b.id) { mutableListOf(b) }
            if (ga === gb) return
            ga += gb
            for (s in gb) group[s.id] = ga
        }
        for (same in songs.groupBy { SourceLinks.trackKey(it.link) }.filterKeys { it != null }.values)
            for (i in same.indices) for (j in i + 1 until same.size) if (Recording.sameLength(same[i].durationSec, same[j].durationSec)) join(same[i], same[j])
        for (sameTitle in songs.groupBy { Recording.titleKey(it.title) }.values)
            for (i in sameTitle.indices) for (j in i + 1 until sameTitle.size) if (sameSong(sameTitle[i], sameTitle[j])) join(sameTitle[i], sameTitle[j])
        return songs.mapNotNull { group[it.id] }.distinctBy { g -> g.first().id }.filter { it.size > 1 }
    }

    /** The copy worth keeping: starred or in a playlist, then most played, then one that remembers its link, then the oldest. */
    fun keep(copies: List<History>): Long = copies.sortedWith(
        compareByDescending<History> { it.favourite || it.playlists > 0 }.thenByDescending { it.plays }.thenByDescending { it.hasLink }.thenBy { it.addedAt }.thenBy { it.id }
    ).first().id
}
