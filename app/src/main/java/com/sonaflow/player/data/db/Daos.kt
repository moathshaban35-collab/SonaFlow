package com.sonaflow.player.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites ORDER BY addedAt DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int = 40): List<FavoriteEntity>

    @Query("SELECT COUNT(*) FROM favorites")
    fun observeCount(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE videoId = :videoId)")
    fun observeIsFavorite(videoId: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE videoId = :videoId)")
    suspend fun isFavorite(videoId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE videoId = :videoId")
    suspend fun deleteById(videoId: String)
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY lastPlayedAt DESC LIMIT 60")
    fun observeRecent(): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history ORDER BY lastPlayedAt DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int = 60): List<HistoryEntity>

    @Query("SELECT * FROM history WHERE videoId = :videoId LIMIT 1")
    suspend fun getById(videoId: String): HistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HistoryEntity)

    @Query(
        "UPDATE history SET lastPositionMs = :positionMs, watchedSeconds = MAX(watchedSeconds, :watchedSeconds), " +
            "completionRatio = MAX(completionRatio, :completionRatio), lastPlayedAt = :timestamp WHERE videoId = :videoId"
    )
    suspend fun updateWatchProgress(
        videoId: String,
        positionMs: Long,
        watchedSeconds: Long,
        completionRatio: Float,
        timestamp: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM history")
    suspend fun clearAll()
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status = 'COMPLETED' ORDER BY createdAt DESC")
    fun observeCompleted(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE videoId = :videoId AND status = 'COMPLETED' LIMIT 1")
    suspend fun getCompletedForVideo(videoId: String): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    @Query("UPDATE downloads SET status = :status, progress = :progress, downloadedBytes = :downloaded, totalBytes = :total, errorMessage = :error WHERE id = :id")
    suspend fun updateProgress(
        id: String,
        status: String,
        progress: Int,
        downloaded: Long,
        total: Long,
        error: String? = null
    )

    @Query("UPDATE downloads SET status = 'COMPLETED', progress = 100, localFilePath = :filePath, fileSizeBytes = :fileSize, qualityLabel = :qualityLabel, errorMessage = NULL WHERE id = :id")
    suspend fun markCompleted(id: String, filePath: String, fileSize: Long, qualityLabel: String)

    @Query("UPDATE downloads SET status = :status, errorMessage = :error WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, error: String? = null)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY subscribedAt DESC")
    fun observeAll(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions ORDER BY subscribedAt DESC")
    suspend fun getAllOnce(): List<SubscriptionEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM subscriptions WHERE channelUrl = :channelUrl)")
    suspend fun isSubscribed(channelUrl: String): Boolean

    @Query("SELECT * FROM subscriptions WHERE channelUrl = :channelUrl LIMIT 1")
    suspend fun getByUrl(channelUrl: String): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SubscriptionEntity)

    @Query("DELETE FROM subscriptions WHERE channelUrl = :channelUrl")
    suspend fun deleteByUrl(channelUrl: String)
}

@Dao
interface SearchSignalDao {
    @Query("SELECT * FROM search_signals ORDER BY lastSearchedAt DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int = 30): List<SearchSignalEntity>

    @Query("SELECT * FROM search_signals WHERE queryNormalized = :normalized LIMIT 1")
    suspend fun getByKey(normalized: String): SearchSignalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SearchSignalEntity)

    @Query("DELETE FROM search_signals")
    suspend fun clearAll()
}

@Dao
interface CachedFeedDao {
    @Query("SELECT * FROM cached_feeds WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun get(cacheKey: String): CachedFeedEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: CachedFeedEntity)

    @Query("DELETE FROM cached_feeds WHERE updatedAtMs < :olderThanMs")
    suspend fun pruneOlderThan(olderThanMs: Long)
}
