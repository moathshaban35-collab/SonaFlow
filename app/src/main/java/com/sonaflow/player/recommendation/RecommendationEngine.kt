package com.sonaflow.player.recommendation

import com.sonaflow.player.data.cache.FeedCacheManager
import com.sonaflow.player.data.cache.FeedCacheResult
import com.sonaflow.player.data.db.FavoriteEntity
import com.sonaflow.player.data.db.HistoryEntity
import com.sonaflow.player.data.db.SearchSignalEntity
import com.sonaflow.player.data.db.SonaFlowDatabase
import com.sonaflow.player.data.db.SubscriptionEntity
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.extractor.YouTubeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.exp

data class UserInterestProfile(
    val channelWeights: Map<String, Double>,
    val keywordWeights: Map<String, Double>,
    val topChannels: List<String>,
    val topKeywords: List<String>,
    val seedVideoIds: List<String>,
    val subscribedChannelUrls: Set<String>,
    val watchedVideoIds: Set<String>,
    val hasSignals: Boolean
)

/**
 * Pure, deterministic, unit-testable core of the on-device recommendation scorer.
 */
object RecommendationScorer {

    private const val HALF_LIFE_MS = 7.0 * 24.0 * 60.0 * 60.0 * 1000.0 // 7 days

    private val STOP_WORDS = setOf(
        // Arabic common stop words & generic media filler
        "في", "من", "على", "إلى", "الى", "عن", "مع", "هذا", "هذه", "ذلك", "التي", "الذي",
        "كان", "كانت", "ما", "لم", "لن", "لا", "نعم", "كل", "بعد", "قبل", "بين", "حتى",
        "أو", "او", "ثم", "هو", "هي", "هم", "نحن", "أنت", "انا", "أنا", "فيديو", "الحلقة",
        "كامل", "كاملة", "جديد", "حصري", "حصريا", "حصرياً", "الرسمي", "مترجم", "مترجمة",
        "بالعربي", "عربي", "العربي", "اليوم", "الان", "الآن", "فقط", "كيف", "لماذا",
        // English common stop words & media filler
        "the", "and", "for", "with", "from", "that", "this", "your", "you", "are", "was",
        "official", "video", "music", "audio", "lyric", "lyrics", "full", "live", "new",
        "episode", "part", "feat", "ft", "hd", "4k", "2024", "2025", "2026", "2027", "youtube"
    )

    fun extractKeywords(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return text
            .lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .split(Regex("""\s+"""))
            .map { it.trim() }
            .filter { token ->
                token.length >= 3 &&
                    !token.all { it.isDigit() } &&
                    token !in STOP_WORDS
            }
            .distinct()
    }

    fun buildInterestProfile(
        history: List<HistoryEntity>,
        favorites: List<FavoriteEntity>,
        subscriptions: List<SubscriptionEntity>,
        searches: List<SearchSignalEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): UserInterestProfile {
        val channelWeights = mutableMapOf<String, Double>()
        val keywordWeights = mutableMapOf<String, Double>()
        val seedCandidates = mutableListOf<Pair<String, Double>>()
        val watchedIds = mutableSetOf<String>()
        val subscribedUrls = subscriptions.map { it.channelUrl }.toSet()

        fun recencyDecay(timestampMs: Long): Double {
            val ageMs = (nowMs - timestampMs).coerceAtLeast(0L).toDouble()
            return exp(-ageMs / HALF_LIFE_MS).coerceIn(0.15, 1.0)
        }

        // 1. Watched videos weighted by watch time, completion ratio & recency
        for (h in history) {
            watchedIds.add(h.videoId)
            val completionBoost = 0.5 + (2.5 * h.completionRatio.coerceIn(0f, 1f))
            val watchTimeBoost = (h.watchedSeconds.coerceAtMost(600L) / 180.0)
            val repeatBoost = 1.0 + ((h.watchCount - 1).coerceIn(0, 4) * 0.35)
            val weight = (completionBoost + watchTimeBoost) * repeatBoost * recencyDecay(h.lastPlayedAt)

            addChannelWeight(channelWeights, h.channel, h.channelUrl, weight)
            for (kw in extractKeywords(h.title)) {
                keywordWeights[kw] = (keywordWeights[kw] ?: 0.0) + weight
            }
            if (h.completionRatio >= 0.25f || h.watchedSeconds >= 20L || h.watchCount >= 1) {
                seedCandidates.add(h.videoId to weight)
            }
        }

        // 2. Favorited videos (high explicit preference)
        for (f in favorites) {
            val weight = 4.0 * recencyDecay(f.addedAt)
            addChannelWeight(channelWeights, f.channel, f.channelUrl, weight)
            for (kw in extractKeywords(f.title)) {
                keywordWeights[kw] = (keywordWeights[kw] ?: 0.0) + (weight * 1.1)
            }
            seedCandidates.add(f.videoId to (weight * 1.3))
        }

        // 3. Subscribed channels (strongest channel affinity)
        for (s in subscriptions) {
            val weight = 5.0 * recencyDecay(s.subscribedAt).coerceAtLeast(0.6)
            addChannelWeight(channelWeights, s.channelName, s.channelUrl, weight)
        }

        // 4. Recent search queries (explicit topic intent)
        for (q in searches) {
            val countBoost = 1.0 + ((q.searchCount - 1).coerceIn(0, 5) * 0.4)
            val weight = 2.8 * countBoost * recencyDecay(q.lastSearchedAt)
            for (kw in extractKeywords(q.displayQuery)) {
                keywordWeights[kw] = (keywordWeights[kw] ?: 0.0) + weight
            }
        }

        val topChannels = channelWeights.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(8)

        val topKeywords = keywordWeights.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(8)

        val seedVideoIds = seedCandidates
            .groupBy { it.first }
            .mapValues { (_, pairs) -> pairs.sumOf { it.second } }
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(3)

        val hasSignals = history.isNotEmpty() || favorites.isNotEmpty() ||
            subscriptions.isNotEmpty() || searches.isNotEmpty()

        return UserInterestProfile(
            channelWeights = channelWeights,
            keywordWeights = keywordWeights,
            topChannels = topChannels,
            topKeywords = topKeywords,
            seedVideoIds = seedVideoIds,
            subscribedChannelUrls = subscribedUrls,
            watchedVideoIds = watchedIds,
            hasSignals = hasSignals
        )
    }

    fun rankAndDiversify(
        candidates: List<TrackItem>,
        profile: UserInterestProfile,
        excludeVideoIds: Set<String> = profile.watchedVideoIds,
        maxItems: Int = 32
    ): List<TrackItem> {
        val unique = candidates
            .filter { it.videoId.isNotBlank() && it.videoId !in excludeVideoIds }
            .distinctBy { it.videoId }

        if (unique.isEmpty()) return emptyList()

        val scored = unique.mapIndexed { idx, track ->
            var score = 0.0

            // Channel affinity
            val chKey = track.channel.trim().lowercase(Locale.ROOT)
            score += (profile.channelWeights[chKey] ?: 0.0) * 1.6
            if (track.channelUrl.isNotBlank()) {
                score += (profile.channelWeights[track.channelUrl] ?: 0.0) * 1.8
                if (track.channelUrl in profile.subscribedChannelUrls) {
                    score += 4.5
                }
            }

            // Topic / keyword affinity
            val titleKeywords = extractKeywords(track.title)
            var kwHits = 0
            for (kw in titleKeywords) {
                val w = profile.keywordWeights[kw] ?: 0.0
                if (w > 0.0) {
                    score += w
                    kwHits++
                }
            }
            if (kwHits >= 2) score += 1.5

            // Mild freshness bonus for recent uploads
            if (track.uploadDateMs > 0L) {
                val ageDays = ((System.currentTimeMillis() - track.uploadDateMs).coerceAtLeast(0L)) / 86_400_000.0
                score += (2.0 / (1.0 + ageDays / 3.0))
            }

            // Tiny tie-breaker preserving original blend position
            score += (1.0 / (1.0 + idx * 0.15))

            track to score
        }.sortedByDescending { it.second }
            .map { it.first }
            .toMutableList()

        // Diversity pass: prevent >2 consecutive videos from the same channel
        val result = ArrayList<TrackItem>(minOf(maxItems, scored.size))
        while (scored.isNotEmpty() && result.size < maxItems) {
            val last1 = result.getOrNull(result.lastIndex)?.channel?.lowercase(Locale.ROOT)
            val last2 = result.getOrNull(result.lastIndex - 1)?.channel?.lowercase(Locale.ROOT)
            val pickedIndex = if (last1 != null && last1 == last2) {
                scored.indexOfFirst { it.channel.lowercase(Locale.ROOT) != last1 }
                    .takeIf { it >= 0 } ?: 0
            } else {
                0
            }
            result.add(scored.removeAt(pickedIndex))
        }
        return result
    }

    private fun addChannelWeight(
        map: MutableMap<String, Double>,
        channelName: String,
        channelUrl: String,
        weight: Double
    ) {
        val normName = channelName.trim().lowercase(Locale.ROOT)
        if (normName.isNotBlank() && normName != "youtube") {
            map[normName] = (map[normName] ?: 0.0) + weight
        }
        if (channelUrl.isNotBlank()) {
            map[channelUrl] = (map[channelUrl] ?: 0.0) + weight
        }
    }
}

/**
 * 100% On-Device Personalized Recommendation Engine backed by Room DB and NewPipeExtractor.
 */
class RecommendationEngine(
    private val database: SonaFlowDatabase,
    private val repository: YouTubeRepository,
    private val feedCache: FeedCacheManager
) {
    suspend fun recordSearchSignal(rawQuery: String) = withContext(Dispatchers.IO) {
        val trimmed = rawQuery.trim()
        if (trimmed.length < 2 || YouTubeRepository.extractVideoId(trimmed) != null) return@withContext
        val normalized = trimmed.lowercase(Locale.ROOT)
        val dao = database.searchSignalDao()
        val existing = dao.getByKey(normalized)
        dao.upsert(
            SearchSignalEntity(
                queryNormalized = normalized,
                displayQuery = trimmed,
                searchCount = (existing?.searchCount ?: 0) + 1,
                lastSearchedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun buildCurrentProfile(): UserInterestProfile = withContext(Dispatchers.IO) {
        val history = database.historyDao().getRecentOnce(60)
        val favorites = database.favoriteDao().getRecentOnce(40)
        val subscriptions = database.subscriptionDao().getAllOnce()
        val searches = database.searchSignalDao().getRecentOnce(30)
        RecommendationScorer.buildInterestProfile(history, favorites, subscriptions, searches)
    }

    suspend fun getCachedForYou(): FeedCacheResult? =
        feedCache.get(FeedCacheManager.KEY_FOR_YOU, FeedCacheManager.DEFAULT_TTL_MS)

    /**
     * Powers the "الكل" (For You) personalized Home feed by blending:
     * 1. Related videos from StreamInfo.relatedItems of recently watched / favorited seeds
     * 2. Fresh uploads from subscribed channels
     * 3. Topic/keyword-matched discoveries based on user's top interests (or diverse multi-topic cold start)
     */
    suspend fun buildPersonalizedForYouFeed(forceRefresh: Boolean = false): List<TrackItem> =
        withContext(Dispatchers.IO) {
            if (!forceRefresh) {
                feedCache.get(FeedCacheManager.KEY_FOR_YOU, FeedCacheManager.DEFAULT_TTL_MS)
                    ?.takeIf { it.isFresh && it.items.isNotEmpty() }
                    ?.let { return@withContext it.items }
            }

            val profile = buildCurrentProfile()
            val subscriptions = database.subscriptionDao().getAllOnce()

            val blended = coroutineScope {
                val relatedDeferred = async {
                    profile.seedVideoIds.take(2).map { videoId ->
                        async { runCatching { repository.fetchRelatedForVideoId(videoId) }.getOrDefault(emptyList()) }
                    }.awaitAll().flatten()
                }

                val subsDeferred = async {
                    if (subscriptions.isNotEmpty()) {
                        runCatching {
                            repository.fetchSubscriptionsFeed(subscriptions, maxChannels = 6, perChannelLimit = 5)
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                }

                val discoveryDeferred = async {
                    val queries = if (profile.topKeywords.size >= 2) {
                        listOf(
                            profile.topKeywords.take(2).joinToString(" "),
                            profile.topKeywords.drop(2).take(2).joinToString(" ").ifBlank { "وثائقي تقنية جيمنج عربي 2026" }
                        )
                    } else {
                        // Diverse cold-start topics (not music-only!)
                        listOf(
                            "تقنية مراجعات ذكاء اصطناعي وبرمجة عربي 2026",
                            "جيمنج وألعاب وانمي عربي 2026",
                            "بودكاست ووثائقيات عربية ممتعة 2026",
                            "أحدث أغاني عربية 2026"
                        )
                    }
                    queries.take(3).map { q ->
                        async { runCatching { repository.search(q).take(10) }.getOrDefault(emptyList()) }
                    }.awaitAll().flatten()
                }

                val related = relatedDeferred.await()
                val subs = subsDeferred.await()
                val discovery = discoveryDeferred.await()

                // Interleave the 3 sources before scoring so all buckets are represented
                interleaveLists(listOf(subs, related, discovery))
            }

            val ranked = RecommendationScorer.rankAndDiversify(
                candidates = blended,
                profile = profile,
                excludeVideoIds = profile.watchedVideoIds,
                maxItems = 36
            ).ifEmpty {
                // If user watched everything in candidates, relax watched exclusion
                RecommendationScorer.rankAndDiversify(
                    candidates = blended,
                    profile = profile,
                    excludeVideoIds = emptySet(),
                    maxItems = 30
                )
            }

            if (ranked.isNotEmpty()) {
                feedCache.put(FeedCacheManager.KEY_FOR_YOU, ranked)
            }
            ranked
        }

    /**
     * Personalizes Watch-screen "فيديوهات مقترحة" by blending current video's StreamInfo.relatedItems
     * with user's interest profile and filtering out already-watched videos.
     */
    suspend fun personalizeWatchRelated(
        currentTrack: TrackItem,
        rawRelated: List<TrackItem>
    ): List<TrackItem> = withContext(Dispatchers.Default) {
        val profile = buildCurrentProfile()
        val cachedForYou = feedCache.get(FeedCacheManager.KEY_FOR_YOU)?.items.orEmpty().take(8)
        val pool = (rawRelated + cachedForYou).filter { it.videoId != currentTrack.videoId }
        val exclude = profile.watchedVideoIds + currentTrack.videoId
        RecommendationScorer.rankAndDiversify(
            candidates = pool,
            profile = profile,
            excludeVideoIds = exclude,
            maxItems = 20
        ).ifEmpty {
            rawRelated.filter { it.videoId != currentTrack.videoId }.distinctBy { it.videoId }
        }
    }

    private fun interleaveLists(lists: List<List<TrackItem>>): List<TrackItem> {
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        val out = ArrayList<TrackItem>()
        for (i in 0 until maxLen) {
            for (l in lists) {
                if (i < l.size) out.add(l[i])
            }
        }
        return out
    }
}
