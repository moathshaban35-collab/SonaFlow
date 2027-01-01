package com.sonaflow.player

import com.sonaflow.player.data.db.FavoriteEntity
import com.sonaflow.player.data.db.HistoryEntity
import com.sonaflow.player.data.db.SearchSignalEntity
import com.sonaflow.player.data.db.SubscriptionEntity
import com.sonaflow.player.data.model.AudioStreamOption
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.ExtractedMedia
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.LoopMode
import com.sonaflow.player.data.model.PlaybackSourceMode
import com.sonaflow.player.data.model.QualityOption
import com.sonaflow.player.data.model.SeekBarMath
import com.sonaflow.player.data.model.SeekStepOption
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.data.model.UiMode
import com.sonaflow.player.data.model.VideoStreamOption
import com.sonaflow.player.data.model.YouTubeCategory
import com.sonaflow.player.extractor.CommentTextCleaner
import com.sonaflow.player.extractor.YouTubeRepository
import com.sonaflow.player.recommendation.RecommendationScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSelectionAndUrlTest {

    private fun sampleExtractedMedia(): ExtractedMedia = ExtractedMedia(
        videoId = "dQw4w9WgXcQ",
        title = "Sample Arabic Track",
        channel = "SonaFlow Channel",
        durationSec = 215,
        viewCount = 1_500_000,
        thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
        progressiveStreams = listOf(
            VideoStreamOption("https://cdn.test/prog360.mp4", 360, "360p", 30, 500_000, "video/mp4", "avc1.42001E", isVideoOnly = false)
        ),
        videoOnlyStreams = listOf(
            VideoStreamOption("https://cdn.test/v144.mp4", 144, "144p", 30, 120_000, "video/mp4", "avc1.4d400c", isVideoOnly = true),
            VideoStreamOption("https://cdn.test/v240.mp4", 240, "240p", 30, 240_000, "video/mp4", "avc1.4d4015", isVideoOnly = true),
            VideoStreamOption("https://cdn.test/v480.mp4", 480, "480p", 30, 800_000, "video/mp4", "avc1.4d401e", isVideoOnly = true),
            VideoStreamOption("https://cdn.test/v720.mp4", 720, "720p", 30, 1_800_000, "video/mp4", "avc1.4d401f", isVideoOnly = true),
            VideoStreamOption("https://cdn.test/v1080.mp4", 1080, "1080p", 60, 4_000_000, "video/mp4", "avc1.64002a", isVideoOnly = true)
        ),
        audioStreams = listOf(
            AudioStreamOption("https://cdn.test/a128.m4a", 128_000, "audio/mp4", "mp4a.40.2"),
            AudioStreamOption("https://cdn.test/a160.webm", 160_000, "audio/webm", "opus")
        )
    )

    @Test
    fun extractVideoId_parsesAllYoutubeFormats() {
        assertEquals("dQw4w9WgXcQ", YouTubeRepository.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeRepository.extractVideoId("https://youtu.be/dQw4w9WgXcQ?t=42"))
        assertEquals("dQw4w9WgXcQ", YouTubeRepository.extractVideoId("https://youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeRepository.extractVideoId("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD"))
        assertEquals("dQw4w9WgXcQ", YouTubeRepository.extractVideoId("dQw4w9WgXcQ"))
        assertNull(YouTubeRepository.extractVideoId("not a youtube link"))
    }

    @Test
    fun playbackSelection_pairsAdaptiveHdWithBestM4aAudio() {
        val media = sampleExtractedMedia()

        val hd1080 = media.selectStreamsForPlayback(QualityOption.P1080)
        assertEquals(PlaybackSourceMode.MERGED_ADAPTIVE, hd1080.mode)
        assertEquals("https://cdn.test/v1080.mp4", hd1080.videoUrl)
        assertEquals("https://cdn.test/a128.m4a", hd1080.audioUrl)
        assertEquals("1080p", hd1080.displayResolution)

        val hd720 = media.selectStreamsForPlayback(QualityOption.P720)
        assertEquals(PlaybackSourceMode.MERGED_ADAPTIVE, hd720.mode)
        assertEquals("https://cdn.test/v720.mp4", hd720.videoUrl)

        val audioOnly = media.selectStreamsForPlayback(QualityOption.AUDIO_ONLY)
        assertEquals(PlaybackSourceMode.AUDIO_ONLY, audioOnly.mode)
        assertEquals("https://cdn.test/a128.m4a", audioOnly.audioUrl)
    }

    @Test
    fun downloadSelection_usesMuxerForAdaptiveHdAndDirectForAudioOr360p() {
        val media = sampleExtractedMedia()

        val plan1080 = media.selectStreamsForDownload(DownloadMediaType.VIDEO, 1080)
        assertTrue(plan1080.requiresMuxing)
        assertEquals("mp4", plan1080.outputExtension)
        assertEquals("https://cdn.test/v1080.mp4", plan1080.videoStream?.url)
        assertEquals("https://cdn.test/a128.m4a", plan1080.audioStream?.url)

        val plan360 = media.selectStreamsForDownload(DownloadMediaType.VIDEO, 360)
        assertFalse(plan360.requiresMuxing)
        assertEquals("https://cdn.test/prog360.mp4", plan360.videoStream?.url)

        val planAudio = media.selectStreamsForDownload(DownloadMediaType.AUDIO, 0)
        assertFalse(planAudio.requiresMuxing)
        assertEquals("m4a", planAudio.outputExtension)
        assertEquals("https://cdn.test/a128.m4a", planAudio.audioStream?.url)
    }

    @Test
    fun seekBarMath_computesAccurateRatioAndGuardsUnsetDuration() {
        val progress = SeekBarMath.computeProgress(36_000L, 309_000L, SeekBarMath.SEEK_BAR_MAX)
        assertEquals(116, progress)
        assertEquals(0, SeekBarMath.computeProgress(36_000L, Long.MIN_VALUE + 1))
        assertEquals(0, SeekBarMath.computeProgress(36_000L, 0L))
        assertEquals(0, SeekBarMath.computeProgress(36_000L, -500L))
        assertEquals(150_000L, SeekBarMath.computeTargetPositionMs(500, 300_000L, 1000))
        assertEquals(0L, SeekBarMath.computeTargetPositionMs(500, Long.MIN_VALUE + 1, 1000))
    }

    @Test
    fun uiMode_parsesPreferencesCorrectly() {
        assertEquals(UiMode.SPOTIFY, UiMode.fromPref(null))
        assertEquals(UiMode.SPOTIFY, UiMode.fromPref("SPOTIFY"))
        assertEquals(UiMode.YOUTUBE, UiMode.fromPref("YOUTUBE"))
    }

    @Test
    fun doubleTapSeek_clampsForwardAndBackwardAndParsesStepOptions() {
        assertEquals(SeekStepOption.SEC_5, SeekStepOption.fromSeconds(5))
        assertEquals(SeekStepOption.SEC_10, SeekStepOption.fromSeconds(10))
        assertEquals(SeekStepOption.SEC_15, SeekStepOption.fromSeconds(15))
        assertEquals(SeekStepOption.SEC_10, SeekStepOption.fromSeconds(99))
        assertEquals(46_000L, SeekBarMath.computeSeekDeltaTarget(36_000L, 309_000L, 10_000L))
        assertEquals(309_000L, SeekBarMath.computeSeekDeltaTarget(305_000L, 309_000L, 10_000L))
        assertEquals(26_000L, SeekBarMath.computeSeekDeltaTarget(36_000L, 309_000L, -10_000L))
        assertEquals(0L, SeekBarMath.computeSeekDeltaTarget(4_000L, 309_000L, -15_000L))
        assertEquals(0L, SeekBarMath.computeSeekDeltaTarget(3_000L, Long.MIN_VALUE + 1, -10_000L))
        assertEquals(25_000L, SeekBarMath.computeSeekDeltaTarget(10_000L, Long.MIN_VALUE + 1, 15_000L))
    }

    @Test
    fun recommendationScorer_buildsProfileRanksAndDiversifies() {
        val now = 1_767_000_000_000L
        val history = listOf(
            HistoryEntity(
                videoId = "watched_001",
                title = "شرح برمجة كوتلن اندرويد متقدم",
                channel = "TechArabic",
                durationSec = 600,
                viewsText = "50K",
                thumbnailUrl = "",
                lastPlayedAt = now - 10_000L,
                channelUrl = "https://www.youtube.com/channel/UCtech",
                watchedSeconds = 540,
                completionRatio = 0.9f,
                watchCount = 2
            )
        )
        val favorites = listOf(
            FavoriteEntity(
                videoId = "fav_0000001",
                title = "مراجعة انمي هجوم العمالقة النهاية",
                channel = "AnimeZone",
                durationSec = 420,
                viewsText = "120K",
                thumbnailUrl = "",
                addedAt = now - 20_000L,
                channelUrl = "https://www.youtube.com/channel/UCanime"
            )
        )
        val subs = listOf(
            SubscriptionEntity(
                channelUrl = "https://www.youtube.com/channel/UCtech",
                channelName = "TechArabic",
                subscribedAt = now - 50_000L
            )
        )
        val searches = listOf(
            SearchSignalEntity(
                queryNormalized = "كوتلن اندرويد",
                displayQuery = "كوتلن اندرويد",
                searchCount = 3,
                lastSearchedAt = now - 5_000L
            )
        )

        val profile = RecommendationScorer.buildInterestProfile(history, favorites, subs, searches, now)
        assertTrue(profile.hasSignals)
        assertTrue(profile.topKeywords.contains("كوتلن"))
        assertTrue(profile.subscribedChannelUrls.contains("https://www.youtube.com/channel/UCtech"))

        val candidates = listOf(
            TrackItem("watched_001", "شرح برمجة كوتلن اندرويد متقدم", "TechArabic", 600, "", "", channelUrl = "https://www.youtube.com/channel/UCtech"),
            TrackItem("cand_tech_1", "دورة كوتلن اندرويد للمحترفين", "TechArabic", 500, "", "", channelUrl = "https://www.youtube.com/channel/UCtech"),
            TrackItem("cand_tech_2", "تطوير تطبيقات اندرويد كوتلن", "TechArabic", 510, "", "", channelUrl = "https://www.youtube.com/channel/UCtech"),
            TrackItem("cand_tech_3", "أفضل أدوات كوتلن الجديدة", "TechArabic", 520, "", "", channelUrl = "https://www.youtube.com/channel/UCtech"),
            TrackItem("cand_anime1", "ملخص انمي هجوم العمالقة", "AnimeZone", 400, "", "", channelUrl = "https://www.youtube.com/channel/UCanime"),
            TrackItem("cand_other1", "وصفة طبخ سريعة", "CookShow", 300, "", "")
        )

        val ranked = RecommendationScorer.rankAndDiversify(candidates, profile)
        // Already watched video excluded
        assertFalse(ranked.any { it.videoId == "watched_001" })
        // Subscribed + keyword-matched tech video ranks first
        assertEquals("TechArabic", ranked.first().channel)
        // Diversity check: no 3 consecutive videos from TechArabic
        val firstThreeChannels = ranked.take(3).map { it.channel }
        assertFalse(firstThreeChannels.all { it == "TechArabic" })
    }

    @Test
    fun topicsAndSubscriberFormatting_coverAll12DiverseCategories() {
        val labels = YouTubeCategory.entries.map { it.arabicLabel }
        assertEquals(12, labels.size)
        assertTrue(labels.containsAll(listOf(
            "الكل", "جيمنج وألعاب", "أنمي وأنيميشن", "تقنية وبرمجة",
            "أفلام ومسلسلات", "موسيقى", "بودكاست", "رياضة",
            "كوميديا", "علوم ووثائقيات", "ترند", "مباشر"
        )))
        assertEquals("2.50 مليون مشترك", FormatUtils.formatSubscribers(2_500_000L))
        assertEquals("45.0 ألف مشترك", FormatUtils.formatSubscribers(45_000L))
    }

    @Test
    fun loopMode_cyclesThreeStatesAndMapsMedia3RepeatModes() {
        assertEquals(LoopMode.ONE, LoopMode.OFF.next())
        assertEquals(LoopMode.ALL, LoopMode.ONE.next())
        assertEquals(LoopMode.OFF, LoopMode.ALL.next())

        assertEquals(LoopMode.OFF, LoopMode.fromPlayerRepeatMode(0))
        assertEquals(LoopMode.ONE, LoopMode.fromPlayerRepeatMode(1))
        assertEquals(LoopMode.ALL, LoopMode.fromPlayerRepeatMode(2))
        assertEquals(LoopMode.OFF, LoopMode.fromPlayerRepeatMode(99))
    }

    @Test
    fun commentTextCleaner_decodesHtmlPreservesLineBreaksAndStripsTags() {
        val rawHtml = "أهلاً بكم &amp; شكراً!<br>أفضل مقطع عند <a href=\"https://youtu.be/abc?t=80\">01:20</a><br/>Rock &quot;n&quot; Roll &#39;26"
        val cleaned = CommentTextCleaner.clean(rawHtml, isHtml = true)
        assertEquals("أهلاً بكم & شكراً!\nأفضل مقطع عند 01:20\nRock \"n\" Roll '26", cleaned)

        assertEquals("Plain text <br> untouched", CommentTextCleaner.clean("  Plain text <br> untouched  ", isHtml = false))
        assertEquals("", CommentTextCleaner.clean("   ", isHtml = true))
        assertEquals("", CommentTextCleaner.clean(null, isHtml = true))
    }

    @Test
    fun formatCompactCount_formatsLikesAndCommentsCleanly() {
        assertEquals("", FormatUtils.formatCompactCount(0))
        assertEquals("", FormatUtils.formatCompactCount(-5))
        assertEquals("42", FormatUtils.formatCompactCount(42))
        assertEquals("1.5K", FormatUtils.formatCompactCount(1_500))
        assertEquals("2.3M", FormatUtils.formatCompactCount(2_300_000))
    }
}
