package dev.cued.core

import dev.cued.core.download.Duplicates
import dev.cued.core.download.Duplicates.Owned
import dev.cued.core.download.Duplicates.Request
import dev.cued.core.share.SourceLinks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DuplicatesTest {
    private val yt = "https://music.youtube.com/watch?v=vx6p53IIcxU"

    @Test fun `one key for every way of writing a video link`() {
        for (u in listOf(yt, "$yt&si=abc", "https://youtu.be/vx6p53IIcxU?t=4", "https://www.youtube.com/watch?list=PL1&v=vx6p53IIcxU", "https://www.youtube.com/shorts/vx6p53IIcxU", "vx6p53IIcxU".let { "https://m.youtube.com/watch?v=$it" }))
            assertEquals("yt:vx6p53IIcxU", SourceLinks.trackKey(u), u)
        assertEquals("spotify:abc123", SourceLinks.trackKey("https://open.spotify.com/intl-de/track/abc123?si=x"))
        assertEquals("spotify:abc123", SourceLinks.trackKey("spotify:track:abc123"))
        for (u in listOf("https://open.spotify.com/album/abc", "https://www.youtube.com/playlist?list=PL1", "bbno$ - inshallah", "", null)) assertNull(SourceLinks.trackKey(u), "$u")
    }

    @Test fun `a double tap is one request`() {
        val play = Request(yt, "inshallah", "bbno$")
        val download = Request("bbno$ - inshallah", "inshallah", "bbno$")
        assertTrue(Duplicates.sameRequest(play, download))
        assertTrue(Duplicates.sameRequest(play, Request("https://youtu.be/vx6p53IIcxU", null, null)))
        assertTrue(Duplicates.sameRequest(Request("daft punk one more time", null, null), Request("Daft Punk  one more time ", null, null)))
    }

    @Test fun `different requests stay apart`() {
        assertFalse(Duplicates.sameRequest(Request("a", "inshallah", "bbno$"), Request("b", "inshallah", "Somebody")))
        assertFalse(Duplicates.sameRequest(Request("a", "One More Time", "Daft Punk"), Request("b", "One More Time (Live)", "Daft Punk")))
        // Two links that name two different tracks are left to the length check once both are known.
        assertFalse(Duplicates.sameRequest(Request("https://open.spotify.com/track/1", "Song", "A"), Request("https://open.spotify.com/track/2", "Song", "A")))
        assertFalse(Duplicates.sameRequest(Request("", null, null), Request("", null, null)))
    }

    private val library = listOf(
        Owned(1, "inshallah", "Release", 149, yt),
        Owned(2, "Shake It Loose - Shameless Remix", "Dolphin Boy", 337, "https://open.spotify.com/track/54x"),
        Owned(3, "One More Time", "Daft Punk", 320, null),
    )

    @Test fun `a video that is already here is found whatever it was named`() =
        assertEquals(1L, Duplicates.find(Owned(0, "inshallah", "bbno$", 149, "https://youtu.be/vx6p53IIcxU"), library)?.id)

    @Test fun `the same song from another source is found by name, version and length`() {
        assertEquals(2L, Duplicates.find(Owned(0, "Shake It Loose (Shameless Remix)", "Dolphin Boy", 338, "https://youtu.be/CfF5JxAgFG0"), library)?.id)
        assertNull(Duplicates.find(Owned(0, "Shake It Loose", "Dolphin Boy", 337, "https://youtu.be/AAAAAAAAAAA"), library))
        assertNull(Duplicates.find(Owned(0, "One More Time", "Daft Punk", 324, null), library))
    }

    @Test fun `copies are grouped once each`() {
        val songs = listOf(
            Owned(1, "inshallah", "bbno$", 149, yt), Owned(2, "inshallah", "bbno$", 149, null), Owned(3, "Hello", "Adele", 295, null),
            Owned(4, "inshallah (Live)", "bbno$", 149, null), Owned(5, "whatever", "x", 149, yt),
        )
        assertEquals(listOf(setOf(1L, 2L, 5L)), Duplicates.groups(songs).map { g -> g.map { it.id }.toSet() })
    }

    @Test fun `a link noted on the wrong song does not make two different songs copies`() {
        // Older versions could stamp one job's link on every song that arrived with it; the length gives it away.
        val stamped = Owned(6, "Hello", "Adele", 295, yt)
        assertEquals(emptyList(), Duplicates.groups(listOf(library[0], stamped)))
        assertNull(Duplicates.find(Owned(0, "inshallah", "bbno$", 149, yt), listOf(stamped)))
        assertEquals(6L, Duplicates.find(Owned(0, "", "", null, yt), listOf(stamped))?.id) // nothing to compare with yet: ask, "Download anyway" is there
    }

    @Test fun `unnamed songs are never grouped by name`() =
        assertEquals(emptyList(), Duplicates.groups(listOf(Owned(1, "Untitled", "Unknown artist", 60, null), Owned(2, "Untitled", "Unknown artist", 60, null))))

    @Test fun `the copy with the most history is kept`() {
        val a = Duplicates.History(1, plays = 0, favourite = false, playlists = 0, hasLink = true, addedAt = 1)
        assertEquals(2L, Duplicates.keep(listOf(a, a.copy(id = 2, plays = 5, hasLink = false, addedAt = 9))))
        assertEquals(2L, Duplicates.keep(listOf(a.copy(plays = 5), a.copy(id = 2, favourite = true))))
        assertEquals(2L, Duplicates.keep(listOf(a.copy(plays = 5), a.copy(id = 2, playlists = 1))))
        assertEquals(1L, Duplicates.keep(listOf(a.copy(id = 2, addedAt = 5), a)))
    }
}
