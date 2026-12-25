package dev.cued.core.download

/**
 * Decides the title and artist a download is saved under. YouTube's channel
 * name is the weakest clue there is (label uploads all sit on a channel called
 * "Release - Topic"), so everything else that is known is tried first.
 */
object SongNames {
    const val UNKNOWN_ARTIST = "Unknown artist"

    /** Where the artist came from, best first. */
    enum class From { SPOTIFY, REQUEST, SEARCH_RESULT, CREDITS, VIDEO_TITLE, CHANNEL, NOTHING }

    /** Everything known about a download when it is named. */
    data class Facts(
        val videoTitle: String,
        val channel: String?,
        val spotifyTitle: String? = null,
        val spotifyArtists: List<String> = emptyList(),
        /** What the screen that queued it already knew (release feed, a share from another phone, a Deezer list). */
        val askedTitle: String? = null,
        val askedArtist: String? = null,
        /** The YouTube Music search result this video was picked from; its artist is the song's, not the channel's. */
        val foundTitle: String? = null,
        val foundArtist: String? = null,
        val description: String? = null,
    )

    data class Picked(val title: String, val artists: List<String>, val from: From)

    fun pick(f: Facts): Picked {
        val video = TitleClean.clean(f.videoTitle).ifBlank { f.videoTitle.trim() }
        if (!f.spotifyTitle.isNullOrBlank() && f.spotifyArtists.isNotEmpty()) return Picked(f.spotifyTitle, f.spotifyArtists, From.SPOTIFY)
        if (!isGeneric(f.askedArtist)) {
            // Typed in a hurry ("daft punk - one more time"): the match knows how it is written.
            val typed = f.askedTitle != null && (f.askedTitle + f.askedArtist).none(Char::isUpperCase)
            fun spelled(asked: String, found: String?) = found?.takeIf { typed && Recording.key(it) == Recording.key(asked) } ?: asked
            return Picked(
                f.askedTitle?.trim()?.ifBlank { null }?.let { spelled(it, f.foundTitle?.let(TitleClean::clean)) } ?: video,
                Recording.splitArtists(spelled(f.askedArtist!!, f.foundArtist)), From.REQUEST,
            )
        }
        if (!isGeneric(f.foundArtist)) {
            val artists = Recording.splitArtists(f.foundArtist!!)
            return Picked(withoutArtist(f.foundTitle?.let(TitleClean::clean)?.ifBlank { null } ?: video, artists), artists, From.SEARCH_RESULT)
        }
        val credited = creditedArtists(f.description).filterNot(::isGeneric)
        if (credited.isNotEmpty()) return Picked(withoutArtist(video, credited), credited, From.CREDITS)
        val split = TitleClean.split(f.videoTitle)
        if (split.artist != null && !isVersionLabel(split.title)) return Picked(split.title, listOf(split.artist), From.VIDEO_TITLE)
        val channel = TitleClean.artistFromUploader(f.channel)
        if (!isGeneric(channel)) return Picked(video, listOf(channel!!), From.CHANNEL)
        return Picked(video, listOf(UNKNOWN_ARTIST), From.NOTHING)
    }

    private val PLACEHOLDERS = setOf("release", "topic", "various artists", "various", "unknown artist", "unknown", "youtube", "youtube music", "music")

    /** A placeholder that stands for no artist in particular. */
    fun isGeneric(artist: String?): Boolean {
        val a = artist?.trim().orEmpty().replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
        return a.isBlank() || Recording.key(a) in PLACEHOLDERS
    }

    /**
     * The artists in the text YouTube generates under label uploads:
     * "Provided to YouTube by <distributor>", then "Title · Artist · Artist".
     */
    fun creditedArtists(description: String?): List<String> {
        val lines = plainText(description ?: return emptyList()).lines().map { it.trim() }.filter { it.isNotEmpty() }
        val at = lines.indexOfFirst { it.startsWith("Provided to YouTube by", ignoreCase = true) }
        if (at < 0) return emptyList()
        return lines.getOrNull(at + 1).orEmpty().split(Regex("""\s+·\s+""")).drop(1).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun plainText(html: String): String = html
        .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n").replace(Regex("<[^>]+>"), "")
        .replace("&middot;", "·").replace("&nbsp;", " ").replace('\u00A0', ' ')
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** "Nickelback - How You Remind Me" → "How You Remind Me" once Nickelback is known to be the artist. */
    private fun withoutArtist(title: String, artists: List<String>): String {
        val split = TitleClean.split(title)
        return if (split.artist != null && artists.any { Recording.sameArtist(it, split.artist) }) split.title else title
    }

    /** "Live", "Radio Edit", "2011 Remaster": what follows the dash in "Song - Live" is not a song title. */
    private fun isVersionLabel(s: String): Boolean {
        val k = Recording.key(s)
        if (Regex("""live(?: (?:at|from|in|on) .+)?""").matches(k)) return true
        var rest = " $k "
        for (w in Recording.versionWords(s).sortedByDescending { it.length }) rest = rest.replace(" $w ", " ")
        return rest.split(' ').none { it.isNotEmpty() && !it.all(Char::isDigit) && it !in setOf("remaster", "remastered", "live", "radio", "extended", "original", "album", "single") }
    }

    /**
     * MusicBrainz fills blanks; it may replace a name only when that name was a
     * guess from the channel, and only for the same title at the same length.
     */
    fun mayCorrect(picked: Picked, durationSec: Int?, title: String, lengthMs: Long?): Boolean =
        (picked.from == From.CHANNEL || picked.from == From.NOTHING) &&
            Recording.titleKey(picked.title) == Recording.titleKey(title) &&
            Recording.sameLength(durationSec, lengthMs?.let { ((it + 500) / 1000).toInt() })
}
