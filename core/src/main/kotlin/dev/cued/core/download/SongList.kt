package dev.cued.core.download

import dev.cued.core.library.Discography
import dev.cued.core.share.SourceLinks
import dev.cued.core.share.SourceLinks.LinkType

/**
 * Reads a pasted list of songs, one "Artist - Title" or song link per line.
 * Numbering, bullets, tracklist times and video labels are dropped; a line that
 * names no artist is handed back rather than guessed. Pure string rules.
 */
object SongList {
    sealed interface Entry {
        /** What the downloader is given: a link, or text to search for. */
        val source: String
        val key: String

        data class Song(val artist: String, val title: String) : Entry {
            override val source get() = "$artist - $title"
            override val key get() = key(source, title, artist)
        }

        data class Link(override val source: String) : Entry {
            override val key get() = key(source, null, null)
        }
    }

    enum class Problem { NO_SEPARATOR, NOT_ONE_SONG }

    data class Unreadable(val text: String, val problem: Problem)

    /** [repeats] counts the lines left out because the same song is further up. */
    data class Parsed(val entries: List<Entry>, val unreadable: List<Unreadable>, val repeats: Int)

    /** Equal for two downloads that ask for the same song in the same version. */
    fun key(source: String, title: String?, artist: String?): String = SourceLinks.trackKey(source)
        ?: if (title != null && artist != null) Recording.titleKey(title) + "|" + Recording.key(Discography.credited(artist).firstOrNull() ?: artist)
        else source.trim().lowercase()

    /** [titleFirst] reads "Title - Artist" instead of "Artist - Title". */
    fun parse(text: String, titleFirst: Boolean = false): Parsed {
        val lines = text.lines().map(::tidy).filter { it.isNotEmpty() }.flatMap { l -> URL.findAll(l).map { it.value }.toList().takeIf { it.size > 1 } ?: listOf(l) }
        val plain = withoutLengths(withoutCount(lines.map { if (SourceLinks.extractUrl(it) != null) it else unquote(withoutFront(it)) }))
        val entries = LinkedHashMap<String, Entry>()
        val unreadable = ArrayList<Unreadable>()
        var repeats = 0
        for ((i, line) in plain.withIndex()) {
            val link = SourceLinks.parse(line)
            val entry = if (link != null) entryOf(link) else songIn(line, titleFirst)
            when {
                entry == null -> unreadable += Unreadable(lines[i], if (link != null) Problem.NOT_ONE_SONG else Problem.NO_SEPARATOR)
                entries.putIfAbsent(entry.key, entry) != null -> repeats++
            }
        }
        return Parsed(entries.values.toList(), unreadable, repeats)
    }

    private val URL = Regex("""https?://\S+""")
    private val INVISIBLE = Regex("[\\u200B-\\u200F\\u2060\\uFEFF]")
    private val SPACES = Regex("[ \\u00A0\\u2000-\\u200A\\u202F\\u3000]+")

    private fun tidy(line: String) = line.replace(INVISIBLE, "").replace(SPACES, " ").trim()

    private const val TIME = """\d{1,2}:\d{2}(?::\d{2})?"""

    /** Marks that are never part of a name: "1. ", "#3 ", "• ", "- [x] ", "[05:20] ". */
    private val FRONT = Regex("""^(?:\d{1,4}[.):]\s+|#\d{1,4}[.):]?\s+|[-–—*•·‣▪]\s+|\[[ xX]?]\s+|[\[(]?$TIME[\])]?\s+(?:[-–—]\s+)?)""")

    private fun withoutFront(line: String): String {
        var s = line
        while (true) { val n = s.replaceFirst(FRONT, ""); if (n == s) return s; s = n }
    }

    private val COUNT = Regex("""^(\d{1,4})(?:[.)]\s*|\s+[-–—]\s+|\s+)(?=\S)""")

    /**
     * "1 Daft Punk - …" is numbered, "50 Cent - …" is not. Bare numbers are only taken for numbering
     * when they count up from 1 and no song after the first goes without. A line that does not count
     * (a heading above, a link between) may stand in the middle, with or without using up a number.
     */
    private fun withoutCount(lines: List<String>): List<String> {
        val numbers = lines.map { COUNT.find(it)?.groupValues?.get(1)?.toInt() }
        val start = numbers.indexOfFirst { it != null }
        if (start < 0 || numbers[start] != 1 || numbers.count { it != null } < 2) return lines
        var last = start
        for (i in start + 1 until lines.size) {
            val n = numbers[i]
            if (n == null) { if (SourceLinks.extractUrl(lines[i]) == null && separatorIn(lines[i], false) != null) return lines else continue }
            if (n != numbers[last]!! + 1 && n != numbers[last]!! + i - last) return lines
            last = i
        }
        return lines.map { it.replaceFirst(COUNT, "") }
    }

    private val LENGTH_IN_BRACKETS = Regex("""\s*(?:\s[-–—]\s+)?[\[(]$TIME[\])]$""")
    private val LENGTH = Regex("""\s+(?:[-–—]\s+)?$TIME$""")

    /** Song lengths at the end; without brackets only when every song has one, as a title can end in a time too. */
    private fun withoutLengths(lines: List<String>): List<String> {
        val s = lines.map { it.replace(LENGTH_IN_BRACKETS, "") }
        val songs = s.filter { SourceLinks.extractUrl(it) == null && separatorIn(it, false) != null }
        return if (songs.size >= 2 && songs.all(LENGTH::containsMatchIn)) s.map { if (SourceLinks.extractUrl(it) == null) it.replace(LENGTH, "") else it } else s
    }

    /** From the surest to the least sure: table columns, a spaced dash, a long dash, a hyphen with one space. */
    private val SEPARATORS = listOf(Regex("\\s*\\t\\s*"), Regex("\\s[-–—‒−]\\s"), Regex("\\s*[–—]\\s*"), Regex("\\s-|-\\s"))

    /** Where the first name ends and the second begins. A version after another dash ("Song - Live") stays with the title. */
    private fun separatorIn(line: String, titleFirst: Boolean): IntRange? = SEPARATORS.firstNotNullOfOrNull { sep ->
        val at = sep.findAll(line).map { it.range }.filter { it.first > 0 && it.last < line.lastIndex }.toList()
        if (titleFirst && '\t' !in line) at.lastOrNull() else at.firstOrNull()
    }

    /** The names of table columns, for telling the heading of a pasted table from its songs. */
    private val HEADINGS = setOf("", "#", "no", "no.", "nr", "artist", "artists", "title", "song", "track", "name", "album", "genre", "year", "date added", "length", "time", "duration")

    private fun songIn(line: String, titleFirst: Boolean): Entry.Song? {
        val at = separatorIn(line, titleFirst) ?: return null
        if ('\t' in line && line.split('\t').all { it.trim().lowercase() in HEADINGS }) return null
        val first = line.substring(0, at.first)
        // Columns after the second are album, length and the like.
        val second = line.substring(at.last + 1).let { if ('\t' in line) it.substringBefore('\t') else it }
        val artist = unquote((if (titleFirst) second else first).trim())
        val title = cleanTitle(unquote((if (titleFirst) first else second).trim()))
        return if (artist.isEmpty() || title.isEmpty()) null else Entry.Song(artist, title)
    }

    /** The video labels go; [TitleClean] also takes a closing apostrophe, which belongs to the title here ("Feelin'"). */
    private fun cleanTitle(title: String): String {
        val s = TitleClean.clean(title)
        return if (s.isNotEmpty() && title.startsWith("$s'")) "$s'" else s
    }

    /** Quotes around the whole text, never a single one inside it. */
    private fun unquote(s: String): String =
        if (s.length > 2 && (s.first() to s.last()) in listOf('"' to '"', '“' to '”', '\'' to '\'', '‘' to '’')) s.substring(1, s.length - 1).trim().takeIf { s.first() !in it && s.last() !in it } ?: s else s

    /** A link to one song, or to a page the app can still look up; collections have the link box for that. */
    private fun entryOf(link: SourceLinks.ParsedLink): Entry.Link? {
        // A song opened from a playlist carries both ids; the line means the song.
        SourceLinks.trackKey(link.url)?.takeIf { it.startsWith("yt:") }?.let { return Entry.Link("https://music.youtube.com/watch?v=" + it.removePrefix("yt:")) }
        return if (link.type == LinkType.TRACK || link.type == LinkType.UNKNOWN) Entry.Link(SourceLinks.canonical(link.url)) else null
    }
}
