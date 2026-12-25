package dev.cued.core.update

/**
 * A CUEd version, read from a release tag (`v0.3.6`, `beta-0.3.6-2`) or from the name built into
 * the app (`0.3.6`, `0.3.6-beta.2`). A beta comes before the stable version it leads up to.
 *
 * Beta tags start with `beta-` on purpose: apps up to 0.3.5 ignore GitHub's pre-release mark and
 * would offer a `v0.3.6-beta.1` tag to everyone as version 0.3.6. They read `beta-…` as version 0.
 */
data class AppVersion(val numbers: List<Int>, val beta: Int? = null) : Comparable<AppVersion> {
    val isBeta: Boolean get() = beta != null

    /** The stable version this is, or leads up to: the changelog section it belongs to. */
    val base: String get() = numbers.joinToString(".")

    /** For the screen: "0.3.6" or "0.3.6 beta 2". */
    val label: String get() = if (beta == null) base else "$base beta $beta"

    override fun compareTo(other: AppVersion): Int {
        for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
            val d = (numbers.getOrNull(i) ?: 0).compareTo(other.numbers.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return (beta ?: Int.MAX_VALUE).compareTo(other.beta ?: Int.MAX_VALUE)
    }

    companion object {
        private val TAG = Regex("beta-(\\d+(?:\\.\\d+)+)-(\\d+)")
        private val NAME = Regex("v?(\\d+(?:\\.\\d+)+)(?:-beta\\.(\\d+))?")

        /** Null for anything that is not a CUEd version, so a stray tag is never offered. */
        fun parse(text: String): AppVersion? {
            val t = text.trim().removeSuffix("-debug")
            val m = TAG.matchEntire(t) ?: NAME.matchEntire(t) ?: return null
            val numbers = m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
            val beta = m.groupValues[2].ifEmpty { null }?.let { it.toIntOrNull() ?: return null }
            return AppVersion(numbers, beta)
        }
    }
}
