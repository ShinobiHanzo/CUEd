package dev.cued.core.tag

/** Writing over a song's own file: check the result, and put the original back when it is not good. */
object SafeWrite {
    sealed class Result {
        data object Written : Result()
        /** The write failed for [reason]; [restored] says whether the original is back in place. */
        data class Undone(val reason: String, val restored: Boolean) : Result()
    }

    /**
     * [check] returns what is wrong with the written file, or null. A
     * SecurityException means the file was never opened (Android wants the
     * user's consent first), so it is passed on and nothing is restored.
     */
    fun run(write: () -> Unit, check: () -> String?, restore: () -> Unit): Result {
        val problem = try { write(); check() } catch (e: SecurityException) { throw e } catch (e: Exception) { e.message ?: e.toString() }
        if (problem == null) return Result.Written
        return Result.Undone(problem, restored = runCatching(restore).isSuccess)
    }
}
