package dev.cued.core

import dev.cued.core.download.Duplicates.Owned
import dev.cued.core.download.NameAudit
import dev.cued.core.download.NameAudit.Asked
import dev.cued.core.download.NameAudit.Listed
import kotlin.test.Test
import kotlin.test.assertEquals

/** The offline half of "Check song names": which saved songs the phone itself can already correct. */
class NameAuditTest {
    private val yt = "https://music.youtube.com/watch?v=vx6p53IIcxU"
    private val first = Owned(493, "inshallah", "Release", 149, yt)
    private val second = Owned(494, "inshallah", "Release", 149, null)
    private val miku = Owned(495, "why is miku like this", "bbnogames", 166, null)

    @Test fun `the three saves from issue 2 are corrected from the download list`() {
        val asked = listOf(
            Asked(yt, "inshallah", "bbno$", setOf(493), fromPlaylist = false),
            Asked("bbno$ - inshallah", "inshallah", "bbno$", setOf(494), fromPlaylist = false),
            Asked("bbno$, tommy. - why is miku like this", "why is miku like this", "bbno$, tommy.", setOf(495), fromPlaylist = false),
        )
        val fixes = NameAudit.fixes(listOf(first, second, miku), asked, emptyList())
        assertEquals(listOf(493L to "bbno$", 494L to "bbno$", 495L to "bbno$, tommy."), fixes.map { it.id to it.artist })
        assertEquals(listOf("inshallah", "inshallah", "why is miku like this"), fixes.map { it.title })
    }

    @Test fun `without the download list the release lists still know the artist`() {
        val listed = listOf(Listed("inshallah", "bbno$", 150), Listed("why is miku like this", "bbno$, tommy.", 166))
        assertEquals(listOf("bbno$", "bbno$, tommy."), NameAudit.fixes(listOf(first, miku), emptyList(), listed).map { it.artist })
    }

    @Test fun `a release list never renames a song by a different real artist`() {
        val hello = Owned(1, "Hello", "Adele", 295, null)
        assertEquals(emptyList(), NameAudit.fixes(listOf(hello), emptyList(), listOf(Listed("Hello", "Lionel Richie", 295))))
    }

    @Test fun `two listed artists for one title and length means no answer`() =
        assertEquals(emptyList(), NameAudit.fixes(listOf(first), emptyList(), listOf(Listed("inshallah", "bbno$", 149), Listed("inshallah", "Somebody", 149))))

    @Test fun `correct songs are left alone`() {
        val ok = Owned(1, "inshallah", "bbno$", 149, yt)
        assertEquals(emptyList(), NameAudit.fixes(listOf(ok), listOf(Asked(yt, "inshallah", "bbno$", setOf(1), false)), emptyList()))
        // Fewer or more credited guests is not a wrong name.
        assertEquals(emptyList(), NameAudit.fixes(listOf(Owned(1, "x", "bbno$", 149, yt)), listOf(Asked(yt, "x", "bbno$, tommy.", setOf(1), false)), emptyList()))
    }

    @Test fun `old playlist jobs carried the channel as the artist and are not believed`() {
        val good = Owned(1, "Rockstar", "Nickelback", 252, "https://youtu.be/AAAAAAAAAAA")
        assertEquals(emptyList(), NameAudit.fixes(listOf(good), listOf(Asked("https://youtu.be/AAAAAAAAAAA", "Rockstar", "LyricsHub", setOf(1), fromPlaylist = true)), emptyList()))
    }

    @Test fun `a placeholder never replaces a name`() =
        assertEquals(emptyList(), NameAudit.fixes(listOf(Owned(1, "x", "Somebody", 100, yt)), listOf(Asked(yt, "x", "Unknown artist", setOf(1), false)), emptyList()))

    @Test fun `a song renamed by hand to another title is not matched by a loose job`() =
        assertEquals(emptyList(), NameAudit.fixes(listOf(Owned(1, "My own title", "Me", 149, null)), listOf(Asked("bbno$ - inshallah", "inshallah", "bbno$", setOf(1), false)), emptyList()))

    @Test fun `only unexplained songs from YouTube are worth a lookup`() {
        val spotify = Owned(3, "Hello", "Adele", 295, "https://open.spotify.com/track/1")
        assertEquals(listOf(493L, 494L), NameAudit.worthLookup(listOf(first, second, miku, spotify), fixed = setOf(495)).map { it.id })
    }
}
