package dev.cued.core.download

/**
 * When to ask YouTube again after it refused a network ("Sign in to confirm you're not a bot").
 *
 * Such a refusal is about the network, not the song, and passes by itself; asking again and again
 * only prolongs it. So everything waits together: 15 minutes, then longer each time, up to six
 * hours. Another network may be asked at once, and one answer clears the lot.
 */
class YouTubePause {
    private var strikes = 0
    private var refusedAt = 0L
    private var until = 0L
    private var network: String? = null

    /** A refusal is on record. It stays so until YouTube answers again, even when the wait is over. */
    val holding: Boolean @Synchronized get() = strikes > 0

    @Synchronized fun refused(now: Long, on: String?) {
        val same = strikes > 0 && on == network
        if (same && now - refusedAt in 0 until SPACING_MS) return
        strikes = if (same) strikes + 1 else 1
        network = on
        refusedAt = now
        until = now + step()
    }

    @Synchronized fun answered() { strikes = 0; until = 0L; network = null }

    /** How long to leave YouTube alone on network [on]; 0 when it may be asked. Null means offline, which is no reason to try. */
    @Synchronized fun waitMs(now: Long, on: String?): Long = when {
        strikes == 0 -> 0L
        on == null -> (until - now).coerceIn(SPACING_MS, step())
        on != network -> 0L
        else -> (until - now).coerceIn(0L, step())
    }

    /** The person wants to try right now: allowed, a minute after the last refusal at the earliest. */
    @Synchronized fun tryNow(now: Long) { if (strikes > 0) until = minOf(until, maxOf(now, refusedAt + SPACING_MS)) }

    private fun step(): Long = STEPS_MIN[(strikes - 1).coerceIn(0, STEPS_MIN.size - 1)] * 60_000L

    private companion object {
        val STEPS_MIN = longArrayOf(15, 30, 60, 120, 240, 360)
        const val SPACING_MS = 60_000L
    }
}
