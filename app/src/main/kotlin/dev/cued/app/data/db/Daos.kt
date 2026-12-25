package dev.cued.app.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'music' ORDER BY title COLLATE NOCASE")
    fun observeAll(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'music'")
    suspend fun all(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'long' ORDER BY lastPlayedAt DESC, addedAt DESC")
    fun observeLong(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'long' ORDER BY lastPlayedAt DESC, addedAt DESC")
    suspend fun allLong(): List<TrackEntity>

    @Query("UPDATE tracks SET kind = :kind WHERE id = :id")
    suspend fun setKind(id: Long, kind: String)

    @Query("UPDATE tracks SET genresLocked = :locked WHERE id = :id")
    suspend fun setGenresLocked(id: Long, locked: Boolean)

    @Query("SELECT id FROM tracks WHERE missing = 0 AND kind = 'music' AND genresLocked = 0")
    suspend fun unlockedMusicIds(): List<Long>

    @Query("SELECT id FROM tracks WHERE genresLocked = 1")
    suspend fun lockedIds(): List<Long>

    @Query("SELECT t.id FROM tracks t WHERE t.missing = 0 AND t.kind = 'music' AND t.genresLocked = 0 AND NOT EXISTS (SELECT 1 FROM track_genres g WHERE g.trackId = t.id)")
    suspend fun unlabelledMusicIds(): List<Long>

    @Query("SELECT t.* FROM tracks t WHERE t.missing = 0 AND t.kind = 'music' AND NOT EXISTS (SELECT 1 FROM track_genres g WHERE g.trackId = t.id) ORDER BY t.artist COLLATE NOCASE, t.title COLLATE NOCASE")
    fun observeUnlabelled(): Flow<List<TrackEntity>>

    @Query("SELECT COUNT(*) FROM tracks t WHERE t.missing = 0 AND t.kind = 'music' AND NOT EXISTS (SELECT 1 FROM track_genres g WHERE g.trackId = t.id)")
    fun observeUnlabelledCount(): Flow<Int>

    @Query("UPDATE tracks SET resumeMs = :ms WHERE id = :id")
    suspend fun setResume(id: Long, ms: Long)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM tracks")
    suspend fun allIncludingMissing(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun byId(id: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id = :id")
    fun observeById(id: Long): Flow<TrackEntity?>

    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE mediaStoreId = :mediaStoreId")
    suspend fun byMediaStoreId(mediaStoreId: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE missing = 0 AND title = :title COLLATE NOCASE AND artist = :artist COLLATE NOCASE LIMIT 1")
    suspend fun byTitleArtist(title: String, artist: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE kind = 'station'")
    suspend fun stationRows(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'music' AND title = :title COLLATE NOCASE AND artist = :artist COLLATE NOCASE LIMIT 1")
    suspend fun musicByTitleArtist(title: String, artist: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'music' AND (artist LIKE '%' || :artist || '%' OR albumArtist LIKE '%' || :artist || '%')")
    suspend fun musicByArtist(artist: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE addedAt >= :since AND missing = 0")
    suspend fun addedSince(since: Long): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'music' AND (title LIKE '%' || :q || '%' OR artist LIKE '%' || :q || '%' OR album LIKE '%' || :q || '%') ORDER BY title COLLATE NOCASE")
    fun search(q: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE missing = 0 AND kind = 'music' AND analysedAt IS NULL ORDER BY lastPlayedAt DESC, addedAt DESC LIMIT :limit")
    suspend fun unanalysed(limit: Int): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(track: TrackEntity): Long

    @Update
    suspend fun update(track: TrackEntity)

    @Query("UPDATE tracks SET favourite = :fav WHERE id = :id")
    suspend fun setFavourite(id: Long, fav: Boolean)

    @Query("UPDATE tracks SET playCount = playCount + 1, lastPlayedAt = :at WHERE id = :id")
    suspend fun recordPlay(id: Long, at: Long)

    @Query("UPDATE tracks SET skipCount = skipCount + 1 WHERE id = :id")
    suspend fun recordSkip(id: Long)

    @Query("UPDATE tracks SET bpm = :bpm, bpmConfidence = :confidence, firstBeatSec = :firstBeat, spectrogramPath = :spectrogramPath, analysedAt = :at WHERE id = :id")
    suspend fun setAnalysis(id: Long, bpm: Float?, confidence: Float?, firstBeat: Float?, spectrogramPath: String?, at: Long)

    /** Adds the history of a removed duplicate to the copy that stays. */
    @Query("UPDATE tracks SET playCount = playCount + :plays, skipCount = skipCount + :skips, favourite = MAX(favourite, :favourite), lastPlayedAt = CASE WHEN :lastPlayedAt IS NOT NULL AND (lastPlayedAt IS NULL OR lastPlayedAt < :lastPlayedAt) THEN :lastPlayedAt ELSE lastPlayedAt END WHERE id = :id")
    suspend fun addHistory(id: Long, plays: Int, skips: Int, favourite: Boolean, lastPlayedAt: Long?)

    @Query("UPDATE tracks SET missing = :missing WHERE id = :id")
    suspend fun setMissing(id: Long, missing: Boolean)

    @Query("UPDATE tracks SET sourceLink = :link WHERE id = :id")
    suspend fun setSourceLink(id: Long, link: String?)

    // Genres
    @Query("SELECT genre FROM track_genres WHERE trackId = :trackId ORDER BY genre")
    suspend fun genresOf(trackId: Long): List<String>

    @Query("SELECT * FROM track_genres")
    suspend fun allGenreRows(): List<TrackGenreEntity>

    @Query("SELECT * FROM track_genres")
    fun observeGenreRows(): Flow<List<TrackGenreEntity>>

    @Query("SELECT DISTINCT genre FROM track_genres ORDER BY genre COLLATE NOCASE")
    fun observeGenres(): Flow<List<String>>

    @Query("SELECT t.* FROM tracks t JOIN track_genres g ON g.trackId = t.id WHERE g.genre = :genre AND t.missing = 0 AND t.kind = 'music' ORDER BY t.title COLLATE NOCASE")
    fun observeByGenre(genre: String): Flow<List<TrackEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addGenre(row: TrackGenreEntity)

    @Query("DELETE FROM track_genres WHERE trackId = :trackId AND genre = :genre")
    suspend fun removeGenre(trackId: Long, genre: String)

    @Query("DELETE FROM track_genres WHERE trackId = :trackId")
    suspend fun clearGenres(trackId: Long)

    @Transaction
    suspend fun setGenres(trackId: Long, genres: Collection<String>) {
        clearGenres(trackId)
        for (g in genres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()) addGenre(TrackGenreEntity(trackId, g))
    }
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun observe(id: Long): Flow<PlaylistEntity?>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun byId(id: Long): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun byName(name: String): PlaylistEntity?

    @Insert
    suspend fun insert(p: PlaylistEntity): Long

    @Update
    suspend fun update(p: PlaylistEntity)

    @Delete
    suspend fun delete(p: PlaylistEntity)

    @Query("SELECT t.* FROM tracks t JOIN playlist_tracks pt ON pt.trackId = t.id WHERE pt.playlistId = :playlistId ORDER BY pt.position")
    fun observeTracks(playlistId: Long): Flow<List<TrackEntity>>

    @Query("SELECT t.* FROM tracks t JOIN playlist_tracks pt ON pt.trackId = t.id WHERE pt.playlistId = :playlistId ORDER BY pt.position")
    suspend fun tracks(playlistId: Long): List<TrackEntity>

    @Query("SELECT COUNT(*) FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun count(playlistId: Long): Int

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position")
    suspend fun rows(playlistId: Long): List<PlaylistTrackEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRow(row: PlaylistTrackEntity)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeRow(playlistId: Long, trackId: Long)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun clearRows(playlistId: Long)

    @Transaction
    suspend fun addTrack(playlistId: Long, trackId: Long) {
        insertRow(PlaylistTrackEntity(playlistId, trackId, count(playlistId)))
    }

    @Transaction
    suspend fun reorder(playlistId: Long, trackIds: List<Long>) {
        clearRows(playlistId)
        trackIds.forEachIndexed { i, id -> insertRow(PlaylistTrackEntity(playlistId, id, i)) }
    }

    @Query("SELECT * FROM playlist_tracks WHERE trackId = :trackId")
    suspend fun rowsOf(trackId: Long): List<PlaylistTrackEntity>

    @Query("SELECT playlistId FROM playlist_tracks WHERE trackId = :trackId")
    suspend fun playlistsContaining(trackId: Long): List<Long>
}

@Dao
interface PlayEventDao {
    @Insert
    suspend fun insert(e: PlayEventEntity)

    @Query("SELECT * FROM play_events WHERE at >= :since ORDER BY at")
    suspend fun since(since: Long): List<PlayEventEntity>

    @Query("SELECT * FROM play_events WHERE at >= :since ORDER BY at")
    fun observeSince(since: Long): Flow<List<PlayEventEntity>>

    /** Plays of a removed duplicate count for the copy that stays. */
    @Query("UPDATE play_events SET trackId = :to WHERE trackId = :from")
    suspend fun move(from: Long, to: Long)

    @Query("SELECT MAX(sessionId) FROM play_events")
    suspend fun lastSessionId(): Long?

    @Query("SELECT MAX(at) FROM play_events")
    suspend fun lastEventAt(): Long?

    @Query("DELETE FROM play_events")
    suspend fun deleteAll()
}

@Dao
interface DownloadJobDao {
    @Query("SELECT * FROM download_jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadJobEntity>>

    @Query("SELECT * FROM download_jobs WHERE status IN ('QUEUED','RUNNING') ORDER BY createdAt")
    suspend fun pending(): List<DownloadJobEntity>

    @Query("SELECT * FROM download_jobs WHERE status = 'DONE'")
    suspend fun done(): List<DownloadJobEntity>

    @Query("SELECT * FROM download_jobs WHERE id = :id")
    suspend fun byId(id: Long): DownloadJobEntity?

    @Insert
    suspend fun insert(j: DownloadJobEntity): Long

    @Update
    suspend fun update(j: DownloadJobEntity)

    @Query("DELETE FROM download_jobs WHERE status IN ('DONE','FAILED')")
    suspend fun clearFinished()

    @Query("DELETE FROM download_jobs WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM download_jobs WHERE status = 'RUNNING'")
    suspend fun running(): List<DownloadJobEntity>

    @Query("UPDATE download_jobs SET message = :message WHERE status = 'QUEUED' AND backend = :backend")
    suspend fun setQueuedMessage(backend: String, message: String?)

    @Query("UPDATE download_jobs SET message = NULL WHERE status = 'QUEUED' AND message LIKE :start || '%'")
    suspend fun clearQueuedMessage(start: String)

    @Query("UPDATE download_jobs SET artworkUrl = :url WHERE id = :id")
    suspend fun setArtwork(id: Long, url: String?)

    /** Atomic and status-guarded: a late progress tick can never drag a finished job back to RUNNING. */
    @Query("UPDATE download_jobs SET progress = :p WHERE id = :id AND status = 'RUNNING'")
    suspend fun setProgress(id: Long, p: Float)

    @Query("UPDATE download_jobs SET status = :status, progress = :progress, message = :message, finishedAt = :finishedAt WHERE id = :id")
    suspend fun finish(id: Long, status: String, progress: Float, message: String?, finishedAt: Long?)
}

@Dao
interface LyricsDao {
    @Query("SELECT * FROM lyrics WHERE trackId = :trackId")
    fun observe(trackId: Long): Flow<LyricsEntity?>

    @Query("SELECT * FROM lyrics WHERE trackId = :trackId")
    suspend fun get(trackId: Long): LyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(l: LyricsEntity)

    @Query("DELETE FROM lyrics WHERE trackId = :trackId")
    suspend fun deleteFor(trackId: Long)

    @Query("SELECT t.id FROM tracks t LEFT JOIN lyrics l ON l.trackId = t.id WHERE t.missing = 0 AND t.kind = 'music' AND (l.trackId IS NULL OR (l.source = 'none' AND l.fetchedAt < :retryBefore))")
    suspend fun trackIdsWithoutLyrics(retryBefore: Long): List<Long>

    @Query("SELECT COUNT(*) FROM lyrics WHERE source != 'none'")
    fun observeCount(): Flow<Int>
}

@Dao
interface FeedDao {
    @Query("SELECT * FROM feed_artists WHERE followed = 1 ORDER BY name COLLATE NOCASE")
    fun observeFollowed(): Flow<List<FeedArtistEntity>>

    @Query("SELECT * FROM feed_artists")
    suspend fun allArtists(): List<FeedArtistEntity>

    @Query("SELECT * FROM feed_artists WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun artist(name: String): FeedArtistEntity?

    @Query("SELECT * FROM feed_artists WHERE name = :name COLLATE NOCASE LIMIT 1")
    fun observeArtist(name: String): Flow<FeedArtistEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtist(a: FeedArtistEntity)

    @Query("UPDATE feed_artists SET followed = :on WHERE name = :name COLLATE NOCASE")
    suspend fun setFollowed(name: String, on: Boolean)

    @Query("UPDATE feed_artists SET mbid = :mbid, lastRefreshAt = :at, lastError = :error WHERE name = :name")
    suspend fun markRefreshed(name: String, mbid: String?, at: Long, error: String?)

    @Query("UPDATE feed_artists SET spotifyId = :spotifyId WHERE name = :name")
    suspend fun setSpotifyId(name: String, spotifyId: String?)

    @Query("DELETE FROM feed_artists WHERE name = :name COLLATE NOCASE")
    suspend fun deleteArtist(name: String)

    @Query("SELECT * FROM releases WHERE dateMs >= :sinceMs AND dateMs <= :untilMs AND artist IN (SELECT name FROM feed_artists WHERE followed = 1) ORDER BY dateMs DESC, fetchedAt DESC LIMIT :limit")
    fun observeRecent(sinceMs: Long, untilMs: Long, limit: Int): Flow<List<ReleaseEntity>>

    @Query("SELECT * FROM releases WHERE artist = :artist COLLATE NOCASE ORDER BY dateMs DESC, title COLLATE NOCASE")
    fun observeReleases(artist: String): Flow<List<ReleaseEntity>>

    @Query("SELECT * FROM releases WHERE artist = :artist COLLATE NOCASE ORDER BY dateMs DESC LIMIT 1")
    fun observeLatest(artist: String): Flow<ReleaseEntity?>

    @Query("SELECT * FROM releases WHERE id = :id")
    suspend fun release(id: String): ReleaseEntity?

    @Query("SELECT * FROM releases WHERE id = :id")
    fun observeRelease(id: String): Flow<ReleaseEntity?>

    @Query("SELECT * FROM releases WHERE dateMs >= :sinceMs AND tracksFetchedAt = 0 AND artist IN (SELECT name FROM feed_artists WHERE followed = 1) ORDER BY dateMs DESC LIMIT :limit")
    suspend fun recentWithoutTracks(sinceMs: Long, limit: Int): List<ReleaseEntity>

    /** IGNORE, not REPLACE: a replace would delete the row and cascade away its tracks. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRelease(r: ReleaseEntity): Long

    @Query("UPDATE releases SET title = :title, type = :type, date = :date, dateMs = :dateMs, coverUrl = :coverUrl, fetchedAt = :at WHERE id = :id")
    suspend fun updateRelease(id: String, title: String, type: String, date: String, dateMs: Long, coverUrl: String?, at: Long)

    @Query("DELETE FROM releases WHERE artist = :artist COLLATE NOCASE AND source != :source")
    suspend fun pruneOtherSource(artist: String, source: String)

    @Query("DELETE FROM releases WHERE artist = :artist COLLATE NOCASE AND id NOT IN (:keep)")
    suspend fun pruneReleases(artist: String, keep: List<String>)

    @Query("UPDATE releases SET tracksFetchedAt = :at WHERE id = :id")
    suspend fun setTracksFetched(id: String, at: Long)

    @Query("SELECT * FROM release_tracks WHERE releaseId = :id ORDER BY position")
    fun observeTracks(id: String): Flow<List<ReleaseTrackEntity>>

    @Query("SELECT * FROM release_tracks WHERE releaseId = :id ORDER BY position")
    suspend fun tracks(id: String): List<ReleaseTrackEntity>

    @Query("SELECT * FROM release_tracks")
    suspend fun allTracks(): List<ReleaseTrackEntity>

    @Query("DELETE FROM release_tracks WHERE releaseId = :id")
    suspend fun clearTracks(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(rows: List<ReleaseTrackEntity>)

    @Transaction
    suspend fun replaceTracks(id: String, rows: List<ReleaseTrackEntity>) {
        clearTracks(id)
        insertTracks(rows)
        setTracksFetched(id, System.currentTimeMillis())
    }
}
