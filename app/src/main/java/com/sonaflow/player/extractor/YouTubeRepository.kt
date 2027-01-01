package com.sonaflow.player.extractor

import com.sonaflow.player.data.db.SubscriptionEntity
import com.sonaflow.player.data.model.AudioStreamOption
import com.sonaflow.player.data.model.ChannelProfile
import com.sonaflow.player.data.model.CommentReplyItem
import com.sonaflow.player.data.model.CommentsPageResult
import com.sonaflow.player.data.model.ExtractedMedia
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.data.model.VideoCommentItem
import com.sonaflow.player.data.model.VideoStreamOption
import com.sonaflow.player.data.model.YouTubeCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.feed.FeedInfo
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class ChannelSession(
    val profile: ChannelProfile,
    val videos: List<TrackItem>,
    val videosTab: ListLinkHandler?,
    val nextPage: Page?
) {
    val hasMore: Boolean get() = videosTab != null && Page.isValid(nextPage)
}

class YouTubeRepository {

    val okHttpClient: OkHttpClient = OkHttpNewPipeDownloader.defaultOkHttpClient()
    private val downloader = OkHttpNewPipeDownloader(okHttpClient)
    private val innerTubeFallback = InnerTubeFallbackExtractor(okHttpClient)

    private data class CacheEntry(
        val media: ExtractedMedia,
        val cachedAtMs: Long
    )

    private data class ChannelCacheEntry(
        val session: ChannelSession,
        val cachedAtMs: Long
    )

    private data class CommentsCacheEntry(
        val info: CommentsInfo,
        val videoId: String,
        val totalCount: Int,
        val isDisabled: Boolean,
        val comments: List<VideoCommentItem>,
        val nextPage: Page?,
        val replyPages: Map<String, Page>,
        val cachedAtMs: Long
    )

    private val streamCache = ConcurrentHashMap<String, CacheEntry>()
    private val channelCache = ConcurrentHashMap<String, ChannelCacheEntry>()
    private val commentsCache = ConcurrentHashMap<String, CommentsCacheEntry>()
    private val categoryFeedCache = ConcurrentHashMap<YouTubeCategory, Pair<List<TrackItem>, Long>>()
    private val networkSemaphore = Semaphore(4)

    @Volatile
    private var initialized = false

    private fun ensureInitialized() {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    NewPipe.init(
                        downloader,
                        Localization("ar", "EG"),
                        ContentCountry("EG")
                    )
                    initialized = true
                }
            }
        }
    }

    suspend fun fetchHomeFeeds(): HomeFeedBundle = withContext(Dispatchers.IO) {
        ensureInitialized()
        coroutineScope {
            val arabicMusicDeferred = async {
                runCatching { search("أحدث أغاني عربية 2026 official music video") }
                    .getOrDefault(emptyList())
            }
            val globalTrendingDeferred = async {
                runCatching {
                    val kioskList = ServiceList.YouTube.kioskList
                    val musicKioskId = kioskList.availableKiosks.firstOrNull {
                        it.contains("music", ignoreCase = true)
                    } ?: kioskList.defaultKioskId
                    val url = kioskList.getListLinkHandlerFactoryByType(musicKioskId).fromId(musicKioskId).url
                    val info = KioskInfo.getInfo(ServiceList.YouTube, url)
                    info.relatedItems.mapNotNull { it.toTrackItem() }
                }.getOrElse {
                    runCatching { search("top global pop hits official music video") }
                        .getOrDefault(emptyList())
                }
            }

            val arabicTracks = arabicMusicDeferred.await()
            val globalTracks = globalTrendingDeferred.await()

            val combined = (arabicTracks.take(12) + globalTracks.take(12))
                .distinctBy { it.videoId }

            HomeFeedBundle(
                featuredDaily = arabicTracks.firstOrNull() ?: globalTracks.firstOrNull(),
                arabicHits = arabicTracks,
                globalTrending = globalTracks,
                latestAdditions = combined
            )
        }
    }

    suspend fun fetchYouTubeCategoryFeed(
        category: YouTubeCategory,
        forceRefresh: Boolean = false
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            categoryFeedCache[category]?.let { (items, ts) ->
                if (items.isNotEmpty() && (now - ts) < FEED_CACHE_TTL_MS) {
                    return@withContext items
                }
            }
        }

        val items = when (category) {
            YouTubeCategory.TRENDING -> {
                runCatching {
                    val kioskList = ServiceList.YouTube.kioskList
                    val kioskId = kioskList.defaultKioskId
                    val url = kioskList.getListLinkHandlerFactoryByType(kioskId).fromId(kioskId).url
                    val info = KioskInfo.getInfo(ServiceList.YouTube, url)
                    info.relatedItems.mapNotNull { it.toTrackItem() }
                }.getOrDefault(emptyList()).ifEmpty {
                    search(category.searchQuery)
                }
            }
            else -> search(category.searchQuery)
        }.distinctBy { it.videoId }

        if (items.isNotEmpty()) {
            categoryFeedCache[category] = items to now
        }
        items
    }

    suspend fun fetchRelatedForVideoId(videoId: String): List<TrackItem> = withContext(Dispatchers.IO) {
        getCachedMedia(videoId)?.relatedTracks?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        runCatching {
            extractStreams(videoId, forceRefresh = false).relatedTracks
        }.getOrDefault(emptyList())
    }

    suspend fun fetchRelatedFallback(track: TrackItem): List<TrackItem> = withContext(Dispatchers.IO) {
        val query = listOf(track.channel, track.title.take(36))
            .filter { it.isNotBlank() && it != "YouTube" }
            .joinToString(" ")
            .ifBlank { "أحدث فيديوهات عربية 2026" }
        runCatching {
            search(query).filter { it.videoId != track.videoId }.take(15)
        }.getOrDefault(emptyList())
    }

    // ==================== CHANNEL BROWSING & INFINITE PAGINATION ====================

    suspend fun resolveChannelUrl(channelUrl: String?, channelName: String?): String? =
        withContext(Dispatchers.IO) {
            if (!channelUrl.isNullOrBlank() && channelUrl.startsWith("http")) {
                return@withContext channelUrl
            }
            val name = channelName?.trim().orEmpty()
            if (name.isBlank() || name.equals("YouTube", ignoreCase = true)) return@withContext null
            ensureInitialized()
            runCatching {
                val qh = ServiceList.YouTube.searchQHFactory.fromQuery(name, listOf("channels"), "")
                val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
                info.relatedItems
                    .filterIsInstance<ChannelInfoItem>()
                    .firstOrNull { !it.url.isNullOrBlank() }
                    ?.url
            }.getOrNull()
        }

    suspend fun loadChannel(
        channelUrl: String?,
        fallbackChannelName: String = "",
        forceRefresh: Boolean = false
    ): ChannelSession = withContext(Dispatchers.IO) {
        ensureInitialized()
        val resolvedUrl = resolveChannelUrl(channelUrl, fallbackChannelName)
            ?: throw IllegalArgumentException("تعذر تحديد رابط القناة")

        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            channelCache[resolvedUrl]?.let { entry ->
                if ((now - entry.cachedAtMs) < FEED_CACHE_TTL_MS) {
                    return@withContext entry.session
                }
            }
        }

        val info = ChannelInfo.getInfo(ServiceList.YouTube, resolvedUrl)
        val avatarUrl = pickBestImage(info.avatars)
        val bannerUrl = pickBestImage(info.banners)
        val canonicalUrl = info.url.orEmpty().ifBlank { resolvedUrl }
        val profile = ChannelProfile(
            channelUrl = canonicalUrl,
            name = info.name.orEmpty().ifBlank { fallbackChannelName.ifBlank { "قناة يوتيوب" } },
            avatarUrl = avatarUrl,
            bannerUrl = bannerUrl,
            subscriberCount = info.subscriberCount,
            description = info.description.orEmpty().trim(),
            isVerified = info.isVerified
        )

        val tabs = info.tabs.orEmpty()
        val videosTab = tabs.firstOrNull { it.contentFilters.contains(ChannelTabs.VIDEOS) }
            ?: tabs.firstOrNull()

        var videos: List<TrackItem> = emptyList()
        var nextPage: Page? = null

        if (videosTab != null) {
            runCatching {
                val tabInfo = ChannelTabInfo.getInfo(ServiceList.YouTube, videosTab)
                videos = tabInfo.relatedItems.orEmpty()
                    .filterIsInstance<StreamInfoItem>()
                    .mapNotNull { item ->
                        item.toTrackItem(
                            fallbackChannelName = profile.name,
                            fallbackChannelUrl = profile.channelUrl,
                            fallbackAvatarUrl = profile.avatarUrl
                        )
                    }
                    .distinctBy { it.videoId }
                nextPage = tabInfo.nextPage
            }
        }

        // Graceful fallback to lightweight FeedInfo if videos tab was empty
        if (videos.isEmpty()) {
            videos = fetchChannelRecentUploads(profile.channelUrl, profile.name, profile.avatarUrl)
        }

        val session = ChannelSession(
            profile = profile,
            videos = videos,
            videosTab = videosTab,
            nextPage = nextPage
        )
        channelCache[canonicalUrl] = ChannelCacheEntry(session, now)
        channelCache[resolvedUrl] = ChannelCacheEntry(session, now)
        session
    }

    suspend fun loadNextChannelPage(session: ChannelSession): ChannelSession = withContext(Dispatchers.IO) {
        val tab = session.videosTab ?: return@withContext session
        val page = session.nextPage ?: return@withContext session
        if (!Page.isValid(page)) return@withContext session
        ensureInitialized()

        val more = ChannelTabInfo.getMoreItems(ServiceList.YouTube, tab, page)
        val newItems = more.items.orEmpty()
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { item ->
                item.toTrackItem(
                    fallbackChannelName = session.profile.name,
                    fallbackChannelUrl = session.profile.channelUrl,
                    fallbackAvatarUrl = session.profile.avatarUrl
                )
            }

        val combined = (session.videos + newItems).distinctBy { it.videoId }
        val updated = session.copy(
            videos = combined,
            nextPage = if (more.hasNextPage()) more.nextPage else null
        )
        channelCache[session.profile.channelUrl] = ChannelCacheEntry(updated, System.currentTimeMillis())
        updated
    }

    // ==================== SUBSCRIPTIONS UNIFIED FEED ====================

    suspend fun fetchChannelRecentUploads(
        channelUrl: String,
        channelName: String,
        avatarUrl: String,
        limit: Int = 10
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        ensureInitialized()
        networkSemaphore.withPermit {
            // Fast path: YouTube lightweight Atom/RSS feed via FeedInfo (~100ms)
            val rssItems = runCatching {
                val feedInfo = FeedInfo.getInfo(ServiceList.YouTube, channelUrl)
                feedInfo.relatedItems.orEmpty()
                    .mapNotNull { item ->
                        item.toTrackItem(
                            fallbackChannelName = channelName,
                            fallbackChannelUrl = channelUrl,
                            fallbackAvatarUrl = avatarUrl
                        )
                    }
                    .take(limit)
            }.getOrDefault(emptyList())

            if (rssItems.isNotEmpty()) return@withPermit rssItems

            // Fallback: ChannelInfo -> Videos tab (for @handles or custom URLs)
            runCatching {
                val info = ChannelInfo.getInfo(ServiceList.YouTube, channelUrl)
                val tab = info.tabs.orEmpty().firstOrNull { it.contentFilters.contains(ChannelTabs.VIDEOS) }
                    ?: info.tabs.orEmpty().firstOrNull()
                    ?: return@runCatching emptyList()
                val tabInfo = ChannelTabInfo.getInfo(ServiceList.YouTube, tab)
                tabInfo.relatedItems.orEmpty()
                    .filterIsInstance<StreamInfoItem>()
                    .mapNotNull { item ->
                        item.toTrackItem(
                            fallbackChannelName = info.name.orEmpty().ifBlank { channelName },
                            fallbackChannelUrl = info.url.orEmpty().ifBlank { channelUrl },
                            fallbackAvatarUrl = pickBestImage(info.avatars).ifBlank { avatarUrl }
                        )
                    }
                    .take(limit)
            }.getOrDefault(emptyList())
        }
    }

    suspend fun fetchSubscriptionsFeed(
        subscriptions: List<SubscriptionEntity>,
        maxChannels: Int = 15,
        perChannelLimit: Int = 8
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        if (subscriptions.isEmpty()) return@withContext emptyList()
        ensureInitialized()
        coroutineScope {
            subscriptions.take(maxChannels).map { sub ->
                async {
                    fetchChannelRecentUploads(
                        channelUrl = sub.channelUrl,
                        channelName = sub.channelName,
                        avatarUrl = sub.avatarUrl,
                        limit = perChannelLimit
                    )
                }
            }.awaitAll()
                .flatten()
                .distinctBy { it.videoId }
                .sortedByDescending { it.uploadDateMs }
        }
    }

    // ==================== SEARCH, SUGGESTIONS & STREAM EXTRACTION ====================

    suspend fun search(query: String): List<TrackItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        ensureInitialized()

        val newPipeResults = runCatching {
            val queryHandler = ServiceList.YouTube.searchQHFactory.fromQuery(
                trimmed,
                listOf("videos"),
                ""
            )
            val searchInfo = SearchInfo.getInfo(ServiceList.YouTube, queryHandler)
            searchInfo.relatedItems
                .filterIsInstance<StreamInfoItem>()
                .mapNotNull { it.toTrackItem() }
        }.getOrDefault(emptyList())

        if (newPipeResults.isNotEmpty()) {
            return@withContext newPipeResults.distinctBy { it.videoId }
        }

        runCatching { innerTubeFallback.search(trimmed) }.getOrDefault(emptyList())
    }

    suspend fun getSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        ensureInitialized()

        val npSuggestions = runCatching {
            ServiceList.YouTube.suggestionExtractor.suggestionList(trimmed)
        }.getOrDefault(emptyList())

        if (npSuggestions.isNotEmpty()) return@withContext npSuggestions.take(7)

        runCatching {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val req = Request.Builder()
                .url("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=ar&q=$encoded")
                .header("User-Agent", OkHttpNewPipeDownloader.USER_AGENT)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val arr = JSONArray(resp.body?.string() ?: "[]")
                val suggestions = arr.optJSONArray(1) ?: return@use emptyList()
                buildList {
                    for (i in 0 until minOf(suggestions.length(), 7)) {
                        val s = suggestions.optString(i)
                        if (s.isNotBlank()) add(s)
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun extractStreams(videoIdOrUrl: String, forceRefresh: Boolean = false): ExtractedMedia =
        withContext(Dispatchers.IO) {
            ensureInitialized()
            val videoId = extractVideoId(videoIdOrUrl)
                ?: throw IllegalArgumentException("رابط يوتيوب غير صالح")
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"

            if (!forceRefresh) {
                val cached = streamCache[videoId]
                if (cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < STREAM_CACHE_TTL_MS) {
                    return@withContext cached.media
                }
            }

            var primaryError: Throwable? = null
            try {
                val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
                val mapped = mapStreamInfo(videoId, info)
                if (mapped.progressiveStreams.isNotEmpty() ||
                    mapped.videoOnlyStreams.isNotEmpty() ||
                    mapped.audioStreams.isNotEmpty() ||
                    !mapped.hlsUrl.isNullOrBlank()
                ) {
                    streamCache[videoId] = CacheEntry(mapped, System.currentTimeMillis())
                    return@withContext mapped
                }
                primaryError = IllegalStateException("لم يرجع NewPipeExtractor روابط بث")
            } catch (e: Throwable) {
                primaryError = e
            }

            val fallbackResult = try {
                innerTubeFallback.extractStream(videoId)
            } catch (e: Throwable) {
                throw IllegalStateException(
                    "تعذر استخراج البث (${primaryError?.message ?: e.message})",
                    e
                )
            }

            if (fallbackResult != null) {
                streamCache[videoId] = CacheEntry(fallbackResult, System.currentTimeMillis())
                return@withContext fallbackResult
            }

            throw IllegalStateException(
                "تعذر استخراج البث من يوتيوب: ${primaryError?.message ?: "خطأ غير معروف"}"
            )
        }

    fun getCachedMedia(videoId: String): ExtractedMedia? {
        val entry = streamCache[videoId] ?: return null
        return if ((System.currentTimeMillis() - entry.cachedAtMs) < STREAM_CACHE_TTL_MS) {
            entry.media
        } else {
            null
        }
    }

    private fun mapStreamInfo(videoId: String, info: StreamInfo): ExtractedMedia {
        val progressive = info.videoStreams.orEmpty()
            .filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .mapNotNull { it.toVideoOption(isVideoOnly = false) }

        val videoOnly = info.videoOnlyStreams.orEmpty()
            .filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .mapNotNull { it.toVideoOption(isVideoOnly = true) }

        val audio = info.audioStreams.orEmpty()
            .filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .map { it.toAudioOption() }

        val thumb = pickBestThumbnail(info.thumbnails, videoId)
        val avatar = pickBestImage(info.uploaderAvatars)
        val uploaderUrl = info.uploaderUrl.orEmpty()
        val related = info.relatedItems.orEmpty()
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { it.toTrackItem() }
            .filter { it.videoId != videoId }
            .distinctBy { it.videoId }
            .take(20)

        return ExtractedMedia(
            videoId = videoId,
            title = info.name.orEmpty().ifBlank { "فيديو يوتيوب" },
            channel = info.uploaderName.orEmpty().ifBlank { "YouTube" },
            durationSec = info.duration.coerceAtLeast(0L),
            viewCount = info.viewCount.coerceAtLeast(0L),
            thumbnailUrl = thumb,
            progressiveStreams = progressive,
            videoOnlyStreams = videoOnly,
            audioStreams = audio,
            hlsUrl = info.hlsUrl?.takeIf { it.isNotBlank() },
            sourceEngine = "NewPipeExtractor",
            relatedTracks = related,
            channelAvatarUrl = avatar,
            channelUrl = uploaderUrl
        )
    }

    private fun VideoStream.toVideoOption(isVideoOnly: Boolean): VideoStreamOption? {
        val resText = getResolution().orEmpty()
        val h = if (height > 0) height else parseHeightFromResolution(resText)
        if (h <= 0) return null
        val contentLength = runCatching { itagItem?.contentLength ?: -1L }.getOrDefault(-1L)
        return VideoStreamOption(
            url = content,
            height = h,
            resolutionLabel = resText.ifBlank { "${h}p" },
            fps = fps.coerceAtLeast(24),
            bitrate = bitrate.coerceAtLeast(0),
            mimeType = format?.mimeType ?: "video/mp4",
            codec = codec.orEmpty(),
            isVideoOnly = isVideoOnly,
            contentLengthBytes = contentLength
        )
    }

    private fun AudioStream.toAudioOption(): AudioStreamOption {
        val contentLength = runCatching { itagItem?.contentLength ?: -1L }.getOrDefault(-1L)
        val br = when {
            bitrate > 0 -> bitrate
            averageBitrate > 0 -> averageBitrate * 1000
            else -> 128_000
        }
        return AudioStreamOption(
            url = content,
            bitrate = br,
            mimeType = format?.mimeType ?: "audio/mp4",
            codec = codec.orEmpty(),
            contentLengthBytes = contentLength
        )
    }

    private fun StreamInfoItem.toTrackItem(
        fallbackChannelName: String = "",
        fallbackChannelUrl: String = "",
        fallbackAvatarUrl: String = ""
    ): TrackItem? {
        val id = extractVideoId(url) ?: return null
        val avatar = pickBestImage(uploaderAvatars).ifBlank { fallbackAvatarUrl }
        val uploadEpoch = runCatching {
            uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() ?: 0L
        }.getOrDefault(0L)

        return TrackItem(
            videoId = id,
            title = name.orEmpty().ifBlank { return null },
            channel = uploaderName.orEmpty().ifBlank { fallbackChannelName.ifBlank { "YouTube" } },
            durationSec = duration.coerceAtLeast(0L),
            viewsText = FormatUtils.formatViews(viewCount),
            thumbnailUrl = pickBestThumbnail(thumbnails, id),
            channelAvatarUrl = avatar,
            channelUrl = uploaderUrl.orEmpty().ifBlank { fallbackChannelUrl },
            uploadDateMs = uploadEpoch
        )
    }

    private fun pickBestImage(images: List<Image>?): String {
        return images.orEmpty()
            .filter { it.url.isNotBlank() }
            .maxByOrNull { it.width.coerceAtLeast(it.height) }
            ?.url
            .orEmpty()
    }

    private fun pickBestThumbnail(images: List<Image>?, videoId: String): String {
        val best = pickBestImage(images)
        return best.ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
    }

    // ==================== YOUTUBE COMMENTS & REPLIES ====================

    fun getCachedComments(videoId: String): CommentsPageResult? {
        val entry = commentsCache[videoId] ?: return null
        if ((System.currentTimeMillis() - entry.cachedAtMs) >= COMMENTS_CACHE_TTL_MS) {
            commentsCache.remove(videoId)
            return null
        }
        return CommentsPageResult(
            videoId = entry.videoId,
            totalCount = entry.totalCount,
            isDisabled = entry.isDisabled,
            comments = entry.comments,
            hasNextPage = Page.isValid(entry.nextPage)
        )
    }

    suspend fun loadComments(
        videoId: String,
        forceRefresh: Boolean = false
    ): CommentsPageResult = withContext(Dispatchers.IO) {
        ensureInitialized()
        if (!forceRefresh) {
            getCachedComments(videoId)?.let { return@withContext it }
        }

        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val info = CommentsInfo.getInfo(ServiceList.YouTube, watchUrl)
        val now = System.currentTimeMillis()

        if (info.isCommentsDisabled) {
            val disabledEntry = CommentsCacheEntry(
                info = info,
                videoId = videoId,
                totalCount = 0,
                isDisabled = true,
                comments = emptyList(),
                nextPage = null,
                replyPages = emptyMap(),
                cachedAtMs = now
            )
            cacheCommentsEntry(videoId, disabledEntry)
            return@withContext CommentsPageResult(
                videoId = videoId,
                totalCount = 0,
                isDisabled = true,
                comments = emptyList(),
                hasNextPage = false
            )
        }

        val replyPages = mutableMapOf<String, Page>()
        val items = info.relatedItems.orEmpty()
            .mapIndexedNotNull { idx, raw -> raw.toVideoCommentItem(idx, replyPages) }
            .distinctBy { it.id }

        val totalCount = info.commentsCount.takeIf { it > 0 } ?: items.size
        val nextPage = if (info.hasNextPage() && Page.isValid(info.nextPage)) info.nextPage else null

        val entry = CommentsCacheEntry(
            info = info,
            videoId = videoId,
            totalCount = totalCount,
            isDisabled = false,
            comments = items,
            nextPage = nextPage,
            replyPages = replyPages,
            cachedAtMs = now
        )
        cacheCommentsEntry(videoId, entry)

        CommentsPageResult(
            videoId = videoId,
            totalCount = totalCount,
            isDisabled = false,
            comments = items,
            hasNextPage = Page.isValid(nextPage)
        )
    }

    suspend fun loadMoreComments(videoId: String): CommentsPageResult = withContext(Dispatchers.IO) {
        ensureInitialized()
        val cached = commentsCache[videoId]
            ?: return@withContext loadComments(videoId, forceRefresh = false)
        val page = cached.nextPage
        if (!Page.isValid(page)) {
            return@withContext CommentsPageResult(
                videoId = cached.videoId,
                totalCount = cached.totalCount,
                isDisabled = cached.isDisabled,
                comments = cached.comments,
                hasNextPage = false
            )
        }

        val more = CommentsInfo.getMoreItems(ServiceList.YouTube, cached.info, page)
        val updatedReplyPages = cached.replyPages.toMutableMap()
        val newItems = more.items.orEmpty()
            .mapIndexedNotNull { idx, raw ->
                raw.toVideoCommentItem(cached.comments.size + idx, updatedReplyPages)
            }

        val existingById = cached.comments.associateBy { it.id }
        val merged = (cached.comments + newItems.filter { !existingById.containsKey(it.id) })
        val nextPage = if (more.hasNextPage() && Page.isValid(more.nextPage)) more.nextPage else null

        val updated = cached.copy(
            comments = merged,
            nextPage = nextPage,
            replyPages = updatedReplyPages,
            cachedAtMs = System.currentTimeMillis()
        )
        cacheCommentsEntry(videoId, updated)

        CommentsPageResult(
            videoId = updated.videoId,
            totalCount = updated.totalCount.coerceAtLeast(merged.size),
            isDisabled = false,
            comments = merged,
            hasNextPage = Page.isValid(nextPage)
        )
    }

    suspend fun loadCommentReplies(
        videoId: String,
        commentId: String
    ): List<CommentReplyItem> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val cached = commentsCache[videoId] ?: return@withContext emptyList()
        val existing = cached.comments.firstOrNull { it.id == commentId }
        if (existing != null && existing.replies.isNotEmpty()) {
            return@withContext existing.replies
        }

        val replyPage = cached.replyPages[commentId] ?: return@withContext emptyList()
        if (!Page.isValid(replyPage)) return@withContext emptyList()

        val repliesPage = CommentsInfo.getMoreItems(ServiceList.YouTube, cached.info, replyPage)
        val mappedReplies = repliesPage.items.orEmpty()
            .mapIndexedNotNull { idx, raw -> raw.toCommentReplyItem(commentId, idx) }

        if (mappedReplies.isNotEmpty()) {
            val updatedComments = cached.comments.map { item ->
                if (item.id == commentId) {
                    item.copy(replies = mappedReplies)
                } else {
                    item
                }
            }
            cacheCommentsEntry(videoId, cached.copy(comments = updatedComments))
        }

        mappedReplies
    }

    private fun cacheCommentsEntry(videoId: String, entry: CommentsCacheEntry) {
        if (commentsCache.size >= 20 && !commentsCache.containsKey(videoId)) {
            val oldestKey = commentsCache.entries.minByOrNull { it.value.cachedAtMs }?.key
            if (oldestKey != null) commentsCache.remove(oldestKey)
        }
        commentsCache[videoId] = entry
    }

    private fun CommentsInfoItem.toVideoCommentItem(
        fallbackIndex: Int,
        replyPagesOut: MutableMap<String, Page>
    ): VideoCommentItem? {
        val desc = commentText
        val cleanedText = CommentTextCleaner.clean(
            raw = desc?.content,
            isHtml = desc?.type != Description.PLAIN_TEXT
        )
        if (cleanedText.isBlank()) return null

        val id = commentId.orEmpty().ifBlank { "comment_${fallbackIndex}_${uploaderName.hashCode()}" }
        val repliesPage = replies
        val hasRepliesPage = Page.isValid(repliesPage)
        if (hasRepliesPage && repliesPage != null) {
            replyPagesOut[id] = repliesPage
        }

        val likesText = textualLikeCount.orEmpty().trim().ifBlank {
            if (likeCount > 0) FormatUtils.formatCompactCount(likeCount) else ""
        }

        return VideoCommentItem(
            id = id,
            authorName = uploaderName.orEmpty().trim().ifBlank { "مستخدم يوتيوب" },
            authorAvatarUrl = pickBestImage(uploaderAvatars),
            authorChannelUrl = uploaderUrl.orEmpty(),
            text = cleanedText,
            relativeTime = textualUploadDate.orEmpty().trim(),
            likeCountText = likesText,
            isPinned = isPinned,
            isChannelOwner = isChannelOwner,
            isHeartedByUploader = isHeartedByUploader,
            replyCount = replyCount.coerceAtLeast(0),
            hasRepliesPage = hasRepliesPage
        )
    }

    private fun CommentsInfoItem.toCommentReplyItem(
        parentId: String,
        fallbackIndex: Int
    ): CommentReplyItem? {
        val desc = commentText
        val cleanedText = CommentTextCleaner.clean(
            raw = desc?.content,
            isHtml = desc?.type != Description.PLAIN_TEXT
        )
        if (cleanedText.isBlank()) return null

        val id = commentId.orEmpty().ifBlank { "${parentId}_reply_$fallbackIndex" }
        val likesText = textualLikeCount.orEmpty().trim().ifBlank {
            if (likeCount > 0) FormatUtils.formatCompactCount(likeCount) else ""
        }

        return CommentReplyItem(
            id = id,
            authorName = uploaderName.orEmpty().trim().ifBlank { "مستخدم يوتيوب" },
            authorAvatarUrl = pickBestImage(uploaderAvatars),
            authorChannelUrl = uploaderUrl.orEmpty(),
            text = cleanedText,
            relativeTime = textualUploadDate.orEmpty().trim(),
            likeCountText = likesText,
            isChannelOwner = isChannelOwner,
            isHeartedByUploader = isHeartedByUploader
        )
    }

    private fun parseHeightFromResolution(res: String?): Int {
        if (res.isNullOrBlank()) return 0
        return Regex("""(\d{3,4})p""").find(res)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    companion object {
        private const val STREAM_CACHE_TTL_MS = 15 * 60 * 1000L
        private const val FEED_CACHE_TTL_MS = 20 * 60 * 1000L
        private const val COMMENTS_CACHE_TTL_MS = 5 * 60 * 1000L

        private val YT_ID_PATTERNS = listOf(
            Regex("""(?:youtube\.com/watch\?(?:.*&)?v=|youtu\.be/|youtube\.com/shorts/|youtube\.com/embed/|youtube\.com/live/|music\.youtube\.com/watch\?(?:.*&)?v=)([A-Za-z0-9_-]{11})"""),
            Regex("""^([A-Za-z0-9_-]{11})$""")
        )

        fun extractVideoId(input: String?): String? {
            if (input.isNullOrBlank()) return null
            val trimmed = input.trim()
            for (pattern in YT_ID_PATTERNS) {
                val match = pattern.find(trimmed)
                if (match != null) return match.groupValues[1]
            }
            return null
        }
    }
}

object CommentTextCleaner {
    private val BR_REGEX = Regex("""(?i)<br\s*/?>""")
    private val P_BREAK_REGEX = Regex("""(?i)</p>\s*<p[^>]*>""")
    private val TAG_REGEX = Regex("""<[^>]+>""")
    private val ENTITY_REGEX = Regex("""&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos|nbsp);""")
    private val MULTI_NEWLINE_REGEX = Regex("""\n{3,}""")

    fun clean(raw: String?, isHtml: Boolean = true): String {
        if (raw.isNullOrBlank()) return ""
        if (!isHtml) return raw.trim()

        val stripped = raw
            .replace("\r\n", "\n")
            .replace(BR_REGEX, "\n")
            .replace(P_BREAK_REGEX, "\n\n")
            .replace(TAG_REGEX, "")

        val decoded = ENTITY_REGEX.replace(stripped) { match ->
            when (val token = match.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                else -> decodeNumericEntity(token) ?: match.value
            }
        }

        return decoded
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(MULTI_NEWLINE_REGEX, "\n\n")
            .trim()
    }

    private fun decodeNumericEntity(token: String): String? {
        val codePoint = when {
            token.startsWith("#x", ignoreCase = true) -> token.substring(2).toIntOrNull(16)
            token.startsWith("#") -> token.substring(1).toIntOrNull(10)
            else -> null
        } ?: return null
        if (!Character.isValidCodePoint(codePoint)) return null
        return String(Character.toChars(codePoint))
    }
}

data class HomeFeedBundle(
    val featuredDaily: TrackItem?,
    val arabicHits: List<TrackItem>,
    val globalTrending: List<TrackItem>,
    val latestAdditions: List<TrackItem>
)
