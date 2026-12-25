package dev.cued.app.download.native

import dev.cued.app.util.DebugLog
import dev.cued.core.download.YouTubePause
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.io.IOException

/** YouTube refused the network, not the song: waiting or another network helps, asking again does not. */
class YouTubeBlocked(cause: Throwable? = null) : IOException(
    "YouTube is refusing this network for now (\"Sign in to confirm you're not a bot\"). It passes by itself, and another network (mobile data or Wi-Fi) often works at once.", cause,
)

/**
 * Every request for a video goes through here, whichever screen asks: once YouTube has refused
 * the network, nothing is sent until [YouTubePause] says so.
 */
object YouTubeGate {
    private val pause = YouTubePause()
    /** Identifies the network in use; set once at start-up. */
    @Volatile var network: () -> String? = { null }

    val holding: Boolean get() = pause.holding
    fun waitMs(): Long = pause.waitMs(System.currentTimeMillis(), network())
    fun tryNow() = pause.tryNow(System.currentTimeMillis())

    /** A request for a video. Its answer also proves that the network is welcome again. */
    fun <T> video(ask: () -> T): T {
        if (waitMs() > 0) throw YouTubeBlocked()
        return watch(ask).also { pause.answered() }
    }

    /** Any other request (search, playlist): not held back, since YouTube still answers those, but a refusal counts. */
    fun <T> watch(ask: () -> T): T {
        val on = network()
        return try { ask() } catch (e: Exception) {
            if (!isRefusal(e)) throw e
            pause.refused(System.currentTimeMillis(), on)
            DebugLog.w("yt", "refused on this network; next try in ${waitMs() / 60_000} min", e)
            throw YouTubeBlocked(e)
        }
    }

    private fun isRefusal(e: Exception): Boolean {
        val m = e.message.orEmpty()
        return e is SignInConfirmNotBotException || e is ReCaptchaException || m.contains("not a bot", true) || m.contains("needs to be reloaded", true)
    }
}
