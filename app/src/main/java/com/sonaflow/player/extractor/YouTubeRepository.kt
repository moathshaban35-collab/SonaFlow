package com.sonaflow.player.extractor

import com.sonaflow.player.data.model.AudioStreamOption
import com.sonaflow.player.data.model.ExtractedMedia
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.data.model.VideoStreamOption
import com.sonaflow.player.data.model.YouTubeCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class YouTubeRepository {

    val okHttpClient: OkHttpClient = OkHttpNewPipeDownloader.defaultOkHttpClient()
    private val downloader = OkHttpNewPipeDownloader(okHttpClient)
    private val innerTubeFallback = InnerTubeFallbackExtractor(okHttpClient)

    private data class CacheEntry(
        val media: ExtractedMedia,
        val cachedAtMs: Long
    )

    private val streamCache = ConcurrentHashMap<String, CacheEntry>()
    private val categoryFeedCache = ConcurrentHashMap<YouTubeCategory, List<TrackItem>>()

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

            if (combined.isNotEmpty()) {
                categoryFeedCache[YouTubeCategory.ALL] = combined
            }
            if (arabicTracks.isNotEmpty()) {
                categoryFeedCache[YouTubeCategory.ARABIC_SONGS] = arabicTracks
            }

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
        if (!forceRefresh) {
            categoryFeedCache[category]?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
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
            categoryFeedCache[category] = items
        }
        items
    }

    suspend fun fetchRelatedFallback(track: TrackItem): List<TrackItem> = withContext(Dispatchers.IO) {
        val query = listOf(track.channel, track.title.take(36))
            .filter { it.isNotBlank() && it != "YouTube" }
            .joinToString(" ")
            .ifBlank { "أحدث أغاني عربية 2026" }
        runCatching {
            search(query).filter { it.videoId != track.videoId }.take(15)
        }.getOrDefault(emptyList())
    }

    suspend fun search(query: String): List<TrackItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext emptyList()
        ensureInitialized()

        // Primary: NewPipeExtractor Search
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

        // Fallback: Direct InnerTube search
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

        // Lightweight YouTube Suggest JSON fallback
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

            // Primary Engine: NewPipeExtractor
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

            // Fallback Engine: InnerTube ANDROID_VR -> IOS -> TV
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
        val avatar = info.uploaderAvatars.orEmpty()
            .filter { it.url.isNotBlank() }
            .maxByOrNull { it.width.coerceAtLeast(it.height) }
            ?.url
            .orEmpty()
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
            channelAvatarUrl = avatar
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

    private fun StreamInfoItem.toTrackItem(): TrackItem? {
        val id = extractVideoId(url) ?: return null
        val avatar = uploaderAvatars.orEmpty()
            .filter { it.url.isNotBlank() }
            .maxByOrNull { it.width.coerceAtLeast(it.height) }
            ?.url
            .orEmpty()
        return TrackItem(
            videoId = id,
            title = name.orEmpty().ifBlank { return null },
            channel = uploaderName.orEmpty().ifBlank { "YouTube" },
            durationSec = duration.coerceAtLeast(0L),
            viewsText = FormatUtils.formatViews(viewCount),
            thumbnailUrl = pickBestThumbnail(thumbnails, id),
            channelAvatarUrl = avatar
        )
    }

    private fun pickBestThumbnail(images: List<Image>?, videoId: String): String {
        val best = images.orEmpty()
            .filter { it.url.isNotBlank() }
            .maxByOrNull { it.width.coerceAtLeast(it.height) }
            ?.url
        return best ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
    }

    private fun parseHeightFromResolution(res: String?): Int {
        if (res.isNullOrBlank()) return 0
        return Regex("""(\d{3,4})p""").find(res)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    companion object {
        private const val STREAM_CACHE_TTL_MS = 15 * 60 * 1000L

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

data class HomeFeedBundle(
    val featuredDaily: TrackItem?,
    val arabicHits: List<TrackItem>,
    val globalTrending: List<TrackItem>,
    val latestAdditions: List<TrackItem>
)
