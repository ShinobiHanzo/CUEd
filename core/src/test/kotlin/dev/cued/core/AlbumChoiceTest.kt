package dev.cued.core

import dev.cued.core.library.AlbumChoice
import dev.cued.core.library.AlbumChoice.Edition
import dev.cued.core.library.AlbumChoice.Take
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AlbumChoiceTest {
    private fun album(title: String, date: String? = null, status: String? = "Official", type: String? = "Album", vararg secondary: String) = Edition(title, status, type, secondary.toList(), date, title)
    private fun take(vararg editions: Edition<String>, title: String = "Passing By", sec: Int? = null, note: String = "", score: Int = 100) = Take(title, sec, note, score, editions.toList())
    private fun pick(title: String, sec: Int?, vararg takes: Take<String>) = AlbumChoice.pick(title, sec, takes.toList())

    private val debaser = take(album("2004-04-21: Debaser, Stockholm, Sweden", "2004-04-21", "Bootleg", "Album", "Live"), sec = 301)
    private val falls = take(album("When It Falls", "2004-03-01"), sec = 268)

    /** The report: both recordings score 100 and the bootleg's came first. */
    @Test fun theStudioAlbumWinsOverALiveBootleg() {
        assertEquals("When It Falls", pick("Passing By", 268, debaser, falls)?.edition?.item)
        assertEquals("When It Falls", pick("Passing By", null, debaser, falls)?.edition?.item)
        assertEquals("When It Falls", pick("Passing By", 301, debaser, falls)?.edition?.item) // a video as long as the live take is still not the bootleg
    }

    @Test fun noAlbumIsBetterThanABootleg() {
        val p = pick("Passing By", 268, debaser)
        assertNull(p?.edition)
        assertEquals("Passing By", p?.take?.title) // the names are still usable
    }

    @Test fun liveIsKnownByTypeNoteOrBootlegName() {
        for (t in listOf(
            take(album("Live at Leeds", "1970", secondary = arrayOf("Live"))),
            take(album("Some Night", "1970"), note = "live, 1970-02-14: Leeds, UK"),
            take(album("1970-02-14: University of Leeds, UK", "1970", status = null)),
        )) assertNull(pick("Passing By", null, t)?.edition)
    }

    @Test fun aLiveSongMayComeFromALiveAlbum() {
        val official = take(album("Simple Things Live", "2005", secondary = arrayOf("Live")), title = "Passing By (live)", sec = 301)
        val studio = falls
        assertEquals("Simple Things Live", pick("Passing By (Live)", 301, studio, official)?.edition?.item)
        assertNull(pick("Passing By (Live)", 301, studio)?.edition) // nor the other way round
        assertEquals("Simple Things Live", pick("Passing By (Live)", 301, take(album("2004: Bootleg", "2004", "Bootleg", "Album", "Live"), sec = 301), official)?.edition?.item)
    }

    @Test fun theVersionWithTheRightLengthDecides() {
        val single = take(album("Waiting Line", "2001", type = "Single"), sec = 215)
        val long = take(album("Simple Things", "2001"), sec = 275)
        assertEquals("Waiting Line", pick("Passing By", 215, long, single)?.edition?.item)
        assertEquals("Simple Things", pick("Passing By", 274, single, long)?.edition?.item)
        assertEquals("Simple Things", pick("Passing By", null, single, long)?.edition?.item)
    }

    @Test fun anotherVersionOfTheSongIsNotIt() {
        val remix = take(album("Remixes", "2002"), title = "Passing By (Some Remix)", sec = 268)
        assertEquals("When It Falls", pick("Passing By", 268, remix, falls)?.edition?.item)
        assertNull(pick("Passing By", 268, remix)?.edition)
    }

    /** "Live" as a plain word of the title says nothing about a concert. */
    @Test fun aSongCalledLiveSomethingIsNotAConcert() {
        val studio = take(album("Definitely Maybe", "1994"), title = "Live Forever", sec = 276)
        val concert = take(album("Familiar to Millions", "1993", secondary = arrayOf("Live")), title = "Live Forever", sec = 276)
        val tape = take(album("1993-05-31: King Tut's, Glasgow, UK", "1993", "Bootleg"), title = "Live Forever", sec = 276)
        assertEquals("Definitely Maybe", pick("Live Forever", 276, tape, concert, studio)?.edition?.item)
        assertNull(pick("Live Forever", 276, tape, concert)?.edition)
        for (t in listOf("Passing By - Live at Glastonbury", "Passing By [Live]", "Passing By (Live from Leeds)")) assertNull(pick(t, 268, falls)?.edition, t)
    }

    /** MusicBrainz often says "radio edit" in a note, or not at all; the song still belongs to that release. */
    @Test fun anEditMayTakeTheReleaseOfThePlainTitle() {
        assertEquals("When It Falls", pick("Passing By (Radio Edit)", 268, falls)?.edition?.item)
        assertNull(pick("Passing By (Some Remix)", 268, falls)?.edition)
    }

    @Test fun albumsBeforeSinglesBeforeCompilationsAndTheFirstPressing() {
        val t = take(
            album("Chillout Hits", "1999", secondary = arrayOf("Compilation")), album("When It Falls", "2010"), album("The EP", "2003", type = "EP"),
            album("When It Falls (first)", "2004"), album("Promo", "2003", status = "Promotion"), album("Undated"), sec = 268,
        )
        assertEquals("When It Falls (first)", pick("Passing By", 268, t)?.edition?.item)
        assertEquals("Chillout Hits", pick("Passing By", 268, take(album("Chillout Hits", "1999", secondary = arrayOf("Compilation"))))?.edition?.item)
    }

    @Test fun weakMatchesAreLeftAlone() {
        assertNull(pick("Passing By", 268, take(album("When It Falls"), score = 60)))
        assertNull(pick("Passing By", 268))
    }

    /** The search matches a phrase, so a longer title by the same artist scores high too. */
    @Test fun aLongerTitleIsAnotherSong() {
        val other = take(album("Other Songs", "1999"), title = "Just Passing By", sec = 268)
        assertEquals("When It Falls", pick("Passing By", 268, other, take(album("When It Falls", "2004"), sec = 280))?.edition?.item)
        assertNull(pick("Passing By", 268, other))
        for ((ours, theirs) in listOf("Don't Stop" to "Don’t Stop (album version)", "(I Can't Get No) Satisfaction" to "Satisfaction", "Song - Remastered 2011" to "Song", "Song (feat. X)" to "Song"))
            assertEquals("A", pick(ours, 200, take(album("A"), title = theirs, sec = 200))?.edition?.item, ours)
    }

    /** What the log shows working today must stay as it is. */
    @Test fun albumsThatWereRightStayRight() {
        assertEquals("TAHOE", pick("SOS", 180, take(album("SOS", "2025", type = "Single"), album("TAHOE", "2026"), title = "SOS", sec = 180))?.edition?.item)
    }
}
