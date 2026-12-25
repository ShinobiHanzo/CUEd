package dev.cued.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as SysSettings
import androidx.core.content.FileProvider
import dev.cued.app.BuildConfig
import dev.cued.app.data.Settings
import dev.cued.core.changelog.Changelog
import dev.cued.core.update.AppVersion
import dev.cued.core.update.UpdateChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app updates straight from GitHub Releases: check → download → verify
 * SHA-256 against the published checksum → hand the APK to Android's
 * installer. Talks only to api.github.com and the release asset host.
 *
 * Two channels: everybody gets stable releases; with "Beta updates" on, betas
 * are offered as well and the stable build stays there to pick instead.
 *
 * Needs the repository to be public (or a read-only token in Settings) so
 * the Releases API answers without a login.
 */
class UpdateManager(private val context: Context, private val settings: Settings, private val scope: CoroutineScope) {

    /** [version] is for the screen: "0.3.6" or "0.3.6 beta 2". */
    data class Release(val tag: String, val version: String, val beta: Boolean, val name: String, val notes: String, val publishedAt: String, val apkUrl: String, val apkName: String, val apkSize: Long, val shaUrl: String?)

    sealed class State {
        data object Idle : State()
        data object Checking : State()
        data class UpToDate(val current: String, val checkedAt: Long) : State()
        /** [stable] is set when [release] is a beta and a newer stable build could be installed instead. */
        data class Available(val release: Release, val stable: Release? = null) : State()
        data class Downloading(val release: Release, val progress: Float) : State()
        data class Ready(val release: Release, val file: File) : State()
        data class Error(val message: String, val release: Release? = null) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val json = Json { ignoreUnknownKeys = true }
    private val installed = AppVersion.parse(BuildConfig.VERSION_NAME) ?: AppVersion(listOf(0))
    /** For the screen: "0.3.6" or "0.3.6 beta 2". */
    val currentVersion: String = installed.label
    val runningBeta: Boolean = installed.isBeta

    data class Channels(val stable: String?, val beta: String?)
    private val _channels = MutableStateFlow<Channels?>(null)
    /** The newest version on each channel at the last check; null before the first one. */
    val channels: StateFlow<Channels?> = _channels
    private var checking: Job? = null

    /** Once a day, if enabled. Silent on failure. */
    fun autoCheckIfDue() {
        if (checking?.isActive == true) return
        checking = scope.launch {
            val s = settings.updatesNow()
            if (!s.autoCheck) return@launch
            if (System.currentTimeMillis() - s.lastCheckAt < 24 * 3600 * 1000L) return@launch
            check(quiet = true)
        }
    }

    fun checkAsync() {
        checking?.cancel()
        checking = scope.launch { check(quiet = false) }
    }

    /** Switches the channel and looks again, so what is on offer always matches the switch. */
    fun setBetas(on: Boolean) {
        checking?.cancel()
        checking = scope.launch { settings.setUpdatesBeta(on); check(quiet = false) }
    }

    suspend fun check(quiet: Boolean) {
        if (_state.value is State.Downloading) return
        _state.value = State.Checking
        val s = settings.updatesNow()
        val result = withContext(Dispatchers.IO) { runCatching { fetchOffer(s.githubToken, s.betas) } }
        settings.setUpdatesLastCheck(System.currentTimeMillis())
        result.onSuccess { offer ->
            _channels.value = Channels(offer.latestStable?.item?.version, offer.latestBeta?.item?.version)
            _state.value = offer.newest?.let { State.Available(it.item, offer.stableInstead?.item) } ?: State.UpToDate(currentVersion, System.currentTimeMillis())
        }.onFailure { e ->
            dev.cued.app.util.DebugLog.w("update", "check failed", e)
            _state.value = if (quiet) State.Idle else State.Error(friendly(e))
        }
    }

    private fun friendly(e: Throwable): String {
        val m = e.message.orEmpty()
        return when {
            "404" in m || "403" in m -> "GitHub says the repository isn't visible without a login. Make it public, or paste a read-only token below."
            "401" in m -> "The token was rejected."
            else -> "Couldn't reach GitHub: ${m.ifBlank { e.javaClass.simpleName }}"
        }
    }

    /**
     * GitHub's "latest" is always the newest stable release, so it is asked for by itself: a long
     * run of betas can never push the stable one out of the list.
     */
    private fun fetchOffer(token: String?, betas: Boolean): UpdateChannel.Offer<Release> {
        val api = "https://api.github.com/repos/$OWNER/$REPO/releases"
        val found = ArrayList<JsonObject>()
        get("$api/latest", token)?.let { found += json.parseToJsonElement(it).jsonObject }
        if (betas) get("$api?per_page=30", token)?.let { body -> json.parseToJsonElement(body).jsonArray.forEach { found += it.jsonObject } }
        return UpdateChannel.pick(installed, found.mapNotNull(::listed), betas)
    }

    /** Null for drafts, tags that are not a CUEd version, and releases without an APK. */
    private fun listed(o: JsonObject): UpdateChannel.Listed<Release>? {
        if (o["draft"]?.jsonPrimitive?.content == "true") return null
        val tag = o["tag_name"]?.jsonPrimitive?.content ?: return null
        val version = AppVersion.parse(tag) ?: return null
        val prerelease = o["prerelease"]?.jsonPrimitive?.content == "true"
        val assets = o["assets"]?.jsonArray.orEmpty().map { it.jsonObject }
        val apk = assets.firstOrNull { it["name"]?.jsonPrimitive?.content == "CUEd-$tag.apk" }
            ?: assets.firstOrNull { it["name"]?.jsonPrimitive?.content?.endsWith(".apk") == true } ?: return null
        val sha = assets.firstOrNull { it["name"]?.jsonPrimitive?.content?.endsWith(".apk.sha256") == true }
        return UpdateChannel.Listed(version, prerelease, Release(
            tag = tag, version = version.label, beta = prerelease || version.isBeta,
            name = o["name"]?.jsonPrimitive?.content ?: tag,
            notes = o["body"]?.jsonPrimitive?.content.orEmpty(),
            publishedAt = o["published_at"]?.jsonPrimitive?.content.orEmpty(),
            apkUrl = apk["browser_download_url"]!!.jsonPrimitive.content,
            apkName = apk["name"]!!.jsonPrimitive.content,
            apkSize = apk["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
            shaUrl = sha?.get("browser_download_url")?.jsonPrimitive?.content,
        ))
    }

    /** [stable]: take the stable build that is on offer beside the beta. */
    fun downloadAsync(stable: Boolean = false) {
        val on = _state.value as? State.Available
        val rel = (if (stable) on?.stable else on?.release) ?: (_state.value as? State.Error)?.release ?: return
        scope.launch {
            _state.value = State.Downloading(rel, 0f)
            val r = withContext(Dispatchers.IO) { runCatching { download(rel) } }
            r.onSuccess { _state.value = State.Ready(rel, it) }.onFailure { _state.value = State.Error("Download failed: ${it.message}", rel) }
        }
    }

    private fun download(rel: Release): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name != rel.apkName) it.delete() }
        val file = File(dir, rel.apkName)
        val token = kotlinx.coroutines.runBlocking { settings.updatesNow().githubToken }
        val conn = open(rel.apkUrl, token)
        try {
            check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode}" }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: rel.apkSize
            val digest = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { inp ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); digest.update(buf, 0, n); done += n
                        if (total > 0) _state.value = State.Downloading(rel, (done.toFloat() / total).coerceIn(0f, 0.99f))
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            rel.shaUrl?.let { url ->
                val expected = get(url, token)?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.lowercase()
                if (expected != null && expected != actual) { file.delete(); error("checksum mismatch: the file did not match the published SHA-256") }
            }
            return file
        } finally { conn.disconnect() }
    }

    /** True if Android will let this app start an APK install; otherwise send the user to the toggle. */
    fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesIntent(): Intent =
        Intent(SysSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun installIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun dismiss() { _state.value = State.Idle }

    // ---- patch notes -----------------------------------------------------------------------------

    /** The changelog shipped in the APK (copied from the repository root at build time). */
    fun changelog(): String = runCatching { context.assets.open("CHANGELOG.md").bufferedReader().use { it.readText() } }.getOrDefault("")

    data class WhatsNew(val from: String?, val to: String, val markdown: String)

    /**
     * Notes the person has not seen: everything newer than the version they last ran, up to this
     * one. Null on a fresh install (the first version is remembered, nothing is shown) and when
     * nothing changed.
     */
    suspend fun whatsNew(): WhatsNew? {
        val last = settings.lastSeenVersion.first()
        if (last == null) { settings.setLastSeenVersion(installed.base); return null }
        if (Changelog.compare(last, installed.base) >= 0) return null
        val sections = Changelog.between(changelog(), last, installed.base)
        if (sections.isEmpty()) { settings.setLastSeenVersion(installed.base); return null }
        return WhatsNew(last, installed.base, Changelog.render(sections))
    }

    /** The running version's own notes, for Settings → What's new. */
    fun notesForCurrent(): String = Changelog.render(Changelog.between(changelog(), null, installed.base).take(3))

    suspend fun markSeen() = settings.setLastSeenVersion(installed.base)

    private fun open(url: String, token: String?): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000; conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "CUEd/${BuildConfig.VERSION_NAME} (https://github.com/$OWNER/$REPO)")
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, */*")
        if (!token.isNullOrBlank() && url.contains("github.com")) conn.setRequestProperty("Authorization", "Bearer $token")
        return conn
    }

    private fun get(url: String, token: String?): String? {
        val conn = open(url, token)
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().readText()
        } finally { conn.disconnect() }
    }

    companion object {
        /**
         * The part of a GitHub release body worth showing: from "### What's new" (the changelog
         * section the release workflow inserts) up to the install boilerplate; the whole body when
         * the release predates that layout.
         */
        fun notesOf(r: Release): String {
            val body = r.notes.replace("\r\n", "\n")
            val start = body.indexOf("### What's new")
            if (start < 0) return body.ifBlank { "## ${r.version}\n\nNo notes were published for this release." }
            val rest = body.substring(start + "### What's new".length)
            val end = listOf(rest.indexOf("\n> "), rest.indexOf("\nSHA-256"), rest.indexOf("\n### "), rest.indexOf("\n**Full Changelog")).filter { it >= 0 }.minOrNull() ?: rest.length
            return "## ${r.version}\n" + rest.substring(0, end).trim()
        }

        const val OWNER = "ShinobiHanzo"
        const val REPO = "CUEd"
        const val RELEASES_URL = "https://github.com/$OWNER/$REPO/releases"
    }
}
