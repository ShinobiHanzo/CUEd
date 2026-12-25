package dev.cued.core

import dev.cued.core.download.SongList
import dev.cued.core.download.SongList.Entry.Link
import dev.cued.core.download.SongList.Entry.Song
import dev.cued.core.download.SongList.Problem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SongListTest {
    private fun songs(text: String, titleFirst: Boolean = false) =
        SongList.parse(text, titleFirst).entries.map { (it as Song).artist to it.title }

    @Test fun `one song per line, blank lines ignored`() =
        assertEquals(
            listOf("Daft Punk" to "One More Time", "Zero 7" to "Passing By"),
            songs("Daft Punk - One More Time\r\n\r\n   \n  Zero 7 - Passing By  \n"),
        )

    @Test fun `nothing pasted is an empty list`() {
        val p = SongList.parse(" \n ")
        assertTrue(p.entries.isEmpty() && p.unreadable.isEmpty()); assertEquals(0, p.repeats)
    }

    @Test fun `numbers and bullets in front are dropped`() {
        for (front in listOf("1. ", "01) ", "12: ", "#3 ", "- ", "* ", "• ", "– ", "- [ ] ", "- [x] ", "1. • "))
            assertEquals(listOf("Daft Punk" to "One More Time"), songs("${front}Daft Punk - One More Time"), front)
    }

    @Test fun `bare numbers are dropped only when they count the lines`() {
        val want = listOf("Daft Punk" to "One More Time", "Zero 7" to "Passing By")
        assertEquals(want, songs("1 Daft Punk - One More Time\n2 Zero 7 - Passing By"))
        assertEquals(want, songs("01 - Daft Punk - One More Time\n02 - Zero 7 - Passing By"))
        assertEquals(want, songs("1.Daft Punk - One More Time\n2.Zero 7 - Passing By"))
        assertEquals(want, songs("My party mix\n1 Daft Punk - One More Time\n2 Zero 7 - Passing By"))
    }

    @Test fun `bands whose name starts with a number keep it`() {
        assertEquals(listOf("50 Cent" to "In da Club"), songs("50 Cent - In da Club"))
        assertEquals(listOf("311" to "Amber", "1975" to "Robbers"), songs("311 - Amber\n1975 - Robbers"))
        assertEquals(listOf("2 Chainz" to "Birthday Song", "3 Doors Down" to "Kryptonite"), songs("2 Chainz - Birthday Song\n3 Doors Down - Kryptonite"))
        assertEquals(listOf("2 Chainz" to "Birthday Song"), songs("1. 2 Chainz - Birthday Song"))
    }

    @Test fun `times from a tracklist are dropped`() {
        val want = listOf("Daft Punk" to "One More Time", "Zero 7" to "Passing By")
        assertEquals(want, songs("00:00 Daft Punk - One More Time\n[1:05:20] Zero 7 - Passing By"))
        assertEquals(want, songs("1. 00:00 Daft Punk - One More Time\n2. 05:20 Zero 7 - Passing By"))
        assertEquals(want, songs("Daft Punk - One More Time (5:20)\nZero 7 - Passing By [4:33]"))
        assertEquals(want, songs("Daft Punk - One More Time 5:20\nZero 7 - Passing By 4:33"))
    }

    @Test fun `a title that ends in a time keeps it`() =
        assertEquals(listOf("Elbow" to "Weather to Fly 5:15", "Zero 7" to "Passing By"), songs("Elbow - Weather to Fly 5:15\nZero 7 - Passing By"))

    @Test fun `any dash or a tab separates, a hyphen inside a name does not`() {
        assertEquals(listOf("Jay-Z" to "99 Problems"), songs("Jay-Z - 99 Problems"))
        for (sep in listOf(" – ", " — ", "—", "–", " -", "- ", "\t")) assertEquals(listOf("Jay-Z" to "99 Problems"), songs("Jay-Z${sep}99 Problems"), "[$sep]")
        assertEquals(listOf("Jay-Z" to "99 Problems", "a-ha" to "Take On Me"), songs("1\tJay-Z\t99 Problems\tThe Black Album\t3:55\n2\ta-ha\tTake On Me\tHunting High and Low\t3:45"))
    }

    @Test fun `title first swaps the two, and the artist is what follows the last dash`() {
        assertEquals(listOf("Daft Punk" to "One More Time"), songs("1. One More Time - Daft Punk", titleFirst = true))
        assertEquals(listOf("Oasis" to "Wonderwall - Live"), songs("Wonderwall - Live - Oasis", titleFirst = true))
        assertEquals(listOf("Oasis" to "Wonderwall - Live"), songs("Oasis - Wonderwall - Live"))
    }

    @Test fun `video labels and quotes go, version words and a closing apostrophe stay`() {
        assertEquals(listOf("Daft Punk" to "Around the World"), songs("Daft Punk - Around the World (Official Video) [HD]"))
        assertEquals(listOf("Daft Punk" to "Around the World (Radio Edit)"), songs("Daft Punk - \"Around the World (Radio Edit)\""))
        assertEquals(listOf("Mark Ronson" to "Feelin'"), songs("Mark Ronson - Feelin'"))
        assertEquals(listOf("Daft Punk" to "One More Time"), songs("“Daft Punk - One More Time”"))
    }

    @Test fun `invisible characters from web pages do not matter`() =
        assertEquals(listOf("Daft Punk" to "One More Time"), songs("\uFEFF1.\u00A0Daft\u00A0Punk\u00A0-\u00A0One More\u200B Time"))

    @Test fun `a line without a separator is shown back, not guessed`() {
        val p = SongList.parse("Stand by Me\nDaft Punk - One More Time\nDaft Punk -\n - One More Time")
        assertEquals(1, p.entries.size)
        assertEquals(listOf("Stand by Me", "Daft Punk -", "- One More Time"), p.unreadable.map { it.text })
        assertTrue(p.unreadable.all { it.problem == Problem.NO_SEPARATOR })
    }

    @Test fun `song links are taken as they are`() {
        val p = SongList.parse("1. https://open.spotify.com/track/abc123?si=x\nOne More Time by Daft Punk https://music.youtube.com/watch?v=vx6p53IIcxU&list=RDAMVM1\nhttps://spotify.link/xyz")
        assertEquals(listOf<SongList.Entry>(Link("https://open.spotify.com/track/abc123"), Link("https://music.youtube.com/watch?v=vx6p53IIcxU"), Link("https://spotify.link/xyz")), p.entries)
    }

    @Test fun `playlist, album and artist links are turned away`() {
        val p = SongList.parse("https://open.spotify.com/playlist/abc\nhttps://www.youtube.com/playlist?list=PL1\nhttps://open.spotify.com/album/abc\nhttps://open.spotify.com/artist/abc")
        assertTrue(p.entries.isEmpty())
        assertEquals(List(4) { Problem.NOT_ONE_SONG }, p.unreadable.map { it.problem })
    }

    @Test fun `a song listed twice is taken once, another version is not a repeat`() {
        val p = SongList.parse("Daft Punk - One More Time\ndaft punk – one more time (Official Video)\nDaft Punk - One More Time (Live)\nhttps://youtu.be/vx6p53IIcxU\nhttps://music.youtube.com/watch?v=vx6p53IIcxU")
        assertEquals(3, p.entries.size)
        assertEquals(2, p.repeats)
    }

    @Test fun `the search text names artist and title`() =
        assertEquals("Daft Punk - One More Time", Song("Daft Punk", "One More Time").source)

    @Test fun `songs already waiting are left out`() {
        val list = SongList.parse("Daft Punk - One More Time\nZero 7 - Passing By\nhttps://youtu.be/vx6p53IIcxU").entries
        val waiting = listOf(SongList.key("daft punk - one more time", "One More Time", "Daft Punk"), SongList.key("https://www.youtube.com/watch?v=vx6p53IIcxU", null, null))
        assertEquals(listOf<SongList.Entry>(Song("Zero 7", "Passing By")), list.filter { it.key !in waiting })
    }

    @Test fun `a thousand lines keep their order`() {
        val got = songs((1..1000).joinToString("\n") { "$it. Artist $it - Song $it" })
        assertEquals((1..1000).map { "Artist $it" to "Song $it" }, got)
    }

    @Test fun `one odd line does not stop the numbers of the others from being dropped`() {
        val want = listOf("Daft Punk" to "One More Time", "Zero 7" to "Passing By")
        val gap = SongList.parse("1 Daft Punk - One More Time\n2 Stand by Me\n3 Zero 7 - Passing By")
        assertEquals(want, gap.entries.map { (it as Song).artist to it.title }); assertEquals(1, gap.unreadable.size)
        for (link in listOf("https://youtu.be/vx6p53IIcxU\n2", "2 https://youtu.be/vx6p53IIcxU\n3"))
            assertEquals(want, SongList.parse("1 Daft Punk - One More Time\n$link Zero 7 - Passing By").entries.filterIsInstance<Song>().map { it.artist to it.title })
    }

    @Test fun `the heading of a table is not a song`() {
        val p = SongList.parse("#\tArtist\tTitle\tTime\n1\tJay-Z\t99 Problems\t3:55\n2\ta-ha\tTake On Me\t3:45")
        assertEquals(listOf<SongList.Entry>(Song("Jay-Z", "99 Problems"), Song("a-ha", "Take On Me")), p.entries)
        assertEquals(1, p.unreadable.size)
    }

    @Test fun `an album's track list has no artists, so its numbers are not taken for them`() {
        val p = SongList.parse("01 - One More Time\n02 - Aerodynamic")
        assertTrue(p.entries.isEmpty()); assertEquals(2, p.unreadable.size)
    }

    @Test fun `quotes around each name go and apostrophes stay single`() {
        assertEquals(listOf("Daft Punk" to "One More Time"), songs("\"Daft Punk\" - \"One More Time\""))
        assertEquals(listOf("Mark Ronson" to "Feelin’"), songs("Mark Ronson - Feelin’"))
        assertEquals(listOf("Mark Ronson" to "Feelin'"), songs("Mark Ronson - Feelin' (Official Video)"))
        assertEquals(listOf("Fleetwood Mac" to "Don't Stop"), songs("Fleetwood Mac - 'Don't Stop'"))
    }

    @Test fun `a dash before the length goes with it`() =
        assertEquals(listOf("Daft Punk" to "One More Time", "Zero 7" to "Passing By"), songs("Daft Punk - One More Time - 5:20\nZero 7 - Passing By - 4:33"))

    @Test fun `two links on one line are two songs`() =
        assertEquals(2, SongList.parse("https://youtu.be/vx6p53IIcxU https://open.spotify.com/track/abc123").entries.size)
}
