package com.sonaflow.player

import com.sonaflow.player.data.model.AudioStreamOption
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.ExtractedMedia
import com.sonaflow.player.data.model.PlaybackSourceMode
import com.sonaflow.player.data.model.QualityOption
import com.sonaflow.player.data.model.SeekBarMath
import com.sonaflow.player.data.model.SeekStepOption
import com.sonaflow.player.data.model.UiMode
import com.sonaflow.player.data.model.VideoStreamOption
import com.sonaflow.player.extractor.YouTubeRepository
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
        // Exact scenario from user screenshot: 0:36 (36s) out of 5:09 (309s) -> ~11.6% (116 / 1000)
        val progress = SeekBarMath.computeProgress(36_000L, 309_000L, SeekBarMath.SEEK_BAR_MAX)
        assertEquals(116, progress)

        // Guards C.TIME_UNSET (Long.MIN_VALUE + 1) and zero/negative duration
        assertEquals(0, SeekBarMath.computeProgress(36_000L, Long.MIN_VALUE + 1))
        assertEquals(0, SeekBarMath.computeProgress(36_000L, 0L))
        assertEquals(0, SeekBarMath.computeProgress(36_000L, -500L))

        // Target position when user scrubs to midpoint (500 / 1000)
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

        // Forward +10s normal and clamped to duration (309s)
        assertEquals(46_000L, SeekBarMath.computeSeekDeltaTarget(36_000L, 309_000L, 10_000L))
        assertEquals(309_000L, SeekBarMath.computeSeekDeltaTarget(305_000L, 309_000L, 10_000L))

        // Backward -10s normal and clamped to 0
        assertEquals(26_000L, SeekBarMath.computeSeekDeltaTarget(36_000L, 309_000L, -10_000L))
        assertEquals(0L, SeekBarMath.computeSeekDeltaTarget(4_000L, 309_000L, -15_000L))

        // Unset duration still clamps backward at 0 and moves forward safely
        assertEquals(0L, SeekBarMath.computeSeekDeltaTarget(3_000L, Long.MIN_VALUE + 1, -10_000L))
        assertEquals(25_000L, SeekBarMath.computeSeekDeltaTarget(10_000L, Long.MIN_VALUE + 1, 15_000L))
    }
}
