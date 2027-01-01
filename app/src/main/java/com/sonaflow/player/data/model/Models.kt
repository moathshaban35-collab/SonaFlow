package com.sonaflow.player.data.model

import java.util.Locale

enum class UiMode(
    val prefValue: String,
    val arabicLabel: String,
    val shortLabel: String
) {
    SPOTIFY("SPOTIFY", "واجهة سبوتيفاي", "سبوتيفاي"),
    YOUTUBE("YOUTUBE", "واجهة يوتيوب", "يوتيوب");

    companion object {
        fun fromPref(value: String?): UiMode =
            entries.firstOrNull { it.prefValue == value } ?: SPOTIFY
    }
}

enum class YouTubeCategory(
    val cacheKey: String,
    val arabicLabel: String,
    val searchQuery: String
) {
    ALL("cat_all", "الكل", "أحدث فيديوهات عربية وعالمية متنوعة 2026"),
    GAMING("cat_gaming", "جيمنج وألعاب", "جيمنج ألعاب فيديو تختيم مراجعة ألعاب عربي 2026"),
    ANIME("cat_anime", "أنمي وأنيميشن", "انمي ملخصات انمي ومراجعات انميشن عربي 2026"),
    TECH("cat_tech", "تقنية وبرمجة", "تقنية مراجعات هواتف ذكاء اصطناعي وبرمجة عربي 2026"),
    MOVIES("cat_movies", "أفلام ومسلسلات", "ملخص أفلام ومراجعة مسلسلات سينما عربي 2026"),
    MUSIC("cat_music", "موسيقى", "أحدث أغاني عربية وعالمية 2026 official music video"),
    PODCAST("cat_podcast", "بودكاست", "بودكاست عربي مميز حوار ثقافي 2026"),
    SPORTS("cat_sports", "رياضة", "ملخص مباريات كرة قدم أهداف وتحليل رياضي 2026"),
    COMEDY("cat_comedy", "كوميديا", "كوميديا مقاطع مضحكة ستاند اب كوميدي عربي"),
    SCIENCE("cat_science", "علوم ووثائقيات", "وثائقي علمي فضاء تاريخ وعلوم بالعربي"),
    TRENDING("cat_trending", "ترند", "ترند يوتيوب اليوم مصر والعالم العربي"),
    LIVE("cat_live", "مباشر", "بث مباشر عربي أخبار ألعاب موسيقى live")
}

enum class SeekStepOption(
    val seconds: Int,
    val arabicLabel: String
) {
    SEC_5(5, "5 ثواني"),
    SEC_10(10, "10 ثواني"),
    SEC_15(15, "15 ثانية");

    val millis: Long get() = seconds * 1000L

    companion object {
        fun fromSeconds(seconds: Int): SeekStepOption =
            entries.firstOrNull { it.seconds == seconds } ?: SEC_10
    }
}

/**
 * 3-state Loop / Repeat mode mapped 1:1 to Media3 Player.REPEAT_MODE_*:
 * 0 = REPEAT_MODE_OFF, 1 = REPEAT_MODE_ONE, 2 = REPEAT_MODE_ALL.
 */
enum class LoopMode(
    val playerRepeatMode: Int,
    val arabicLabel: String,
    val shortLabel: String
) {
    OFF(0, "إيقاف التكرار", "تكرار"),
    ONE(1, "تكرار هذا المقطع", "تكرار 1"),
    ALL(2, "تكرار القائمة", "تكرار الكل");

    fun next(): LoopMode = when (this) {
        OFF -> ONE
        ONE -> ALL
        ALL -> OFF
    }

    companion object {
        fun fromPlayerRepeatMode(mode: Int): LoopMode =
            entries.firstOrNull { it.playerRepeatMode == mode } ?: OFF
    }
}

enum class BackgroundMode(val prefValue: String, val arabicLabel: String) {
    PIP("PIP", "نافذة عائمة (PiP)"),
    AUDIO("AUDIO", "صوت في الخلفية");

    companion object {
        fun fromPref(value: String?): BackgroundMode =
            entries.firstOrNull { it.prefValue == value } ?: AUDIO
    }
}

enum class QualityOption(
    val prefValue: String,
    val arabicLabel: String,
    val shortLabel: String,
    val targetHeight: Int
) {
    AUTO("AUTO", "تلقائي (Auto)", "تلقائي", 720),
    P1080("1080p", "1080p Full HD", "1080p", 1080),
    P720("720p", "720p HD", "720p", 720),
    P480("480p", "480p SD", "480p", 480),
    P360("360p", "360p", "360p", 360),
    P240("240p", "240p", "240p", 240),
    P144("144p", "144p", "144p", 144),
    AUDIO_ONLY("AUDIO_ONLY", "صوت فقط (Audio Only)", "صوت فقط", 0);

    companion object {
        fun fromPref(value: String?): QualityOption =
            entries.firstOrNull { it.prefValue == value } ?: AUTO

        val selectorOrder: List<QualityOption> = listOf(
            AUTO, P1080, P720, P480, P360, P240, P144, AUDIO_ONLY
        )

        val defaultSettingOrder: List<QualityOption> = listOf(
            AUTO, P1080, P720, P480, P360, AUDIO_ONLY
        )
    }
}

enum class DownloadMediaType(val value: String, val arabicBadge: String) {
    VIDEO("VIDEO", "فيديو MP4"),
    AUDIO("AUDIO", "صوت M4A");

    companion object {
        fun fromValue(v: String?): DownloadMediaType =
            entries.firstOrNull { it.value == v } ?: VIDEO
    }
}

data class TrackItem(
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val viewsText: String = "",
    val thumbnailUrl: String,
    val localFilePath: String? = null,
    val localMediaType: DownloadMediaType? = null,
    val qualityBadge: String? = null,
    val channelAvatarUrl: String = "",
    val channelUrl: String = "",
    val uploadDateMs: Long = 0L,
    val directStreamUrl: String? = null
) {
    val isOffline: Boolean get() = !localFilePath.isNullOrBlank()
    val isDirectWebMedia: Boolean get() = !directStreamUrl.isNullOrBlank()
    val youtubeUrl: String get() = "https://www.youtube.com/watch?v=$videoId"
}

data class ChannelProfile(
    val channelUrl: String,
    val name: String,
    val avatarUrl: String,
    val bannerUrl: String,
    val subscriberCount: Long,
    val description: String,
    val isVerified: Boolean = false
)

data class CommentReplyItem(
    val id: String,
    val authorName: String,
    val authorAvatarUrl: String,
    val authorChannelUrl: String,
    val text: String,
    val relativeTime: String,
    val likeCountText: String,
    val isChannelOwner: Boolean = false,
    val isHeartedByUploader: Boolean = false
)

data class VideoCommentItem(
    val id: String,
    val authorName: String,
    val authorAvatarUrl: String,
    val authorChannelUrl: String,
    val text: String,
    val relativeTime: String,
    val likeCountText: String,
    val isPinned: Boolean = false,
    val isChannelOwner: Boolean = false,
    val isHeartedByUploader: Boolean = false,
    val replyCount: Int = 0,
    val hasRepliesPage: Boolean = false,
    val replies: List<CommentReplyItem> = emptyList(),
    val repliesExpanded: Boolean = false,
    val isLoadingReplies: Boolean = false
)

data class CommentsPageResult(
    val videoId: String,
    val totalCount: Int,
    val isDisabled: Boolean,
    val comments: List<VideoCommentItem>,
    val hasNextPage: Boolean
)

data class VideoStreamOption(
    val url: String,
    val height: Int,
    val resolutionLabel: String,
    val fps: Int = 30,
    val bitrate: Int = 0,
    val mimeType: String = "video/mp4",
    val codec: String = "",
    val isVideoOnly: Boolean = true,
    val contentLengthBytes: Long = -1L
) {
    val isMp4: Boolean
        get() = mimeType.contains("mp4", ignoreCase = true) ||
            codec.startsWith("avc", ignoreCase = true)

    val isH264: Boolean
        get() = codec.startsWith("avc1", ignoreCase = true) ||
            codec.startsWith("avc", ignoreCase = true)

    val isWebm: Boolean
        get() = mimeType.contains("webm", ignoreCase = true)
}

data class AudioStreamOption(
    val url: String,
    val bitrate: Int = 0,
    val mimeType: String = "audio/mp4",
    val codec: String = "",
    val contentLengthBytes: Long = -1L
) {
    val isM4a: Boolean
        get() = mimeType.contains("mp4", ignoreCase = true) ||
            mimeType.contains("m4a", ignoreCase = true) ||
            codec.startsWith("mp4a", ignoreCase = true)

    val isWebmOpus: Boolean
        get() = mimeType.contains("webm", ignoreCase = true) ||
            codec.contains("opus", ignoreCase = true)
}

enum class PlaybackSourceMode {
    MERGED_ADAPTIVE,
    PROGRESSIVE,
    AUDIO_ONLY,
    HLS,
    LOCAL_FILE
}

data class ResolvedPlaybackStream(
    val mode: PlaybackSourceMode,
    val videoUrl: String? = null,
    val audioUrl: String? = null,
    val localFilePath: String? = null,
    val effectiveQuality: QualityOption,
    val displayResolution: String
)

data class DownloadStreamPlan(
    val mediaType: DownloadMediaType,
    val qualityLabel: String,
    val videoStream: VideoStreamOption? = null,
    val audioStream: AudioStreamOption? = null,
    val requiresMuxing: Boolean = false,
    val outputExtension: String = "mp4"
)

data class ExtractedMedia(
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val viewCount: Long,
    val thumbnailUrl: String,
    val progressiveStreams: List<VideoStreamOption>,
    val videoOnlyStreams: List<VideoStreamOption>,
    val audioStreams: List<AudioStreamOption>,
    val hlsUrl: String? = null,
    val sourceEngine: String = "NewPipeExtractor",
    val relatedTracks: List<TrackItem> = emptyList(),
    val channelAvatarUrl: String = "",
    val channelUrl: String = ""
) {
    fun bestAudio(preferM4a: Boolean = true): AudioStreamOption? {
        if (audioStreams.isEmpty()) return null
        return if (preferM4a) {
            audioStreams.filter { it.isM4a }.maxByOrNull { it.bitrate }
                ?: audioStreams.maxByOrNull { it.bitrate }
        } else {
            audioStreams.maxByOrNull { it.bitrate }
        }
    }

    fun availableHeights(): Set<Int> {
        val heights = mutableSetOf<Int>()
        progressiveStreams.forEach { if (it.height > 0) heights.add(normalizeHeight(it.height)) }
        videoOnlyStreams.forEach { if (it.height > 0) heights.add(normalizeHeight(it.height)) }
        return heights
    }

    fun selectStreamsForPlayback(requested: QualityOption): ResolvedPlaybackStream {
        val bestAudio = bestAudio(preferM4a = true)

        if (requested == QualityOption.AUDIO_ONLY) {
            if (bestAudio != null) {
                return ResolvedPlaybackStream(
                    mode = PlaybackSourceMode.AUDIO_ONLY,
                    audioUrl = bestAudio.url,
                    effectiveQuality = QualityOption.AUDIO_ONLY,
                    displayResolution = QualityOption.AUDIO_ONLY.shortLabel
                )
            }
            val fallbackProg = progressiveStreams.minByOrNull { it.height }
            if (fallbackProg != null) {
                return ResolvedPlaybackStream(
                    mode = PlaybackSourceMode.PROGRESSIVE,
                    videoUrl = fallbackProg.url,
                    effectiveQuality = QualityOption.AUDIO_ONLY,
                    displayResolution = QualityOption.AUDIO_ONLY.shortLabel
                )
            }
        }

        val targetHeight = when (requested) {
            QualityOption.AUTO -> 720
            else -> requested.targetHeight
        }

        // Gather adaptive video-only streams (if we have an audio stream to pair via MergingMediaSource)
        val bestAdaptive = if (bestAudio != null && videoOnlyStreams.isNotEmpty()) {
            pickVideoForTarget(videoOnlyStreams, targetHeight)
        } else {
            null
        }

        // Check if a progressive stream matches the requested height closely (e.g. 360p)
        val bestProgressive = if (progressiveStreams.isNotEmpty()) {
            pickVideoForTarget(progressiveStreams, targetHeight)
        } else {
            null
        }

        // Prefer MergingMediaSource (adaptive video + best audio) whenever adaptive meets target better
        // or gives sharper quality (>= 480p or higher bitrate).
        if (bestAdaptive != null && bestAudio != null) {
            val progMatchesExactly = bestProgressive != null &&
                normalizeHeight(bestProgressive.height) == targetHeight &&
                targetHeight <= 360

            if (!progMatchesExactly) {
                val h = normalizeHeight(bestAdaptive.height)
                return ResolvedPlaybackStream(
                    mode = PlaybackSourceMode.MERGED_ADAPTIVE,
                    videoUrl = bestAdaptive.url,
                    audioUrl = bestAudio.url,
                    effectiveQuality = heightToQualityOption(h, requested),
                    displayResolution = "${h}p"
                )
            }
        }

        if (bestProgressive != null) {
            val h = normalizeHeight(bestProgressive.height)
            return ResolvedPlaybackStream(
                mode = PlaybackSourceMode.PROGRESSIVE,
                videoUrl = bestProgressive.url,
                effectiveQuality = heightToQualityOption(h, requested),
                displayResolution = "${h}p"
            )
        }

        if (!hlsUrl.isNullOrBlank()) {
            return ResolvedPlaybackStream(
                mode = PlaybackSourceMode.HLS,
                videoUrl = hlsUrl,
                effectiveQuality = requested,
                displayResolution = requested.shortLabel
            )
        }

        if (bestAudio != null) {
            return ResolvedPlaybackStream(
                mode = PlaybackSourceMode.AUDIO_ONLY,
                audioUrl = bestAudio.url,
                effectiveQuality = QualityOption.AUDIO_ONLY,
                displayResolution = QualityOption.AUDIO_ONLY.shortLabel
            )
        }

        throw IllegalStateException("لم يتم العثور على روابط بث صالحة لهذا الفيديو")
    }

    fun selectStreamsForDownload(
        mediaType: DownloadMediaType,
        targetHeight: Int = 720
    ): DownloadStreamPlan {
        if (mediaType == DownloadMediaType.AUDIO) {
            val m4a = audioStreams.filter { it.isM4a }.maxByOrNull { it.bitrate }
            if (m4a != null) {
                return DownloadStreamPlan(
                    mediaType = DownloadMediaType.AUDIO,
                    qualityLabel = "${(m4a.bitrate / 1000).coerceAtLeast(128)}kbps M4A",
                    audioStream = m4a,
                    requiresMuxing = false,
                    outputExtension = "m4a"
                )
            }
            val anyAudio = audioStreams.maxByOrNull { it.bitrate }
                ?: throw IllegalStateException("لا يوجد بث صوتي متاح للتحميل")
            val ext = if (anyAudio.isWebmOpus) "webm" else "m4a"
            return DownloadStreamPlan(
                mediaType = DownloadMediaType.AUDIO,
                qualityLabel = "${(anyAudio.bitrate / 1000).coerceAtLeast(96)}kbps Audio",
                audioStream = anyAudio,
                requiresMuxing = false,
                outputExtension = ext
            )
        }

        // VIDEO download: prioritize H.264 MP4 + M4A AAC for lossless MediaMuxer MP4 muxing!
        val m4aAudio = audioStreams.filter { it.isM4a }.maxByOrNull { it.bitrate }
        val h264VideoOnly = videoOnlyStreams.filter { it.isMp4 && (it.isH264 || !it.codec.startsWith("av01", true)) }
        val mp4Progressive = progressiveStreams.filter { it.isMp4 }

        // If 360p is requested and progressive MP4 360p exists, direct download without muxing is fastest
        if (targetHeight <= 360) {
            val direct360 = mp4Progressive
                .filter { normalizeHeight(it.height) <= 480 }
                .minByOrNull { kotlin.math.abs(normalizeHeight(it.height) - targetHeight) }
            if (direct360 != null) {
                return DownloadStreamPlan(
                    mediaType = DownloadMediaType.VIDEO,
                    qualityLabel = "${normalizeHeight(direct360.height)}p MP4",
                    videoStream = direct360,
                    requiresMuxing = false,
                    outputExtension = "mp4"
                )
            }
        }

        // For HD (720p / 1080p) or adaptive MP4: pair MP4 H.264 video-only + M4A AAC audio for MediaMuxer
        if (m4aAudio != null && h264VideoOnly.isNotEmpty()) {
            val chosenVideo = pickVideoForTarget(h264VideoOnly, targetHeight, preferH264 = true)
            if (chosenVideo != null) {
                val h = normalizeHeight(chosenVideo.height)
                return DownloadStreamPlan(
                    mediaType = DownloadMediaType.VIDEO,
                    qualityLabel = "${h}p MP4",
                    videoStream = chosenVideo,
                    audioStream = m4aAudio,
                    requiresMuxing = true,
                    outputExtension = "mp4"
                )
            }
        }

        // Fallback: WebM (VP9 video + Opus audio) muxed via MediaMuxer MUXER_OUTPUT_WEBM
        val opusAudio = audioStreams.filter { it.isWebmOpus }.maxByOrNull { it.bitrate }
        val webmVideoOnly = videoOnlyStreams.filter { it.isWebm }
        if (opusAudio != null && webmVideoOnly.isNotEmpty()) {
            val chosenVideo = pickVideoForTarget(webmVideoOnly, targetHeight, preferH264 = false)
            if (chosenVideo != null) {
                val h = normalizeHeight(chosenVideo.height)
                return DownloadStreamPlan(
                    mediaType = DownloadMediaType.VIDEO,
                    qualityLabel = "${h}p",
                    videoStream = chosenVideo,
                    audioStream = opusAudio,
                    requiresMuxing = true,
                    outputExtension = "webm"
                )
            }
        }

        // Final fallback: best available progressive stream
        val prog = pickVideoForTarget(progressiveStreams, targetHeight)
            ?: throw IllegalStateException("لا يوجد بث فيديو متاح للتحميل")
        return DownloadStreamPlan(
            mediaType = DownloadMediaType.VIDEO,
            qualityLabel = "${normalizeHeight(prog.height)}p MP4",
            videoStream = prog,
            requiresMuxing = false,
            outputExtension = if (prog.isWebm) "webm" else "mp4"
        )
    }

    private fun pickVideoForTarget(
        streams: List<VideoStreamOption>,
        targetHeight: Int,
        preferH264: Boolean = true
    ): VideoStreamOption? {
        if (streams.isEmpty()) return null
        val scored = streams.sortedWith(
            compareBy<VideoStreamOption>(
                // 1. Closest resolution <= target preferred, otherwise closest overall
                {
                    val h = normalizeHeight(it.height)
                    val diff = kotlin.math.abs(h - targetHeight)
                    if (h <= targetHeight) diff else diff + 500
                },
                // 2. Prefer H.264 / MP4 for hardware decode & MediaMuxer compatibility
                {
                    if (preferH264) {
                        when {
                            it.isH264 && it.isMp4 -> 0
                            it.isMp4 -> 1
                            else -> 2
                        }
                    } else 0
                },
                // 3. Higher bitrate & fps
                { -it.fps },
                { -it.bitrate }
            )
        )
        return scored.firstOrNull()
    }

    private fun heightToQualityOption(height: Int, requested: QualityOption): QualityOption {
        if (requested == QualityOption.AUTO) return QualityOption.AUTO
        return when {
            height >= 1000 -> QualityOption.P1080
            height >= 680 -> QualityOption.P720
            height >= 440 -> QualityOption.P480
            height >= 320 -> QualityOption.P360
            height >= 200 -> QualityOption.P240
            else -> QualityOption.P144
        }
    }

    companion object {
        fun normalizeHeight(rawHeight: Int): Int = when {
            rawHeight >= 1000 -> 1080
            rawHeight >= 680 -> 720
            rawHeight >= 440 -> 480
            rawHeight >= 320 -> 360
            rawHeight >= 200 -> 240
            rawHeight > 0 -> 144
            else -> 360
        }
    }
}

object FormatUtils {
    fun formatDuration(seconds: Long): String {
        if (seconds <= 0L) return "0:00"
        val hrs = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hrs > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun formatDurationMs(ms: Long): String {
        if (ms <= 0L) return "0:00"
        return formatDuration(ms / 1000L)
    }

    fun formatViews(count: Long): String {
        if (count <= 0L) return ""
        return when {
            count >= 1_000_000_000L -> String.format(Locale.US, "%.1f مليار مشاهدة", count / 1_000_000_000.0)
            count >= 1_000_000L -> String.format(Locale.US, "%.1f مليون مشاهدة", count / 1_000_000.0)
            count >= 1_000L -> String.format(Locale.US, "%.1f ألف مشاهدة", count / 1_000.0)
            else -> "$count مشاهدة"
        }
    }

    fun formatSubscribers(count: Long): String {
        if (count <= 0L) return ""
        return when {
            count >= 1_000_000L -> String.format(Locale.US, "%.2f مليون مشترك", count / 1_000_000.0)
            count >= 1_000L -> String.format(Locale.US, "%.1f ألف مشترك", count / 1_000.0)
            else -> "$count مشترك"
        }
    }

    fun formatCompactCount(count: Int): String {
        if (count <= 0) return ""
        return when {
            count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
            count >= 1_000 -> String.format(Locale.US, "%.1fK", count / 1_000.0)
            else -> count.toString()
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            else -> String.format(Locale.US, "%.0f KB", kb)
        }
    }
}

object SeekBarMath {
    const val SEEK_BAR_MAX = 1000
    private const val TIME_UNSET = Long.MIN_VALUE + 1

    fun isValidDuration(durationMs: Long): Boolean =
        durationMs > 0L && durationMs != TIME_UNSET

    fun computeProgress(
        positionMs: Long,
        durationMs: Long,
        max: Int = SEEK_BAR_MAX
    ): Int {
        if (!isValidDuration(durationMs) || max <= 0) return 0
        val clampedPos = positionMs.coerceIn(0L, durationMs)
        return ((clampedPos * max.toLong()) / durationMs).toInt().coerceIn(0, max)
    }

    fun computeTargetPositionMs(
        progress: Int,
        durationMs: Long,
        max: Int = SEEK_BAR_MAX
    ): Long {
        if (!isValidDuration(durationMs) || max <= 0) return 0L
        val clampedProgress = progress.coerceIn(0, max)
        return ((durationMs * clampedProgress.toLong()) / max.toLong()).coerceIn(0L, durationMs)
    }

    fun computeSeekDeltaTarget(
        currentPositionMs: Long,
        durationMs: Long,
        deltaMs: Long
    ): Long {
        val rawTarget = currentPositionMs + deltaMs
        return if (isValidDuration(durationMs)) {
            rawTarget.coerceIn(0L, durationMs)
        } else {
            rawTarget.coerceAtLeast(0L)
        }
    }
}
