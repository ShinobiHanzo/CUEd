package dev.cued.core

import dev.cued.core.download.Recording
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What counts as the same song, and what must never be merged. */
class RecordingTest {
    private fun same(t1: String, a1: String, d1: Int?, t2: String, a2: String, d2: Int?) =
        Recording.same(Recording.Song(t1, a1, d1), Recording.Song(t2, a2, d2))

    @Test fun `the same song from two sources matches`() {
        assertTrue(same("inshallah", "bbno$", 149, "inshallah", "bbno$", 149))
        assertTrue(same("Shake It Loose - Shameless Remix", "Dolphin Boy", 337, "Shake It Loose (Shameless Remix)", "Dolphin Boy", 337))
        assertTrue(same("why is miku like this", "bbno$, tommy.", 166, "why is miku like this", "bbno$", 166))
    }

    @Test fun `labels that do not change the recording are ignored`() {
        assertTrue(same("Around the World", "Daft Punk", 429, "Around the World (Official Video) [HD]", "Daft Punk", 430))
        assertTrue(same("Around the World", "Daft Punk", 429, "Around the World - 2011 Remaster", "Daft Punk", 429))
        assertTrue(same("Around the World", "Daft Punk", 429, "Around the World (Remastered 2011)", "Daft Punk", 429))
        assertTrue(same("Get Lucky", "Daft Punk", 369, "Get Lucky (feat. Pharrell Williams)", "Daft Punk", 369))
        assertTrue(same("Get Lucky", "Daft Punk", 369, "Get Lucky ft. Pharrell Williams", "Daft Punk feat. Pharrell Williams", 369))
        assertTrue(same("Bad", "Artist", 200, "Bad (Explicit)", "Artist", 200))
    }

    @Test fun `other versions stay separate even at the same length`() {
        for (v in listOf("(Live)", "(Live at Wembley)", "- Live", "(Remix)", "(Acoustic)", "(Sped Up)", "(Slowed + Reverb)", "(Extended Mix)", "(Radio Edit)", "(Instrumental)", "(Clean)", "(Demo)", "(Nightcore)", "(Taylor's Version)"))
            assertFalse(same("One More Time", "Daft Punk", 320, "One More Time $v", "Daft Punk", 320), v)
        assertFalse(same("Around the World (Alpha Remix)", "Daft Punk", 320, "Around the World (Beta Remix)", "Daft Punk", 320))
        assertFalse(same("Get Lucky (feat. Pharrell Williams) [Live]", "Daft Punk", 369, "Get Lucky (feat. Pharrell Williams)", "Daft Punk", 369))
    }

    @Test fun `the length must agree within three seconds`() {
        assertTrue(same("Intro", "Artist", 100, "Intro", "Artist", 103))
        assertFalse(same("Intro", "Artist", 100, "Intro", "Artist", 104))
        assertFalse(same("Intro", "Artist", null, "Intro", "Artist", 100))
        assertFalse(same("Intro", "Artist", 0, "Intro", "Artist", 0))
    }

    @Test fun `the same title by somebody else stays separate`() {
        assertFalse(same("Hello", "Adele", 295, "Hello", "Lionel Richie", 295))
        assertFalse(same("inshallah", "bbno$", 149, "inshallah", "Release", 149))
    }

    @Test fun `artist names made only of symbols match themselves and nobody else`() {
        assertTrue(same("Vultures", "¥$", 200, "Vultures", "¥$", 200))
        assertFalse(same("Vultures", "¥$", 200, "Vultures", "Adele", 200))
        assertFalse(same("Vultures", "!!!", 200, "Vultures", "¥$", 200))
    }

    @Test fun `titles made only of symbols match themselves and nothing else`() {
        assertTrue(same("???", "Artist", 200, "???", "Artist", 200))
        assertFalse(same("???", "Artist", 200, "!!!", "Artist", 200))
    }

    @Test fun `non latin titles are compared, not dropped`() {
        assertTrue(same("夜に駆ける", "YOASOBI", 261, "夜に駆ける", "YOASOBI", 261))
        assertFalse(same("夜に駆ける", "YOASOBI", 261, "群青", "YOASOBI", 261))
    }

    @Test fun `credits split into names without breaking band names`() {
        assertEquals(listOf("bbno$", "tommy."), Recording.splitArtists("bbno$, tommy."))
        assertEquals(listOf("Tyler, The Creator"), Recording.splitArtists("Tyler, The Creator"))
        assertEquals(listOf("Earth, Wind & Fire"), Recording.splitArtists("Earth, Wind & Fire"))
        assertEquals(listOf("Daft Punk"), Recording.splitArtists(" Daft Punk "))
        assertEquals(emptyList(), Recording.splitArtists("  "))
    }
}
