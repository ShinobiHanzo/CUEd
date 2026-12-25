package dev.cued.core.update

/** Which published build to offer: stable ones to everybody, betas only to people who asked for them. */
object UpdateChannel {
    /** One published release. [prerelease] is GitHub's own mark; [item] is whatever the caller needs back. */
    data class Listed<T>(val version: AppVersion, val prerelease: Boolean, val item: T) {
        val isBeta: Boolean get() = prerelease || version.isBeta
    }

    data class Offer<T>(
        /** The newest build above the installed one, or null when there is nothing to install. */
        val newest: Listed<T>?,
        /** When [newest] is a beta: the newest stable build above the installed one, to pick instead. */
        val stableInstead: Listed<T>?,
        val latestStable: Listed<T>?,
        /** The newest beta, unless its stable version is already out. */
        val latestBeta: Listed<T>?,
    )

    fun <T> pick(installed: AppVersion, listed: List<Listed<T>>, betas: Boolean): Offer<T> {
        val stable = listed.filter { !it.isBeta }.maxByOrNull { it.version }
        val beta = if (betas) listed.filter { it.isBeta }.maxByOrNull { it.version }?.takeIf { stable == null || it.version > stable.version } else null
        val newer = listOfNotNull(beta, stable).filter { it.version > installed }
        val newest = newer.firstOrNull()
        return Offer(newest, newer.firstOrNull { !it.isBeta }.takeIf { newest?.isBeta == true }, stable, beta)
    }
}
