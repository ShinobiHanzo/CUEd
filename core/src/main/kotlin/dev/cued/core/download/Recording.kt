package dev.cued.core.download

import dev.cued.core.library.Discography
import kotlin.math.abs

/**
 * Whether two downloads are the same recording. Labels that say nothing about
 * the sound ("Official Video", "Remastered 2011", "feat. …") are ignored; words
 * that name another version (live, remix, radio edit…) are kept, so those stay
 * separate songs. Pure string rules, no network.
 */
object Recording {
    /** Sources disagree by a second or two on how long the same recording is. */
    const val LENGTH_TOLERANCE_SEC = 3

    data class Song(val title: String, val artist: String, val durationSec: Int?)

    private const val LABEL = """(?:official\s*(?:music\s*)?(?:video|audio|visuali[sz]er|lyrics?\s*video)?|lyrics?(?:\s*video)?|audio|video|music\s*video|visuali[sz]er|hd|hq|4k|1080p|720p|explicit|(?:\d{4}\s*)?(?:digital(?:ly)?\s*)?remaster(?:ed)?(?:\s*\d{4})?|album\s*version|original\s*(?:mix|version))"""
    private val LABEL_IN_BRACKETS = Regex("""\s*[\(\[【]\s*$LABEL\s*[\)\]】]""", RegexOption.IGNORE_CASE)
    private val LABEL_AFTER_DASH = Regex("""\s+[-–—]\s+$LABEL\s*$""", RegexOption.IGNORE_CASE)
    private val FEAT_IN_BRACKETS = Regex("""\s*[\(\[]\s*(?:feat\.?|ft\.?|featuring)\s[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE)
    private val FEAT = Regex("""\s(?:feat\.?|ft\.?|featuring)\s.*?(?=\s[-–—]\s|\s*[\(\[]|$)""", RegexOption.IGNORE_CASE)

    private val VERSION_WORDS = (Matcher.hardWords + Matcher.softWords + listOf(
        "mix", "version", "demo", "clean", "session", "sessions", "unplugged", "reprise", "remake", "rework", "vip", "dub", "bootleg", "flip", "orchestral", "acapella", "a cappella",
    )).distinct()

    private fun words(s: String): String = s.lowercase()
        .replace(Regex("[\\u2018\\u2019'\"`´]"), "")
        .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ")
        .trim()

    /** A name for comparing: words only, or the raw text when it has none ("!!!", "¥$"), so such names never compare as empty. */
    fun key(s: String): String = words(s).ifEmpty { s.trim().lowercase() }

    /** A title without the labels and guests that do not change the recording. */
    fun titleKey(title: String): String {
        var t = title.replace(FEAT_IN_BRACKETS, "").replace(LABEL_IN_BRACKETS, "").replace(FEAT, "")
        while (true) { val n = t.replace(LABEL_AFTER_DASH, ""); if (n == t) break; t = n }
        return key(t.ifBlank { title })
    }

    /** The words in a title that name another version of a song. */
    fun versionWords(title: String): Set<String> = " ${titleKey(title)} ".let { t -> VERSION_WORDS.filterTo(LinkedHashSet()) { t.contains(" $it ") } }

    /** The lead artist of one is credited on the other. */
    fun sameArtist(a: String, b: String): Boolean {
        val x = credited(a); val y = credited(b)
        return x.first() in y || y.first() in x
    }

    private fun credited(artist: String): List<String> = Discography.credited(artist).map(::key).ifEmpty { listOf(key(artist)) }

    /** Same title, version and artist; the length is not looked at. */
    fun sameNames(titleA: String, artistA: String, titleB: String, artistB: String): Boolean =
        titleKey(titleA) == titleKey(titleB) && titleKey(titleA).isNotEmpty() && sameArtist(artistA, artistB)

    /** False when either length is unknown: "same" is only ever said when it could be checked. */
    fun sameLength(a: Int?, b: Int?): Boolean = a != null && b != null && a > 0 && b > 0 && abs(a - b) <= LENGTH_TOLERANCE_SEC

    fun same(a: Song, b: Song): Boolean = sameLength(a.durationSec, b.durationSec) && sameNames(a.title, a.artist, b.title, b.artist)

    /**
     * "bbno$, tommy." → two artists. Bands with a comma in the name stay whole:
     * "Tyler, The Creator" and "Earth, Wind & Fire".
     */
    fun splitArtists(credit: String): List<String> {
        val whole = credit.trim()
        if (whole.isEmpty()) return emptyList()
        val parts = whole.split(Regex("""\s*,\s+""")).filter { it.isNotBlank() }
        if (parts.size < 2 || Regex("""\s(?:&|and)\s""", RegexOption.IGNORE_CASE).containsMatchIn(parts.last())) return listOf(whole)
        val out = ArrayList<String>()
        for (p in parts) if (out.isNotEmpty() && p.startsWith("the ", ignoreCase = true)) out[out.lastIndex] = "${out.last()}, $p" else out += p.trim()
        return out
    }
}
