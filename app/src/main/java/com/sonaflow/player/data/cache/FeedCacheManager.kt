package com.sonaflow.player.data.cache

import com.sonaflow.player.data.db.CachedFeedDao
import com.sonaflow.player.data.db.CachedFeedEntity
import com.sonaflow.player.data.model.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class FeedCacheResult(
    val items: List<TrackItem>,
    val isFresh: Boolean,
    val updatedAtMs: Long
)

/**
 * Two-tier Memory (L1) + Room DB (L2) stale-while-revalidate feed cache.
 * Renders cached Home, Topic, Subscriptions, and Channel feeds immediately without repeated spinners.
 */
class FeedCacheManager(
    private val dao: CachedFeedDao
) {
    private data class MemoryEntry(
        val items: List<TrackItem>,
        val updatedAtMs: Long
    )

    private val memoryCache = ConcurrentHashMap<String, MemoryEntry>()

    suspend fun get(
        cacheKey: String,
        ttlMs: Long = DEFAULT_TTL_MS
    ): FeedCacheResult? {
        val now = System.currentTimeMillis()
        memoryCache[cacheKey]?.let { mem ->
            if (mem.items.isNotEmpty()) {
                return FeedCacheResult(
                    items = mem.items,
                    isFresh = (now - mem.updatedAtMs) < ttlMs,
                    updatedAtMs = mem.updatedAtMs
                )
            }
        }

        return withContext(Dispatchers.IO) {
            val entity = runCatching { dao.get(cacheKey) }.getOrNull() ?: return@withContext null
            val decoded = decodeTracks(entity.jsonPayload)
            if (decoded.isEmpty()) return@withContext null
            memoryCache[cacheKey] = MemoryEntry(decoded, entity.updatedAtMs)
            FeedCacheResult(
                items = decoded,
                isFresh = (now - entity.updatedAtMs) < ttlMs,
                updatedAtMs = entity.updatedAtMs
            )
        }
    }

    suspend fun put(cacheKey: String, items: List<TrackItem>) {
        if (items.isEmpty()) return
        val trimmed = items.take(MAX_ITEMS_PER_FEED)
        val now = System.currentTimeMillis()
        if (memoryCache.size > 32) {
            memoryCache.clear()
        }
        memoryCache[cacheKey] = MemoryEntry(trimmed, now)
        withContext(Dispatchers.IO) {
            runCatching {
                dao.put(
                    CachedFeedEntity(
                        cacheKey = cacheKey,
                        jsonPayload = encodeTracks(trimmed),
                        updatedAtMs = now
                    )
                )
            }
        }
    }

    suspend fun pruneOldEntries() = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - PRUNE_AFTER_MS
        runCatching { dao.pruneOlderThan(cutoff) }
    }

    private fun encodeTracks(items: List<TrackItem>): String {
        val arr = JSONArray()
        for (t in items) {
            arr.put(
                JSONObject().apply {
                    put("id", t.videoId)
                    put("t", t.title)
                    put("c", t.channel)
                    put("d", t.durationSec)
                    put("v", t.viewsText)
                    put("th", t.thumbnailUrl)
                    put("av", t.channelAvatarUrl)
                    put("cu", t.channelUrl)
                    put("up", t.uploadDateMs)
                }
            )
        }
        return arr.toString()
    }

    private fun decodeTracks(raw: String): List<TrackItem> = runCatching {
        val arr = JSONArray(raw)
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val title = o.optString("t")
                if (id.isBlank() || title.isBlank()) continue
                add(
                    TrackItem(
                        videoId = id,
                        title = title,
                        channel = o.optString("c", "YouTube"),
                        durationSec = o.optLong("d", 0L),
                        viewsText = o.optString("v", ""),
                        thumbnailUrl = o.optString("th", "https://i.ytimg.com/vi/$id/hqdefault.jpg"),
                        channelAvatarUrl = o.optString("av", ""),
                        channelUrl = o.optString("cu", ""),
                        uploadDateMs = o.optLong("up", 0L)
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    companion object {
        const val DEFAULT_TTL_MS = 20 * 60 * 1000L // 20 minutes
        const val SUBSCRIPTIONS_TTL_MS = 15 * 60 * 1000L // 15 minutes
        private const val PRUNE_AFTER_MS = 7 * 24 * 60 * 60 * 1000L
        private const val MAX_ITEMS_PER_FEED = 45

        const val KEY_FOR_YOU = "home_for_you"
        const val KEY_SPOTIFY_HOME = "home_spotify_latest"
        const val KEY_SUBSCRIPTIONS_FEED = "subscriptions_unified_feed"
    }
}
