package dev.cued.core.library

import dev.cued.core.download.Recording

/**
 * Which album a song is filed under, out of everything MusicBrainz lists for its name.
 *
 * Every concert somebody taped is a recording of its own there, with the same title, the same
 * artist and the same search score as the studio one. So all recordings are compared, and a live
 * or bootleg one never names the album of a song that is not live: no album beats a wrong one.
 */
object AlbumChoice {
    /** One release that a recording is on. */
    data class Edition<T>(val title: String, val status: String?, val primaryType: String?, val secondaryTypes: List<String>, val date: String?, val item: T)

    /** One recording. [note] is MusicBrainz's disambiguation ("live, 2004-04-21: Debaser, Stockholm"). */
    data class Take<T>(val title: String, val durationSec: Int?, val note: String, val score: Int, val editions: List<Edition<T>>)

    /** [edition] is null when the song is known but no release of it is a fit. */
    data class Pick<T>(val take: Take<T>, val edition: Edition<T>?)

    private const val MIN_SCORE = 85
    private val LIVE_NOTE = Regex("""\b(?:live|concert|bootleg)\b""", RegexOption.IGNORE_CASE)
    /** MusicBrainz names bootlegs by date and place: "2004-04-21: Debaser, Stockholm, Sweden". */
    private val BOOTLEG_TITLE = Regex("""^\d{4}(?:-(?:\d{2}|\?\?)){0,2}:\s.+""")
    private val SIDE_TYPES = setOf("compilation", "remix", "soundtrack", "dj-mix", "mixtape/street")

    fun <T> pick(title: String, durationSec: Int?, takes: List<Take<T>>): Pick<T>? {
        val good = takes.filter { it.score >= MIN_SCORE && sameSong(it.title, title) }.sortedWith(compareBy({ lengthRank(it, durationSec) }, { -it.score }))
        if (good.isEmpty()) return null
        val live = isLive(title)
        val versions = Recording.versionWords(title) - LIVE_WORDS
        // A remix of the song is not the song, nor the other way round. An edit may use the plain title's release.
        val fits = good.filter { t -> (Recording.versionWords(t.title) - LIVE_WORDS).let { versions.containsAll(it) && EDIT_WORDS.containsAll(versions - it) } }
        val best = fits.flatMap { t -> t.editions.filter { fit(t, it, live) }.map { t to it } }
            .minWithOrNull(compareBy({ lengthRank(it.first, durationSec) }, { rank(it.second) }, { -it.first.score }, { it.second.date?.ifBlank { null } ?: "9999" }))
        return if (best != null) Pick(best.first, best.second) else Pick(fits.firstOrNull() ?: good.first(), null)
    }

    private val EXTRAS = Regex("""\s*[(\[][^)\]]*[)\]]|\s+[-–—]\s.*""")

    /** The search matches phrases: "Just Passing By" also answers to "Passing By". Brackets are compared as versions, not here. */
    private fun sameSong(a: String, b: String): Boolean =
        Recording.titleKey(a) == Recording.titleKey(b) || Recording.key(a.replace(EXTRAS, "").ifBlank { a }) == Recording.key(b.replace(EXTRAS, "").ifBlank { b })

    private val LIVE_WORDS = setOf("live", "concert", "bootleg")
    private val EDIT_WORDS = setOf("edit", "version", "clean", "extended", "mix")
    /** "Song (Live)", "Song - Live at Leeds", but not "Live Forever". */
    private val LIVE_TITLE = Regex("""[(\[][^)\]]*\b(?:live|concert|bootleg)\b|\s[-–—]\s.*\b(?:live|concert|bootleg)\b|\blive\s+(?:at|from)\b""", RegexOption.IGNORE_CASE)
    private fun isLive(title: String) = LIVE_TITLE.containsMatchIn(title)

    private fun fit(t: Take<*>, e: Edition<*>, live: Boolean): Boolean {
        val liveTake = isLive(t.title) || LIVE_NOTE.containsMatchIn(t.note) || e.secondaryTypes.any { it.equals("live", true) } || isBootleg(e)
        return liveTake == live
    }

    private fun isBootleg(e: Edition<*>) = e.status.equals("Bootleg", true) || BOOTLEG_TITLE.matches(e.title)

    /** The song that was downloaded, then one whose length is not known, then a longer or shorter one. */
    private fun lengthRank(t: Take<*>, sec: Int?): Int = when {
        sec == null || sec <= 0 || t.durationSec == null || t.durationSec <= 0 -> 1
        Recording.sameLength(t.durationSec, sec) -> 0
        else -> 2
    }

    private fun rank(e: Edition<*>): Int {
        var s = when (e.primaryType?.lowercase()) { "album" -> 0; "ep" -> 2; "single" -> 3; else -> 5 }
        if (e.secondaryTypes.any { it.lowercase() in SIDE_TYPES }) s += 4
        if (!e.status.equals("Official", true)) s += 3
        if (isBootleg(e)) s += 10
        return s
    }
}
