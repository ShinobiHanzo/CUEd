package dev.cued.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.cued.app.BuildConfig
import dev.cued.app.ui.theme.ThemeColors
import dev.cued.core.mix.CrossfadeCurve
import dev.cued.core.update.AppVersion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

enum class ScrubberMode { STANDARD, REACTIVE_SPECTROGRAM }
enum class DownloadBackend { BUILT_IN, TERMUX, COMPANION }

/**
 * Two independent blend modes:
 *  - Standard crossfade: plain volume blend, on by default.
 *  - Tempo-match crossfade: beat-aligned, speed-matched blend; off by default and
 *    with its own duration. When it is on but the two tracks don't relate by a
 *    simple tempo ratio, playback falls back to the standard crossfade (if that is
 *    on) or a gapless cut.
 */
data class PlaybackSettings(
    val crossfadeEnabled: Boolean,
    val crossfadeMs: Long,
    val curve: CrossfadeCurve,
    val tempoMatch: Boolean,
    val tempoMatchMs: Long,
    val maxStretchPercent: Float,
    val minBpmConfidence: Float,
    /** Cut quiet stretches (intros, outros, hidden-track gaps) while playing. */
    val skipSilence: Boolean,
    /** Peak level in dBFS below which audio counts as silent. */
    val silenceThresholdDb: Float,
    /** Silence shorter than this is kept; only the excess is skipped. */
    val silenceToleranceMs: Int,
    /** Karaoke: cancel the centre of the mix (the lead vocal) while keeping its bass. */
    val karaoke: Boolean = false,
    /** 0..1, how much of the centre to remove; 0.5 leaves a quiet guide vocal. */
    val karaokeStrength: Float = 1f,
    /** Guests of a party may skip, pause and resume, not only queue. */
    val partyControls: Boolean = true,
) {
    companion object {
        val DEFAULT = PlaybackSettings(
            crossfadeEnabled = true, crossfadeMs = 6_000L, curve = CrossfadeCurve.EQUAL_POWER,
            tempoMatch = false, tempoMatchMs = 8_000L, maxStretchPercent = 8f, minBpmConfidence = 0.25f,
            skipSilence = false, silenceThresholdDb = -50f, silenceToleranceMs = 700,
        )
    }
}

data class FeedSettings(
    /** Show New releases and Your artists on the home page and keep them fresh. */
    val enabled: Boolean,
    /** Refresh on mobile data too; off = Wi-Fi only. */
    val onMobile: Boolean,
    val lastRefreshAt: Long,
    /** [SOURCE_AUTO] (Spotify when its keys are set, else MusicBrainz), [SOURCE_SPOTIFY] or [SOURCE_MUSICBRAINZ]. */
    val source: String = SOURCE_AUTO,
) {
    companion object {
        const val SOURCE_AUTO = "auto"
        const val SOURCE_SPOTIFY = "spotify"
        const val SOURCE_MUSICBRAINZ = "musicbrainz"
    }
}

data class LyricsSettings(
    /** Allowed to ask lrclib.net when nothing is embedded or beside the file. */
    val fetchOnline: Boolean,
    /** Look lyrics up automatically when a track starts playing. */
    val autoFetch: Boolean,
)

data class GenreSettings(
    /** Allowed to ask MusicBrainz for tracks whose files carry no genre at all. */
    val online: Boolean,
)

data class UpdateSettings(
    /** Check GitHub Releases once a day when the app opens. */
    val autoCheck: Boolean,
    val lastCheckAt: Long,
    /** Optional read-only GitHub token, only needed while the repository is private. */
    val githubToken: String?,
    /** Offer beta builds too. Until the person chooses: on in a beta build, off in a stable one. */
    val betas: Boolean = false,
)

data class CarSettings(
    /** Manual toggle from the sidebar. */
    val carMode: Boolean,
    /** Enter car mode by itself when Android reports the car UI mode (dock, Android Auto on older versions). */
    val autoCarMode: Boolean,
    /** Offer car mode when GPS says the phone is moving faster than [speedKmh] (on-device only, while CUEd is on screen). */
    val speedTrigger: Boolean = false,
    val speedKmh: Int = 30,
)

data class UiSettings(
    val scrubberMode: ScrubberMode,
    val visualDelayMs: Int,
    val spectrumBands: Int,
)

data class DownloadSettings(
    val backend: DownloadBackend,
    val companionUrl: String,
    val format: String,
    /** Ask spotdl to write a .lrc lyrics file beside each track (--generate-lrc). */
    val generateLrc: Boolean,
    /** After a download, look lyrics up inside CUEd (embedded tag → lrclib if allowed). */
    val fetchLyricsAfter: Boolean,
    /** Optional Spotify developer keys for the built-in downloader (full playlists, genres). */
    val spotifyClientId: String?,
    val spotifyClientSecret: String?,
    /** For YouTube links and searches (no Spotify metadata): ask MusicBrainz for album, year, track number and a cover. */
    val enrichOnline: Boolean = true,
    /** Settings → Developer mode. Off: only the built-in downloader exists, whatever backend was chosen earlier. */
    val devMode: Boolean = false,
)

/** Everything user-tunable, persisted with DataStore. Defaults are the values a DJ-ish listener would expect. */
class Settings(private val context: Context) {
    private object K {
        val crossfadeEnabled = booleanPreferencesKey("crossfade_enabled")
        val crossfadeMs = longPreferencesKey("crossfade_ms")
        val tempoMatchMs = longPreferencesKey("tempo_match_ms")
        val skipSilence = booleanPreferencesKey("skip_silence")
        val silenceThresholdDb = floatPreferencesKey("silence_threshold_db")
        val silenceToleranceMs = intPreferencesKey("silence_tolerance_ms")
        val karaoke = booleanPreferencesKey("karaoke")
        val karaokeStrength = floatPreferencesKey("karaoke_strength")
        val partyControls = booleanPreferencesKey("party_controls")
        val lyricsOnline = booleanPreferencesKey("lyrics_online")
        val lyricsAuto = booleanPreferencesKey("lyrics_auto")
        val genresOnline = booleanPreferencesKey("genres_online")
        val feedEnabled = booleanPreferencesKey("feed_enabled")
        val feedOnMobile = booleanPreferencesKey("feed_on_mobile")
        val feedLastRefresh = longPreferencesKey("feed_last_refresh")
        val feedSource = stringPreferencesKey("feed_source")
        val updatesAuto = booleanPreferencesKey("updates_auto")
        val updatesLastCheck = longPreferencesKey("updates_last_check")
        val updatesBeta = booleanPreferencesKey("updates_beta")
        val githubToken = stringPreferencesKey("github_token")
        val lastSeenVersion = stringPreferencesKey("last_seen_version")
        val debugLog = booleanPreferencesKey("debug_log")
        val lockScreen = booleanPreferencesKey("lock_screen_player")
        val carMode = booleanPreferencesKey("car_mode")
        val autoCarMode = booleanPreferencesKey("auto_car_mode")
        val carSpeedTrigger = booleanPreferencesKey("car_speed_trigger")
        val carSpeedKmh = intPreferencesKey("car_speed_kmh")
        val curve = stringPreferencesKey("crossfade_curve")
        val tempoMatch = booleanPreferencesKey("tempo_match")
        val maxStretch = floatPreferencesKey("max_stretch_percent")
        val minConfidence = floatPreferencesKey("min_bpm_confidence")
        val scrubber = stringPreferencesKey("scrubber_mode")
        val visualDelay = intPreferencesKey("visual_delay_ms")
        val bands = intPreferencesKey("spectrum_bands")
        val backend = stringPreferencesKey("download_backend")
        val devMode = booleanPreferencesKey("dev_mode")
        /** Custom theme, one string key per colour: `theme_bg`, `theme_accent`, … (same names as the desktop's shared theme). */
        fun theme(key: String) = stringPreferencesKey("theme_$key")
        val companionUrl = stringPreferencesKey("companion_url")
        val format = stringPreferencesKey("download_format")
        val generateLrc = booleanPreferencesKey("download_generate_lrc")
        val fetchLyricsAfter = booleanPreferencesKey("download_fetch_lyrics_after")
        val enrich = booleanPreferencesKey("download_enrich_online")
        val spotifyId = stringPreferencesKey("spotify_client_id")
        val spotifySecret = stringPreferencesKey("spotify_client_secret")
        val sharePort = intPreferencesKey("share_port")
        val lastScanAt = longPreferencesKey("last_scan_at")
    }

    val playback: Flow<PlaybackSettings> = context.dataStore.data.map { p ->
        PlaybackSettings(
            crossfadeEnabled = p[K.crossfadeEnabled] ?: PlaybackSettings.DEFAULT.crossfadeEnabled,
            crossfadeMs = p[K.crossfadeMs] ?: PlaybackSettings.DEFAULT.crossfadeMs,
            curve = p[K.curve]?.let { runCatching { CrossfadeCurve.valueOf(it) }.getOrNull() } ?: PlaybackSettings.DEFAULT.curve,
            tempoMatch = p[K.tempoMatch] ?: PlaybackSettings.DEFAULT.tempoMatch,
            tempoMatchMs = p[K.tempoMatchMs] ?: PlaybackSettings.DEFAULT.tempoMatchMs,
            maxStretchPercent = p[K.maxStretch] ?: PlaybackSettings.DEFAULT.maxStretchPercent,
            minBpmConfidence = p[K.minConfidence] ?: PlaybackSettings.DEFAULT.minBpmConfidence,
            skipSilence = p[K.skipSilence] ?: PlaybackSettings.DEFAULT.skipSilence,
            silenceThresholdDb = p[K.silenceThresholdDb] ?: PlaybackSettings.DEFAULT.silenceThresholdDb,
            silenceToleranceMs = p[K.silenceToleranceMs] ?: PlaybackSettings.DEFAULT.silenceToleranceMs,
            karaoke = p[K.karaoke] ?: false,
            karaokeStrength = p[K.karaokeStrength] ?: 1f,
            partyControls = p[K.partyControls] ?: true,
        )
    }

    val lyrics: Flow<LyricsSettings> = context.dataStore.data.map { p ->
        LyricsSettings(fetchOnline = p[K.lyricsOnline] ?: true, autoFetch = p[K.lyricsAuto] ?: true)
    }
    suspend fun lyricsNow() = lyrics.first()
    suspend fun setLyricsOnline(on: Boolean) = context.dataStore.edit { it[K.lyricsOnline] = on }
    suspend fun setLyricsAuto(on: Boolean) = context.dataStore.edit { it[K.lyricsAuto] = on }

    /** New releases and artist feeds (MusicBrainz metadata; audio only when a track is played or downloaded). */
    val feed: Flow<FeedSettings> = context.dataStore.data.map { p -> FeedSettings(enabled = p[K.feedEnabled] ?: true, onMobile = p[K.feedOnMobile] ?: false, lastRefreshAt = p[K.feedLastRefresh] ?: 0L, source = p[K.feedSource] ?: FeedSettings.SOURCE_AUTO) }
    suspend fun feedNow() = feed.first()
    suspend fun setFeedEnabled(on: Boolean) = context.dataStore.edit { it[K.feedEnabled] = on }
    suspend fun setFeedOnMobile(on: Boolean) = context.dataStore.edit { it[K.feedOnMobile] = on }
    suspend fun setFeedRefreshedAt(ms: Long) = context.dataStore.edit { it[K.feedLastRefresh] = ms }
    suspend fun setFeedSource(source: String) = context.dataStore.edit { it[K.feedSource] = source }

    val genres: Flow<GenreSettings> = context.dataStore.data.map { p -> GenreSettings(online = p[K.genresOnline] ?: false) }
    suspend fun genresNow() = genres.first()
    suspend fun setGenresOnline(on: Boolean) = context.dataStore.edit { it[K.genresOnline] = on }

    val updates: Flow<UpdateSettings> = context.dataStore.data.map { p ->
        UpdateSettings(autoCheck = p[K.updatesAuto] ?: true, lastCheckAt = p[K.updatesLastCheck] ?: 0L, githubToken = p[K.githubToken]?.takeIf { it.isNotBlank() },
            betas = p[K.updatesBeta] ?: (AppVersion.parse(BuildConfig.VERSION_NAME)?.isBeta == true))
    }
    suspend fun updatesNow() = updates.first()
    suspend fun setUpdatesAuto(on: Boolean) = context.dataStore.edit { it[K.updatesAuto] = on }
    suspend fun setUpdatesBeta(on: Boolean) = context.dataStore.edit { it[K.updatesBeta] = on }
    suspend fun setUpdatesLastCheck(at: Long) = context.dataStore.edit { it[K.updatesLastCheck] = at }
    /** The version whose patch notes were shown (or that the app first ran as); null on a fresh install. */
    val lastSeenVersion: Flow<String?> = context.dataStore.data.map { it[K.lastSeenVersion] }
    suspend fun setLastSeenVersion(v: String) = context.dataStore.edit { it[K.lastSeenVersion] = v }
    suspend fun setGithubToken(token: String?) = context.dataStore.edit { if (token.isNullOrBlank()) it.remove(K.githubToken) else it[K.githubToken] = token.trim() }

    val debugLog: Flow<Boolean> = context.dataStore.data.map { it[K.debugLog] ?: false }

    /** CUEd's own full-screen player over the lock screen while music plays. Off by default: it needs the overlay permission on Android 10+. */
    val lockScreen: Flow<Boolean> = context.dataStore.data.map { it[K.lockScreen] ?: false }
    suspend fun setLockScreen(on: Boolean) = context.dataStore.edit { it[K.lockScreen] = on }
    suspend fun setDebugLog(on: Boolean) = context.dataStore.edit { it[K.debugLog] = on }

    val car: Flow<CarSettings> = context.dataStore.data.map { p ->
        CarSettings(carMode = p[K.carMode] ?: false, autoCarMode = p[K.autoCarMode] ?: true, speedTrigger = p[K.carSpeedTrigger] ?: false, speedKmh = p[K.carSpeedKmh] ?: 30)
    }

    val ui: Flow<UiSettings> = context.dataStore.data.map { p ->
        UiSettings(
            scrubberMode = p[K.scrubber]?.let { runCatching { ScrubberMode.valueOf(it) }.getOrNull() } ?: ScrubberMode.REACTIVE_SPECTROGRAM,
            visualDelayMs = p[K.visualDelay] ?: 120,
            spectrumBands = p[K.bands] ?: 48,
        )
    }

    /** Developer mode: shows the Termux and companion backends, their tools, and the theme colours. Off by default. */
    val devMode: Flow<Boolean> = context.dataStore.data.map { it[K.devMode] ?: false }
    suspend fun setDevMode(on: Boolean) = context.dataStore.edit { it[K.devMode] = on }

    /** The custom theme as saved (developer mode), defaults for anything unset. */
    val theme: Flow<ThemeColors> = context.dataStore.data.map { p ->
        ThemeColors.KEYS.fold(ThemeColors.DEFAULT) { acc, k ->
            p[K.theme(k)]?.let { ThemeColors.normalise(it) }?.let { acc.with(k, it) } ?: acc
        }
    }

    /** What the app actually paints with: the custom theme only while developer mode is on, else the default. */
    val effectiveTheme: Flow<ThemeColors> = kotlinx.coroutines.flow.combine(devMode, theme) { on, t -> if (on) t else ThemeColors.DEFAULT }

    suspend fun setTheme(t: ThemeColors) = context.dataStore.edit { p ->
        for (k in ThemeColors.KEYS) {
            val v = ThemeColors.normalise(t.get(k))
            if (v == null || v == ThemeColors.DEFAULT.get(k)) p.remove(K.theme(k)) else p[K.theme(k)] = v
        }
    }

    suspend fun resetTheme() = context.dataStore.edit { p -> for (k in ThemeColors.KEYS) p.remove(K.theme(k)) }

    val download: Flow<DownloadSettings> = context.dataStore.data.map { p ->
        val dev = p[K.devMode] ?: false
        val chosen = p[K.backend]?.let { runCatching { DownloadBackend.valueOf(it) }.getOrNull() } ?: DownloadBackend.BUILT_IN
        DownloadSettings(
            // Without developer mode the other backends do not exist: every job runs built-in, whatever was chosen before.
            backend = if (dev) chosen else DownloadBackend.BUILT_IN,
            devMode = dev,
            companionUrl = p[K.companionUrl] ?: "http://192.168.1.10:8766",
            format = p[K.format] ?: "mp3",
            generateLrc = p[K.generateLrc] ?: false,
            fetchLyricsAfter = p[K.fetchLyricsAfter] ?: true,
            // The Spotify Web API is a developer-mode feature: the saved keys stay put but are not handed out while it is off.
            spotifyClientId = if (dev) p[K.spotifyId]?.takeIf { it.isNotBlank() } else null,
            spotifyClientSecret = if (dev) p[K.spotifySecret]?.takeIf { it.isNotBlank() } else null,
            enrichOnline = p[K.enrich] ?: true,
        )
    }

    val sharePort: Flow<Int> = context.dataStore.data.map { it[K.sharePort] ?: 8765 }

    suspend fun playbackNow() = playback.first()
    suspend fun uiNow() = ui.first()
    suspend fun downloadNow() = download.first()

    suspend fun setCrossfadeEnabled(on: Boolean) = context.dataStore.edit { it[K.crossfadeEnabled] = on }
    suspend fun setCrossfadeMs(ms: Long) = context.dataStore.edit { it[K.crossfadeMs] = ms.coerceIn(1_000L, 20_000L) }
    suspend fun setTempoMatchMs(ms: Long) = context.dataStore.edit { it[K.tempoMatchMs] = ms.coerceIn(2_000L, 32_000L) }
    suspend fun setSkipSilence(on: Boolean) = context.dataStore.edit { it[K.skipSilence] = on }
    suspend fun setSilenceThresholdDb(db: Float) = context.dataStore.edit { it[K.silenceThresholdDb] = db.coerceIn(-80f, -20f) }
    suspend fun setSilenceToleranceMs(ms: Int) = context.dataStore.edit { it[K.silenceToleranceMs] = ms.coerceIn(100, 5_000) }
    suspend fun setKaraoke(on: Boolean) = context.dataStore.edit { it[K.karaoke] = on }
    suspend fun setKaraokeStrength(v: Float) = context.dataStore.edit { it[K.karaokeStrength] = v.coerceIn(0f, 1f) }
    suspend fun setPartyControls(on: Boolean) = context.dataStore.edit { it[K.partyControls] = on }
    suspend fun setCarMode(on: Boolean) = context.dataStore.edit { it[K.carMode] = on }
    suspend fun setAutoCarMode(on: Boolean) = context.dataStore.edit { it[K.autoCarMode] = on }
    suspend fun setCarSpeedTrigger(on: Boolean) = context.dataStore.edit { it[K.carSpeedTrigger] = on }
    suspend fun setCarSpeedKmh(kmh: Int) = context.dataStore.edit { it[K.carSpeedKmh] = kmh.coerceIn(10, 120) }
    suspend fun setCurve(curve: CrossfadeCurve) = context.dataStore.edit { it[K.curve] = curve.name }
    suspend fun setTempoMatch(on: Boolean) = context.dataStore.edit { it[K.tempoMatch] = on }
    suspend fun setMaxStretchPercent(v: Float) = context.dataStore.edit { it[K.maxStretch] = v.coerceIn(1f, 16f) }
    suspend fun setMinBpmConfidence(v: Float) = context.dataStore.edit { it[K.minConfidence] = v.coerceIn(0f, 1f) }
    suspend fun setScrubberMode(mode: ScrubberMode) = context.dataStore.edit { it[K.scrubber] = mode.name }
    suspend fun setVisualDelayMs(ms: Int) = context.dataStore.edit { it[K.visualDelay] = ms.coerceIn(0, 500) }
    suspend fun setSpectrumBands(n: Int) = context.dataStore.edit { it[K.bands] = n.coerceIn(16, 96) }
    suspend fun setDownloadBackend(b: DownloadBackend) = context.dataStore.edit { it[K.backend] = b.name }
    suspend fun setCompanionUrl(url: String) = context.dataStore.edit { it[K.companionUrl] = url.trim().trimEnd('/') }
    suspend fun setDownloadFormat(fmt: String) = context.dataStore.edit { it[K.format] = fmt }
    suspend fun setSpotifyKeys(id: String?, secret: String?) = context.dataStore.edit {
        if (id.isNullOrBlank()) it.remove(K.spotifyId) else it[K.spotifyId] = id.trim()
        if (secret.isNullOrBlank()) it.remove(K.spotifySecret) else it[K.spotifySecret] = secret.trim()
    }
    suspend fun setGenerateLrc(on: Boolean) = context.dataStore.edit { it[K.generateLrc] = on }
    suspend fun setFetchLyricsAfter(on: Boolean) = context.dataStore.edit { it[K.fetchLyricsAfter] = on }
    suspend fun setEnrichOnline(on: Boolean) = context.dataStore.edit { it[K.enrich] = on }
    suspend fun setSharePort(port: Int) = context.dataStore.edit { it[K.sharePort] = port.coerceIn(1024, 65535) }
}
