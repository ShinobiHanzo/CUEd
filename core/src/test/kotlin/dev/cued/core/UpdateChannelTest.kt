package dev.cued.core

import dev.cued.core.update.AppVersion
import dev.cued.core.update.UpdateChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateChannelTest {
    private fun v(s: String) = AppVersion.parse(s)!!
    private fun offer(installed: String, betas: Boolean, vararg tags: String) =
        UpdateChannel.pick(v(installed), tags.map { UpdateChannel.Listed(v(it), prerelease = it.startsWith("beta"), it) }, betas)

    @Test fun tagAndAppNamesMeanTheSameBuild() {
        assertEquals(v("0.3.6"), v("v0.3.6"))
        assertEquals(v("0.3.6-beta.2"), v("beta-0.3.6-2"))
        assertEquals(v("0.3.6-beta.2"), v("0.3.6-beta.2-debug"))
        assertEquals(v("0.1.0"), v("0.1.0-debug"))
        assertTrue(v("beta-0.3.6-1").isBeta)
        assertFalse(v("0.1.0-debug").isBeta)
        listOf("", "nightly", "beta-0.3.6", "beta-x-1", "v", "0.3.6-rc1").forEach { assertNull(AppVersion.parse(it), it) }
    }

    @Test fun labelsReadLikeWords() {
        assertEquals("0.3.6 beta 2", v("beta-0.3.6-2").label)
        assertEquals("0.3.6", v("v0.3.6").label)
        assertEquals("0.3.6", v("beta-0.3.6-2").base)
    }

    @Test fun aBetaComesBeforeItsStable() {
        val order = listOf("v0.3.5", "beta-0.3.6-1", "beta-0.3.6-2", "beta-0.3.6-10", "v0.3.6", "beta-0.3.10-1", "v0.3.10")
        assertEquals(order, order.shuffled(kotlin.random.Random(7)).sortedBy { v(it) })
        assertEquals(0, v("0.3").compareTo(v("0.3.0")))
    }

    @Test fun stableUsersNeverSeeABeta() {
        assertNull(offer("0.3.5", false, "beta-0.3.6-1", "v0.3.5").newest)
        assertEquals("v0.3.6", offer("0.3.5", false, "beta-0.3.7-1", "v0.3.6").newest?.item)
    }

    /** GitHub's own pre-release mark counts too, whatever the tag looks like. */
    @Test fun aReleaseMarkedPrereleaseIsABeta() {
        val marked = listOf(UpdateChannel.Listed(v("v0.4.0"), prerelease = true, "marked"))
        assertNull(UpdateChannel.pick(v("0.3.5"), marked, betas = false).newest)
        assertEquals("marked", UpdateChannel.pick(v("0.3.5"), marked, betas = true).newest?.item)
        val unmarked = listOf(UpdateChannel.Listed(v("beta-0.4.0-1"), prerelease = false, "unmarked"))
        assertNull(UpdateChannel.pick(v("0.3.5"), unmarked, betas = false).newest)
    }

    @Test fun betaUsersGetTheNextBetaAndThenTheStable() {
        assertEquals("beta-0.3.6-1", offer("0.3.5", true, "v0.3.5", "beta-0.3.6-1").newest?.item)
        assertEquals("beta-0.3.6-2", offer("0.3.6-beta.1", true, "v0.3.5", "beta-0.3.6-1", "beta-0.3.6-2").newest?.item)
        assertEquals("v0.3.6", offer("0.3.6-beta.2", true, "beta-0.3.6-2", "v0.3.6").newest?.item)
        assertNull(offer("0.3.6-beta.2", true, "v0.3.5", "beta-0.3.6-2").newest)
    }

    /** Switching betas off on a beta: wait for a stable that is newer, never offer the older one. */
    @Test fun leavingTheBetaWaitsForItsStable() {
        assertNull(offer("0.3.6-beta.1", false, "v0.3.5", "beta-0.3.6-2").newest)
        assertEquals("v0.3.6", offer("0.3.6-beta.1", false, "v0.3.6").newest?.item)
    }

    @Test fun stableStaysOnOfferBesideANewerBeta() {
        val o = offer("0.3.5", true, "v0.3.6", "beta-0.3.7-1", "v0.3.5")
        assertEquals("beta-0.3.7-1", o.newest?.item)
        assertEquals("v0.3.6", o.stableInstead?.item)
        assertNull(offer("0.3.6", true, "v0.3.6", "beta-0.3.7-1").stableInstead)
        assertNull(offer("0.3.5", true, "v0.3.6").stableInstead)
    }

    @Test fun bothChannelsAreNamedForTheScreen() {
        val o = offer("0.3.5", true, "v0.3.4", "v0.3.5", "beta-0.3.6-1", "beta-0.3.6-2")
        assertEquals("v0.3.5", o.latestStable?.item)
        assertEquals("beta-0.3.6-2", o.latestBeta?.item)
        assertNull(offer("0.3.6", true, "v0.3.6", "beta-0.3.6-2").latestBeta) // that beta is over
    }

    /** Apps up to 0.3.5 ignore the pre-release mark and read a version as the digits before the first '-'. */
    @Test fun oldAppsReadABetaTagAsVersionZero() {
        fun old(tag: String) = tag.removePrefix("v").substringBefore('-').removePrefix("v").split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        assertEquals(listOf(0), old("beta-0.3.6-1"))
        assertEquals(listOf(0, 3, 6), old("v0.3.6-beta.1")) // why the tag is not written this way
    }
}
