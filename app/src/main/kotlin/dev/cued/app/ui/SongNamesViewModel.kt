package dev.cued.app.ui

import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.cued.app.Graph
import dev.cued.app.data.SongNameCheck
import dev.cued.app.tagging.TrackFile
import dev.cued.app.ui.components.Artwork
import dev.cued.core.download.NameAudit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** State of the "Check song names" screen: what was found, what is ticked, and Android's permission questions. */
class SongNamesViewModel(graph: Graph) : ViewModel() {
    private val library = graph.library
    private val names = SongNameCheck(graph)

    private val _report = MutableStateFlow<SongNameCheck.Report?>(null)
    val report: StateFlow<SongNameCheck.Report?> = _report
    val busy = MutableStateFlow<String?>(null)
    val status = MutableStateFlow<String?>(null)
    /** Ids of ticked renames, and of the kept song of ticked duplicates. Nothing is ticked for the user. */
    val tickedNames = MutableStateFlow<Set<Long>>(emptySet())
    val tickedCopies = MutableStateFlow<Set<Long>>(emptySet())
    /** Android's own dialog to show; the screen launches it and answers with [consentAnswered]. */
    val consent = MutableStateFlow<IntentSender?>(null)
    /** Songs whose files are gone, for the player queue. */
    val removed = MutableStateFlow<List<Long>>(emptyList())

    private val found = ArrayList<NameAudit.Fix>()
    private val asked = HashSet<Long>()
    private var afterConsent: (suspend () -> Unit)? = null

    private fun work(label: String, block: suspend () -> Unit) {
        if (busy.value != null) return
        busy.value = label
        viewModelScope.launch {
            try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { status.value = "That didn't work: ${e.message ?: e}" } finally { busy.value = null }
        }
    }

    fun check() = work("Checking your library…") { status.value = null; refresh() }

    private suspend fun refresh() {
        val r = names.check(found, asked)
        _report.value = r
        tickedNames.value = tickedNames.value intersect r.renames.map { it.track.id }.toSet()
        tickedCopies.value = tickedCopies.value intersect r.copies.map { it.keep.id }.toSet()
    }

    fun tickName(id: Long, on: Boolean) { tickedNames.value = if (on) tickedNames.value + id else tickedNames.value - id }
    fun tickAllNames(on: Boolean) { tickedNames.value = if (on) _report.value?.renames.orEmpty().map { it.track.id }.toSet() else emptySet() }
    fun tickCopies(id: Long, on: Boolean) { tickedCopies.value = if (on) tickedCopies.value + id else tickedCopies.value - id }

    fun lookUp() {
        val songs = _report.value?.lookUp.orEmpty()
        if (songs.isEmpty()) return
        work("Asking YouTube…") {
            val failed = names.lookUpAll(songs, onProgress = { busy.value = "Asking YouTube… ${it + 1} of ${songs.size}" }) { t, fix -> asked += t.id; fix?.let { found += it } }
            refresh()
            status.value = if (failed == 0) "Checked ${songs.size}" else "Checked ${songs.size - failed}, couldn't check $failed. Try again on another network."
        }
    }

    fun renameTicked() {
        val todo = _report.value?.renames.orEmpty().filter { it.track.id in tickedNames.value }
        if (todo.isNotEmpty()) work("Writing names…") { rename(todo, mayAsk = true, before = 0) }
    }

    private suspend fun rename(todo: List<SongNameCheck.Rename>, mayAsk: Boolean, before: Int) {
        var done = before
        val failed = ArrayList<String>()
        for ((i, r) in todo.withIndex()) {
            busy.value = "Writing names… ${i + 1} of ${todo.size}"
            when (val res = names.rename(r)) {
                is TrackFile.WriteResult.Done -> { done++; found.removeAll { it.id == r.track.id }; Artwork.forget(r.track.uri) }
                is TrackFile.WriteResult.Failed -> failed += "${r.track.title}: ${res.reason}"
                is TrackFile.WriteResult.NeedsConsent -> {
                    if (!mayAsk) { failed += "${r.track.title}: Android did not allow the change"; continue }
                    // Ask once for everything that is left, then carry on from here.
                    val rest = todo.drop(i); val soFar = done
                    val all = names.writeConsent(rest.map { it.track })
                    afterConsent = { rename(rest, mayAsk = all == null, before = soFar) }
                    consent.value = all ?: res.sender
                    refresh()
                    return
                }
            }
        }
        library.rescan()
        refresh()
        status.value = "Renamed $done" + if (failed.isEmpty()) "" else ". Not changed: ${failed.joinToString("; ")}"
    }

    fun removeTicked() {
        val todo = _report.value?.copies.orEmpty().filter { it.keep.id in tickedCopies.value }
        if (todo.isEmpty()) return
        work("Removing copies…") {
            when (val r = names.remove(todo)) {
                is SongNameCheck.Removal.Done -> gone(r.removed, r.failed)
                is SongNameCheck.Removal.NeedsConsent -> { afterConsent = { gone(r.confirmed(), 0) }; consent.value = r.sender; refresh() }
            }
        }
    }

    private suspend fun gone(ids: List<Long>, failed: Int) {
        removed.value = ids
        refresh()
        status.value = (if (ids.size == 1) "Removed 1 copy" else "Removed ${ids.size} copies") + if (failed == 0) "" else ", couldn't remove $failed"
    }

    fun consentAnswered(ok: Boolean) {
        consent.value = null
        val next = afterConsent; afterConsent = null
        if (ok && next != null) work("Carrying on…") { next() } else if (!ok) status.value = "Permission not given; nothing more was changed"
    }
}
