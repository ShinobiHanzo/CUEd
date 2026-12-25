package dev.cued.core

import dev.cued.core.download.YouTubePause
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YouTubePauseTest {
    private val min = 60_000L
    private val t0 = 1_000_000_000L

    @Test fun nothingWaitsUntilYouTubeRefuses() {
        val p = YouTubePause()
        assertEquals(0, p.waitMs(t0, "wifi"))
        assertFalse(p.holding)
    }

    @Test fun aRefusalStopsAskingForAWhile() {
        val p = YouTubePause()
        p.refused(t0, "wifi")
        assertTrue(p.holding)
        assertEquals(15 * min, p.waitMs(t0, "wifi"))
        assertEquals(5 * min, p.waitMs(t0 + 10 * min, "wifi"))
        assertEquals(0, p.waitMs(t0 + 15 * min, "wifi"))
    }

    @Test fun eachFurtherRefusalWaitsLongerUpToSixHours() {
        val p = YouTubePause()
        var now = t0
        val waits = List(7) { p.refused(now, "wifi"); p.waitMs(now, "wifi").also { now += it } / min }
        assertEquals(listOf<Long>(15, 30, 60, 120, 240, 360, 360), waits)
    }

    /** Two jobs refused together are one refusal, not two steps up. */
    @Test fun refusalsAtTheSameMomentCountOnce() {
        val p = YouTubePause()
        p.refused(t0, "wifi"); p.refused(t0 + 2_000, "wifi")
        assertEquals(15 * min, p.waitMs(t0, "wifi"))
    }

    @Test fun anotherNetworkMayAskAtOnce() {
        val p = YouTubePause()
        p.refused(t0, "wifi")
        assertEquals(0, p.waitMs(t0 + min, "mobile"))
        assertEquals(14 * min, p.waitMs(t0 + min, "wifi"))
        p.refused(t0 + min, "mobile")
        assertEquals(15 * min, p.waitMs(t0 + min, "mobile")) // a first refusal there
    }

    /** Losing the connection is not another network: jobs would go out, find no internet and fail. */
    @Test fun noNetworkAtAllKeepsWaiting() {
        val p = YouTubePause()
        p.refused(t0, "wifi")
        assertEquals(14 * min, p.waitMs(t0 + min, null))
        assertEquals(min, p.waitMs(t0 + 60 * min, null))
        p.answered()
        assertEquals(0, p.waitMs(t0 + 60 * min, null))
    }

    @Test fun anAnswerClearsEverything() {
        val p = YouTubePause()
        p.refused(t0, "wifi"); p.refused(t0 + 15 * min, "wifi")
        p.answered()
        assertFalse(p.holding)
        p.refused(t0 + 60 * min, "wifi")
        assertEquals(15 * min, p.waitMs(t0 + 60 * min, "wifi"))
    }

    /** The report in issue 3: Retry tapped three times in ten seconds, three refusals. */
    @Test fun tryNowKeepsAMinuteBetweenAttempts() {
        val p = YouTubePause()
        p.refused(t0, "wifi")
        p.tryNow(t0 + 4_000)
        assertEquals(56_000, p.waitMs(t0 + 4_000, "wifi"))
        p.tryNow(t0 + 6_000)
        assertEquals(54_000, p.waitMs(t0 + 6_000, "wifi"))
        val q = YouTubePause()
        q.refused(t0, "wifi")
        q.tryNow(t0 + 5 * min)
        assertEquals(0, q.waitMs(t0 + 5 * min, "wifi"))
        q.refused(t0 + 5 * min, "wifi")
        assertEquals(30 * min, q.waitMs(t0 + 5 * min, "wifi"))
    }

    @Test fun aClockSetBackDoesNotWaitForDays() {
        val p = YouTubePause()
        p.refused(t0, "wifi")
        assertTrue(p.waitMs(t0 - 48 * 60 * min, "wifi") <= 15 * min)
    }
}
