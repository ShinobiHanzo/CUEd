package dev.cued.app.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.room.withTransaction
import dev.cued.app.util.DebugLog
import dev.cued.app.Graph
import dev.cued.app.data.DownloadBackend
import dev.cued.app.data.db.DownloadJobEntity
import dev.cued.app.data.db.PlaylistTrackEntity
import dev.cued.app.data.db.TrackEntity
import dev.cued.app.download.native.YouTubeBlocked
import dev.cued.app.download.native.YouTubeGate
import dev.cued.core.download.Duplicates
import dev.cued.core.download.SongList
import dev.cued.core.download.SongNames
import dev.cued.core.feed.ReleaseFeed
import dev.cued.core.library.Discography
import dev.cued.core.share.SourceLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Queues spotdl downloads and runs them through whichever backend is
 * configured. spotdl is Python; a phone can run it inside Termux, or a
 * laptop/Pi on the same Wi-Fi can run the tiny companion server in
 * `tools/spotdl-server`. Either way the files end up in Music/CUEd and get
 * picked up by the library scan.
 */
class DownloadManager(private val context: Context, private val graph: Graph) {
    private val db get() = graph.db
    private val mutex = Mutex()
    private var pump: Job? = null
    /** One queue change at a time, so two quick taps cannot both see "not queued yet". */
    private val queueLock = Mutex()
    /** Jobs the user asked to download again although the song is here. Forgotten on restart: the job then just reports the copy. */
    private val again = java.util.Collections.synchronizedSet(HashSet<Long>())
    /** Jobs a worker in this process is actually running; a RUNNING row outside this set is an orphan. */
    private val activeJobs = java.util.Collections.synchronizedSet(HashSet<Long>())

    /** Wakes the queue when YouTube may be asked again. */
    private var wake: Job? = null

    init {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        YouTubeGate.network = { cm.activeNetwork?.toString() }
        // Another network may be welcome where the last one was refused: carry on without a tap.
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (YouTubeGate.holding) graph.appScope.launch { delay(2_000); pump() }
                }
            })
        }.onFailure { DebugLog.w(TAG, "no network callback; a refused queue waits for its timer", it) }
        graph.appScope.launch { recoverOrphans() }
    }

    /**
     * Rows left RUNNING by a killed process or by the old progress race have no
     * worker behind them. If the file already made it into the library, mark the
     * job done; otherwise queue it again. Termux jobs run outside the process and
     * report back by broadcast, so they are left alone.
     */
    private suspend fun recoverOrphans() {
        for (j in db.downloads().running()) {
            if (j.id in activeJobs || j.backend == DownloadBackend.TERMUX.name) continue
            val already = db.tracks().allIncludingMissing().any { t -> !t.missing && t.sourceLink != null && t.sourceLink == j.source }
            if (already) {
                DebugLog.i(TAG, "job #${j.id} was stuck as running but its file is in the library; marking done")
                db.downloads().finish(j.id, STATUS_DONE, 1f, (j.message?.takeIf { !it.endsWith("…") } ?: "Finished") + " · recovered", System.currentTimeMillis())
            } else {
                DebugLog.i(TAG, "job #${j.id} was running with no worker; queuing it again")
                db.downloads().update(j.copy(status = STATUS_QUEUED, progress = 0f, message = "Resumed after restart", finishedAt = null))
            }
        }
        pump()
    }

    /** Drops one row whatever its state. A worker still on it finishes into the void. */
    fun remove(jobId: Long) { graph.appScope.launch { db.downloads().deleteById(jobId) } }
    private val resolver = LinkResolver("CUEd/${dev.cued.app.BuildConfig.VERSION_NAME} (https://github.com/ShinobiHanzo/CUEd)")

    val jobs: Flow<List<DownloadJobEntity>> = db.downloads().observeAll()
    /** Output of the last "Test spotdl in Termux" run. */
    val termuxTest = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Output of the last built-in self-test. */
    val nativeTest = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    fun testNative() {
        nativeTest.value = "Testing…"
        graph.appScope.launch {
            val s = graph.settings.downloadNow()
            nativeTest.value = dev.cued.app.download.native.NativeDownloader(context, s.spotifyClientId, s.spotifyClientSecret).selfTest()
        }
    }
    /**
     * Progress ticks arrive from IO threads several times a second. Each is one
     * atomic UPDATE guarded on status = RUNNING (no read-modify-write), written
     * at most once per percent, so a tick that lands after completion cannot
     * resurrect the job as "running at 99%".
     */
    private fun progressWriter(jobId: Long): (Float) -> Unit {
        var last = -1f
        return { p ->
            val q = (p * 100).toInt() / 100f
            if (q != last && (q - last >= 0.01f || q >= 1f)) {
                last = q
                graph.appScope.launch { db.downloads().setProgress(jobId, q) }
            }
        }
    }

    fun repairTermux() { termuxTest.value = "Repairing spotdl in Termux. This reinstalls it for the current Python and can take several minutes…"; if (!TermuxDownloader(context).repair()) termuxTest.value = "Termux not installed or permission not granted" }
    fun testTermux() { termuxTest.value = "Running in Termux…"; if (!TermuxDownloader(context).test()) termuxTest.value = "Termux not installed or permission not granted" }

    /**
     * [source] may be a link from any platform, a search, or raw share-sheet text.
     * Links are resolved to something spotdl understands when the job runs.
     * A song already waiting or running is not queued twice; [again] skips that and the library check.
     */
    fun enqueue(source: String, title: String? = null, artist: String? = null, again: Boolean = false) {
        val url = SourceLinks.extractUrl(source)
        val cleaned = SourceLinks.canonical(url ?: source.trim())
        val hint = title ?: SourceLinks.shareTextToQuery(source)
        graph.appScope.launch {
            val backend = graph.settings.downloadNow().backend
            queueLock.withLock {
                val ask = Duplicates.Request(cleaned, title, artist)
                val waiting = if (again) null else db.downloads().pending()
                    .firstOrNull { (it.status == STATUS_QUEUED || it.id in activeJobs) && Duplicates.sameRequest(ask, it.asRequest()) }
                if (waiting != null) { DebugLog.i(TAG, "not queued again: job #${waiting.id} already has $cleaned"); return@withLock }
                val id = db.downloads().insert(
                    DownloadJobEntity(source = cleaned, title = hint, artist = artist, backend = backend.name, status = STATUS_QUEUED, createdAt = System.currentTimeMillis())
                )
                if (again) this@DownloadManager.again += id
            }
            pump()
        }
    }

    /**
     * A pasted list: one job per song, in order. With [playlistName] every song takes its slot in that
     * playlist, as for a playlist link. Without one, songs already here or already waiting are left out,
     * so a long list does not ask YouTube about each of them.
     */
    fun enqueueList(songs: List<SongList.Entry>, playlistName: String?) {
        if (songs.isEmpty()) return
        graph.appScope.launch {
            val backend = graph.settings.downloadNow().backend
            queueLock.withLock {
                var wanted = songs
                val note = StringBuilder("${songs.size} on the list")
                if (playlistName == null) {
                    val owned = HashSet<String>()
                    for (t in ownedMusic()) { owned += SongList.key("", t.title, t.artist); SourceLinks.trackKey(t.sourceLink)?.let(owned::add) }
                    val waiting = db.downloads().pending().filter { it.status == STATUS_QUEUED || it.id in activeJobs }.mapTo(HashSet()) { SongList.key(it.source, it.title, it.artist) }
                    val missing = songs.filter { it.key !in owned }
                    wanted = missing.filter { it.key !in waiting }
                    if (missing.size < songs.size) note.append(" · ${songs.size - missing.size} already in your library")
                    if (wanted.size < missing.size) note.append(" · ${missing.size - wanted.size} already waiting")
                }
                val items = wanted.map { e -> (e as? SongList.Entry.Song).let { LinkResolver.Item(e.source, it?.title, it?.artist) } }
                // All or nothing: a list cut off half way would look complete.
                db.withTransaction {
                    // Done from the start: the row only tells what became of the list, and must never be run as a search.
                    val row = DownloadJobEntity(source = "a pasted list", title = "Pasted list", artist = null, backend = backend.name, status = STATUS_DONE, createdAt = System.currentTimeMillis())
                    expandIntoJobs(row.copy(id = db.downloads().insert(row)), backend, LinkResolver.Result.Expanded(items, note.toString(), playlistName))
                }
            }
            pump()
        }
    }

    fun retry(jobId: Long) {
        graph.appScope.launch {
            val j = db.downloads().byId(jobId) ?: return@launch
            db.downloads().update(j.copy(status = STATUS_QUEUED, message = null, progress = 0f, finishedAt = null, remoteJobId = null))
            pump()
        }
    }

    /** "Download anyway" on a job that ended because the song was already in the library. */
    fun downloadAnyway(jobId: Long) { again += jobId; retry(jobId) }

    private suspend fun ownedMusic(): List<TrackEntity> =
        db.tracks().allIncludingMissing().filter { t -> !t.missing && t.kind != TrackEntity.KIND_STATION && (t.path == null || File(t.path).exists()) }

    /** The library's own copy of a song about to be downloaded, if its file is really there. */
    private suspend fun findCopy(song: Duplicates.Owned): TrackEntity? {
        val tracks = ownedMusic()
        val hit = Duplicates.find(song, tracks.map { it.asOwned() }) ?: return null
        return tracks.first { it.id == hit.id }
    }

    /** Ends a job with the song that is already here, which still takes its place in a playlist being rebuilt. */
    private suspend fun finishWithCopy(job: DownloadJobEntity, copy: TrackEntity, link: String?) {
        DebugLog.i(TAG, "job #${job.id}: already in the library as #${copy.id} ${copy.artist} - ${copy.title}")
        if (copy.sourceLink == null && link != null) graph.library.setSourceLink(copy.id, link)
        job.playlistId?.let { pid -> if (db.playlists().byId(pid) != null) db.playlists().insertRow(PlaylistTrackEntity(pid, copy.id, job.playlistPosition)) }
        db.downloads().finish(job.id, STATUS_DONE, 1f, "$ALREADY_HAVE · ${copy.artist} - ${copy.title}", System.currentTimeMillis())
        activeJobs -= job.id
    }

    /** Done and failed rows, plus any "running" row no worker is behind. */
    fun clearFinished() { graph.appScope.launch { db.downloads().clearFinished(); db.downloads().running().filter { it.id !in activeJobs && it.backend != DownloadBackend.TERMUX.name }.forEach { db.downloads().deleteById(it.id) } } }

    fun pump() {
        graph.appScope.launch {
            mutex.withLock {
                if (pump?.isActive == true) return@launch
                pump = graph.appScope.launch { drain() }
            }
        }
    }

    /** YouTube refused the network: the job goes back in the queue instead of failing, and the queue waits. */
    private suspend fun putBack(jobId: Long) {
        activeJobs -= jobId
        db.downloads().byId(jobId)?.let { db.downloads().update(it.copy(status = STATUS_QUEUED, progress = 0f, message = YOUTUBE_WAIT, finishedAt = null)) }
    }

    /** Leaves the YouTube jobs queued, says until when, and comes back then. */
    private suspend fun holdForYouTube(waitMs: Long) {
        val at = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(System.currentTimeMillis() + waitMs))
        db.downloads().setQueuedMessage(DownloadBackend.BUILT_IN.name, "$YOUTUBE_WAIT. Next try at $at, or when you switch network")
        wake?.cancel()
        wake = graph.appScope.launch { delay(waitMs + 500); pump() }
    }

    /** "Try now" on a waiting job. At most one attempt a minute goes out, however often it is tapped. */
    fun tryNow() { YouTubeGate.tryNow(); pump() }

    private suspend fun drain() {
        while (true) {
            val queued = db.downloads().pending().filter { it.status == STATUS_QUEUED }
            if (queued.isEmpty()) return
            val wait = YouTubeGate.waitMs()
            if (wait == 0L) db.downloads().clearQueuedMessage(YOUTUBE_WAIT)
            val job = queued.firstOrNull { wait == 0L || it.backend != DownloadBackend.BUILT_IN.name } ?: return holdForYouTube(wait)
            val settings = graph.settings.downloadNow()
            val backend = runCatching { DownloadBackend.valueOf(job.backend) }.getOrDefault(settings.backend)
            db.downloads().update(job.copy(status = STATUS_RUNNING, message = "Resolving link…"))
            activeJobs += job.id
            DebugLog.i(TAG, "job #${job.id} start backend=$backend source=${job.source} hint=${job.title} artist=${job.artist}")
            val force = job.id in again
            // 0. The very same link was downloaded before: no need to go online at all.
            if (!force && SourceLinks.trackKey(job.source) != null) {
                val copy = findCopy(Duplicates.Owned(0L, "", SongNames.UNKNOWN_ARTIST, null, job.source))
                if (copy != null) { finishWithCopy(job, copy, null); continue }
            }

            // 1. Turn whatever was shared into something spotdl can take.
            val resolved = runCatching { resolver.resolve(job.source, job.title) }
                .getOrElse { LinkResolver.Result.Unsupported("Couldn't resolve the link: ${it.message}") }
            val source = when (resolved) {
                is LinkResolver.Result.Unsupported -> {
                    DebugLog.w(TAG, "job #${job.id} unsupported: ${resolved.reason}")
                    db.downloads().update(job.copy(status = STATUS_FAILED, message = resolved.reason, finishedAt = System.currentTimeMillis()))
                    continue
                }
                is LinkResolver.Result.Expanded -> {
                    // A playlist/album from a platform spotdl can't read: one job per track.
                    expandIntoJobs(job, backend, resolved)
                    continue
                }
                is LinkResolver.Result.Direct -> resolved.source
            }
            val note = (resolved as LinkResolver.Result.Direct).note
            DebugLog.i(TAG, "job #${job.id} resolved -> $source (${note ?: "direct"})")
            db.downloads().update(job.copy(status = STATUS_RUNNING, message = note ?: "Downloading…"))

            // 1b. Built-in backend expands Spotify/YouTube albums and playlists itself.
            val native = if (backend == DownloadBackend.BUILT_IN) dev.cued.app.download.native.NativeDownloader(context, settings.spotifyClientId, settings.spotifyClientSecret, settings.enrichOnline) else null
            if (native != null) {
                val expandedResult = runCatching { native.expand(source) }
                if (expandedResult.isFailure) {
                    val e = expandedResult.exceptionOrNull()
                    if (e is YouTubeBlocked) { putBack(job.id); continue }
                    DebugLog.e(TAG, "job #${job.id} expand failed", e)
                    db.downloads().update(job.copy(status = STATUS_FAILED, message = e?.message ?: e.toString(), finishedAt = System.currentTimeMillis()))
                    continue
                }
                val expanded = expandedResult.getOrNull()
                if (expanded != null) {
                    expandIntoJobs(job, backend, expanded)
                    continue
                }
            }

            // 2. Run it.
            val result = runCatching {
                when (backend) {
                    DownloadBackend.BUILT_IN -> native!!.download(job, source, settings.format, onProgress = progressWriter(job.id),
                        onArtwork = { url -> graph.appScope.launch { db.downloads().setArtwork(job.id, url) } },
                        findCopy = { song -> if (force) null else findCopy(song) })
                    DownloadBackend.TERMUX -> TermuxDownloader(context).start(job, source, settings.format, settings.generateLrc)
                    DownloadBackend.COMPANION -> CompanionDownloader(context, settings.companionUrl, settings.format, CompanionDownloader.tokenFor(settings.companionUrl, graph.desktop.store.desktops.first())).run(job, source, settings.generateLrc, progressWriter(job.id))
                }
            }
            result.onFailure { e ->
                // A refused search can surface as "no match", so the gate is asked as well.
                if (e is YouTubeBlocked || (backend == DownloadBackend.BUILT_IN && YouTubeGate.waitMs() > 0)) { putBack(job.id); return@onFailure }
                Log.w(TAG, "download failed", e)
                DebugLog.e(TAG, "job #${job.id} failed: ${e.message}", e)
                db.downloads().finish(job.id, STATUS_FAILED, db.downloads().byId(job.id)?.progress ?: 0f, e.message ?: e.toString(), System.currentTimeMillis())
                activeJobs -= job.id
            }.onSuccess { outcome ->
                when (outcome) {
                    is Outcome.Handed -> { activeJobs -= job.id; db.downloads().byId(job.id)?.let { db.downloads().update(it.copy(message = "Running in Termux…")) } }
                    is Outcome.AlreadyHave -> finishWithCopy(job, outcome.track, outcome.sourceLink)
                    is Outcome.Done -> {
                        again -= job.id
                        DebugLog.i(TAG, "job #${job.id} done: ${outcome.summary} ids=${outcome.mediaStoreIds}")
                        db.downloads().finish(job.id, STATUS_DONE, 1f, outcome.summary, System.currentTimeMillis())
                        activeJobs -= job.id
                        afterFilesArrived(outcome.mediaStoreIds, outcome.sourceLink ?: if (source.startsWith("http")) source else job.source, job.createdAt, outcome.lrcByBase, outcome.genresByMediaStoreId, outcome.metaByMediaStoreId, job)
                    }
                }
            }
        }
    }

    /** Called when a backend reports completion (also from [TermuxResultReceiver]). */
    fun complete(jobId: Long, ok: Boolean, message: String?) {
        DebugLog.i(TAG, "termux job #$jobId complete ok=$ok: $message")
        graph.appScope.launch {
            val j = db.downloads().byId(jobId) ?: return@launch
            db.downloads().finish(jobId, if (ok) STATUS_DONE else STATUS_FAILED, if (ok) 1f else j.progress, message, System.currentTimeMillis())
            if (ok) {
                scanDownloadFolder()
                afterFilesArrived(emptyList(), j.source, j.createdAt, emptyMap(), emptyMap(), job = j)
            }
            pump()
        }
    }

    /**
     * A playlist or album link became one job per track. For a playlist, a
     * CUEd playlist of the same name is created (or reused) and every track
     * gets its slot in it: tracks the library already has go in at once,
     * the rest when their download lands, so the playlist rebuilds itself in
     * the original order.
     */
    private suspend fun expandIntoJobs(parent: DownloadJobEntity, backend: DownloadBackend, expanded: LinkResolver.Result.Expanded) {
        val now = System.currentTimeMillis()
        val name = expanded.playlistName?.trim()?.takeIf { it.isNotEmpty() }
        var playlistId: Long? = null
        var base = 0
        if (name != null) {
            playlistId = db.playlists().byName(name)?.id ?: graph.library.createPlaylist(name, "Rebuilt from ${parent.source}")
            // Songs still on their way to this playlist have their slots already.
            val taken = db.playlists().rows(playlistId).map { it.position } + db.downloads().pending().filter { it.playlistId == playlistId }.map { it.playlistPosition }
            base = (taken.maxOrNull() ?: -1) + 1
        }
        var alreadyHave = 0
        for ((i, item) in expanded.items.withIndex()) {
            val position = base + i
            if (playlistId != null && item.title != null && item.artist != null) {
                val have = db.tracks().musicByTitleArtist(item.title, item.artist)
                    ?: db.tracks().musicByArtist(Discography.primaryArtist(item.artist.substringBefore(','))).firstOrNull { ReleaseFeed.sameTrack(item.title, item.artist, it.title, it.artist) }
                if (have != null) {
                    db.playlists().insertRow(PlaylistTrackEntity(playlistId, have.id, position))
                    alreadyHave++
                    continue
                }
            }
            db.downloads().insert(DownloadJobEntity(
                source = item.source, title = item.title, artist = item.artist, backend = backend.name, status = STATUS_QUEUED, createdAt = now,
                artworkUrl = item.artworkUrl, playlistId = playlistId, playlistPosition = position,
            ))
        }
        val note = buildString {
            append(expanded.note)
            if (name != null) append(" → playlist \"$name\" rebuilds as tracks land")
            if (alreadyHave > 0) append(" · $alreadyHave already in the library")
        }
        DebugLog.i(TAG, "job #${parent.id} expanded: ${expanded.items.size} items, playlist=$name, have=$alreadyHave")
        db.downloads().update(parent.copy(status = STATUS_DONE, progress = 1f, message = note, finishedAt = now))
    }

    private suspend fun afterFilesArrived(mediaStoreIds: List<Long>, source: String, since: Long, lrcByBase: Map<String, String>, genresByMediaStoreId: Map<Long, List<String>> = emptyMap(), metaByMediaStoreId: Map<Long, KnownMeta> = emptyMap(), job: DownloadJobEntity? = null) {
        graph.library.rescan()
        // MediaStore sometimes publishes a row before it has read the tags; our own tags win until it catches up.
        for ((msId, m) in metaByMediaStoreId) db.tracks().byMediaStoreId(msId)?.let { t ->
            if (t.artist == "Unknown artist" || t.title != m.title || t.album != (m.album ?: "")) {
                DebugLog.d(TAG, "patching row #${t.id} from download meta (MediaStore had \"${t.title}\" / \"${t.artist}\")")
                db.tracks().update(t.copy(title = m.title, artist = m.artist, album = m.album ?: t.album, albumArtist = m.albumArtist ?: t.albumArtist, trackNo = if (m.trackNo > 0) m.trackNo else t.trackNo, year = if (m.year > 0) m.year else t.year))
            }
        }
        // Which tracks are new? Companion tells us the MediaStore ids; Termux doesn't, so fall back to "added since the job started".
        val tracks = if (mediaStoreIds.isNotEmpty()) mediaStoreIds.mapNotNull { db.tracks().byMediaStoreId(it) }
        else db.tracks().addedSince(since - 60_000L)
        // A playlist being rebuilt: the track takes its slot (the playlist may have been deleted meanwhile).
        job?.playlistId?.let { pid -> if (db.playlists().byId(pid) != null) for (t in tracks) db.playlists().insertRow(PlaylistTrackEntity(pid, t.id, job.playlistPosition)) }
        val ds = graph.settings.downloadNow()
        val ls = graph.settings.lyricsNow()
        for (t in tracks) {
            if (t.sourceLink == null && source.startsWith("http")) graph.library.setSourceLink(t.id, source)
            genresByMediaStoreId[t.mediaStoreId]?.takeIf { it.isNotEmpty() }?.let { graph.library.setGenresAuto(t.id, it) }
            if (!t.isLong) graph.analysis.request(t.id)
            // .lrc that came back from the companion, matched by file base name.
            val base = t.path?.let { java.io.File(it).nameWithoutExtension }
            val lrc = base?.let { lrcByBase[it] }
            if (lrc != null) {
                val synced = dev.cued.core.lyrics.Lrc.isSynced(lrc)
                db.lyrics().upsert(
                    dev.cued.app.data.db.LyricsEntity(
                        t.id, if (synced) dev.cued.core.lyrics.Lrc.toPlain(dev.cued.core.lyrics.Lrc.parse(lrc)) else lrc,
                        if (synced) lrc else null, dev.cued.app.lyrics.LyricsRepository.SOURCE_SIDECAR, System.currentTimeMillis(),
                    )
                )
            } else if (ds.fetchLyricsAfter && !t.isLong) {
                graph.appScope.launch { runCatching { graph.lyrics.ensure(t.id, allowOnline = ls.fetchOnline) } }
            }
        }
    }

    /** Ask MediaStore to index whatever Termux dropped in the download folder. */
    suspend fun scanDownloadFolder() = withContext(Dispatchers.IO) {
        val dir = downloadDir()
        val files = runCatching { dir.listFiles()?.filter { it.isFile }?.map { it.absolutePath } }.getOrNull().orEmpty()
        if (files.isEmpty()) return@withContext
        MediaScannerConnection.scanFile(context, files.toTypedArray(), null, null)
        kotlinx.coroutines.delay(1_500)
    }

    sealed class Outcome {
        /** Termux took the command; a broadcast will tell us when it is done. */
        data object Handed : Outcome()
        data class Done(
            val mediaStoreIds: List<Long>, val summary: String, val lrcByBase: Map<String, String> = emptyMap(),
            val genresByMediaStoreId: Map<Long, List<String>> = emptyMap(),
            /** Tags the downloader wrote itself, so the library row is right even if MediaStore has not read the file yet. */
            val metaByMediaStoreId: Map<Long, KnownMeta> = emptyMap(),
            /** Where the audio came from. A search ends at a video too, and that link is how a later duplicate is spotted. */
            val sourceLink: String? = null,
        ) : Outcome()
        /** Nothing was downloaded: [track] is the same song. */
        data class AlreadyHave(val track: TrackEntity, val sourceLink: String) : Outcome()
    }

    /** What the built-in downloader knows about a file it just wrote. */
    data class KnownMeta(val title: String, val artist: String, val album: String?, val albumArtist: String?, val trackNo: Int, val year: Int) {
        companion object { }
    }

    companion object {
        private const val TAG = "DownloadManager"
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_DONE = "DONE"
        const val STATUS_FAILED = "FAILED"
        const val RELATIVE_DIR = "Music/CUEd"
        /** How the message of a job starts that ended because the song was already here. */
        private const val ALREADY_HAVE = "Already in your library"
        /** How the message of a job starts that waits because YouTube refused the network. */
        private const val YOUTUBE_WAIT = "YouTube refused this network"
        fun waitsForYouTube(j: DownloadJobEntity) = j.status == STATUS_QUEUED && j.message?.startsWith(YOUTUBE_WAIT) == true
        fun endedWithCopy(j: DownloadJobEntity) = j.status == STATUS_DONE && j.message?.startsWith(ALREADY_HAVE) == true

        fun DownloadJobEntity.asRequest() = Duplicates.Request(source, title, artist)
        fun TrackEntity.asOwned(link: String? = sourceLink) = Duplicates.Owned(id, title, artist, (durationMs / 1000).toInt().takeIf { it > 0 }, link)

        fun downloadDir(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "CUEd")

        /** Creates a MediaStore entry in Music/CUEd and returns its uri plus id. Caller writes the bytes then calls [finishPending]. */
        fun createPendingAudio(context: Context, displayName: String, mime: String): Pair<Uri, Long> {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Audio.Media.RELATIVE_PATH, RELATIVE_DIR)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                } else {
                    val dir = downloadDir().apply { mkdirs() }
                    put(MediaStore.Audio.Media.DATA, File(dir, displayName).absolutePath)
                }
            }
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val uri = context.contentResolver.insert(collection, values) ?: error("MediaStore refused the insert")
            return uri to android.content.ContentUris.parseId(uri)
        }

        /** Re-index one existing file after its tags were rewritten; waits for the scanner. */
        fun rescanFile(context: Context, uri: Uri) {
            val path = runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: return
            val latch = java.util.concurrent.CountDownLatch(1)
            android.media.MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, _ -> latch.countDown() }
            latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }

        fun finishPending(context: Context, uri: Uri) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            }
            // Ask the scanner outright (and wait for it) so tags and the cover are indexed before we rescan.
            val path = runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            if (path != null) {
                val latch = java.util.concurrent.CountDownLatch(1)
                android.media.MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, _ -> latch.countDown() }
                latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }
}
