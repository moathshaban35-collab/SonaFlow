package com.sonaflow.player.extractor

import com.sonaflow.player.data.model.AudioStreamOption
import com.sonaflow.player.data.model.ExtractedMedia
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.data.model.VideoStreamOption
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Direct YouTube InnerTube API fallback extractor using ANDROID_VR -> IOS -> TV client cascade.
 * Requires no API key and parses adaptive video-only (144p..1080p) + audio-only (m4a/opus) streams.
 */
class InnerTubeFallbackExtractor(
    private val client: OkHttpClient
) {
    private data class ClientProfile(
        val name: String,
        val version: String,
        val clientHeaderId: String,
        val userAgent: String,
        val extraFields: Map<String, Any> = emptyMap(),
        val isEmbedded: Boolean = false
    )

    private val playerProfiles = listOf(
        ClientProfile(
            name = "ANDROID_VR",
            version = "1.60.19",
            clientHeaderId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            extraFields = mapOf(
                "deviceMake" to "Oculus",
                "deviceModel" to "Quest 3",
                "androidSdkVersion" to 32,
                "osName" to "Android",
                "osVersion" to "12L"
            )
        ),
        ClientProfile(
            name = "IOS",
            version = "19.45.4",
            clientHeaderId = "5",
            userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
            extraFields = mapOf(
                "deviceMake" to "Apple",
                "deviceModel" to "iPhone16,2",
                "osName" to "iPhone",
                "osVersion" to "18.1.0.22B83"
            )
        ),
        ClientProfile(
            name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            version = "2.0",
            clientHeaderId = "85",
            userAgent = "Mozilla/5.0 (SMART-TV; LINUX; Tizen 6.0) AppleWebKit/537.36 (KHTML, like Gecko) 85.0.4183.93/6.0 TV Safari/537.36",
            isEmbedded = true
        )
    )

    fun extractStream(videoId: String): ExtractedMedia? {
        var lastError: Exception? = null
        for (profile in playerProfiles) {
            try {
                val result = fetchPlayerWithProfile(videoId, profile)
                if (result != null &&
                    (result.videoOnlyStreams.isNotEmpty() ||
                        result.progressiveStreams.isNotEmpty() ||
                        result.audioStreams.isNotEmpty() ||
                        !result.hlsUrl.isNullOrBlank())
                ) {
                    return result
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (lastError != null) throw lastError
        return null
    }

    private fun fetchPlayerWithProfile(videoId: String, profile: ClientProfile): ExtractedMedia? {
        val clientJson = JSONObject().apply {
            put("clientName", profile.name)
            put("clientVersion", profile.version)
            put("hl", "ar")
            put("gl", "EG")
            for ((k, v) in profile.extraFields) {
                put(k, v)
            }
        }
        val contextJson = JSONObject().apply {
            put("client", clientJson)
            if (profile.isEmbedded) {
                put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
            }
        }
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", contextJson)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientHeaderId)
            .header("X-YouTube-Client-Version", profile.version)
            .header("Origin", "https://www.youtube.com")
            .header("Accept-Language", "ar,en-US;q=0.9,en;q=0.8")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            val root = JSONObject(body)

            val playability = root.optJSONObject("playabilityStatus")
            val status = playability?.optString("status") ?: ""
            if (status != "OK" && root.optJSONObject("streamingData") == null) {
                return null
            }

            val videoDetails = root.optJSONObject("videoDetails") ?: JSONObject()
            val streamingData = root.optJSONObject("streamingData") ?: return null

            val title = videoDetails.optString("title").ifBlank { "فيديو يوتيوب" }
            val channel = videoDetails.optString("author").ifBlank { "YouTube" }
            val channelId = videoDetails.optString("channelId")
            val channelUrl = if (channelId.isNotBlank()) "https://www.youtube.com/channel/$channelId" else ""
            val durationSec = videoDetails.optString("lengthSeconds").toLongOrNull() ?: 0L
            val viewCount = videoDetails.optString("viewCount").toLongOrNull() ?: 0L
            val thumbUrl = extractBestThumbnail(videoDetails.optJSONObject("thumbnail"), videoId)
            val hlsUrl = streamingData.optString("hlsManifestUrl").takeIf { it.isNotBlank() }

            val progressive = mutableListOf<VideoStreamOption>()
            val videoOnly = mutableListOf<VideoStreamOption>()
            val audioOnly = mutableListOf<AudioStreamOption>()

            parseFormatArray(streamingData.optJSONArray("formats"), isAdaptive = false, progressive, videoOnly, audioOnly)
            parseFormatArray(streamingData.optJSONArray("adaptiveFormats"), isAdaptive = true, progressive, videoOnly, audioOnly)

            return ExtractedMedia(
                videoId = videoId,
                title = title,
                channel = channel,
                durationSec = durationSec,
                viewCount = viewCount,
                thumbnailUrl = thumbUrl,
                progressiveStreams = progressive,
                videoOnlyStreams = videoOnly,
                audioStreams = audioOnly,
                hlsUrl = hlsUrl,
                sourceEngine = "InnerTube-${profile.name}",
                channelUrl = channelUrl
            )
        }
    }

    private fun parseFormatArray(
        arr: JSONArray?,
        isAdaptive: Boolean,
        progressive: MutableList<VideoStreamOption>,
        videoOnly: MutableList<VideoStreamOption>,
        audioOnly: MutableList<AudioStreamOption>
    ) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val directUrl = obj.optString("url")
            if (directUrl.isBlank()) continue

            val rawMime = obj.optString("mimeType")
            val mimeType = rawMime.substringBefore(";").trim()
            val codec = Regex("""codecs="([^"]+)"""").find(rawMime)?.groupValues?.getOrNull(1) ?: ""
            val bitrate = obj.optInt("bitrate", obj.optInt("averageBitrate", 0))
            val contentLength = obj.optString("contentLength").toLongOrNull() ?: -1L

            if (mimeType.startsWith("audio/")) {
                audioOnly.add(
                    AudioStreamOption(
                        url = directUrl,
                        bitrate = bitrate,
                        mimeType = mimeType,
                        codec = codec,
                        contentLengthBytes = contentLength
                    )
                )
            } else if (mimeType.startsWith("video/")) {
                val height = obj.optInt("height", 0)
                if (height <= 0) continue
                val fps = obj.optInt("fps", 30)
                val qualityLabel = obj.optString("qualityLabel").ifBlank { "${height}p" }
                val option = VideoStreamOption(
                    url = directUrl,
                    height = height,
                    resolutionLabel = qualityLabel,
                    fps = fps,
                    bitrate = bitrate,
                    mimeType = mimeType,
                    codec = codec,
                    isVideoOnly = isAdaptive,
                    contentLengthBytes = contentLength
                )
                if (isAdaptive) {
                    videoOnly.add(option)
                } else {
                    progressive.add(option)
                }
            }
        }
    }

    fun search(query: String, maxResults: Int = 25): List<TrackItem> {
        val payload = JSONObject().apply {
            put("query", query)
            put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject().apply {
                        put("clientName", "WEB")
                        put("clientVersion", "2.20250101.00.00")
                        put("hl", "ar")
                        put("gl", "EG")
                    }
                )
            )
        }

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", OkHttpNewPipeDownloader.USER_AGENT)
            .header("Accept-Language", "ar,en-US;q=0.9,en;q=0.8")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            val root = JSONObject(body)
            val results = mutableListOf<TrackItem>()
            collectVideoRenderers(root, results, maxResults)
            return results.distinctBy { it.videoId }
        }
    }

    private fun collectVideoRenderers(node: Any?, out: MutableList<TrackItem>, limit: Int) {
        if (node == null || out.size >= limit) return
        when (node) {
            is JSONObject -> {
                if (node.has("videoRenderer")) {
                    parseVideoRenderer(node.optJSONObject("videoRenderer"))?.let { out.add(it) }
                    if (out.size >= limit) return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    collectVideoRenderers(node.opt(keys.next()), out, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectVideoRenderers(node.opt(i), out, limit)
                }
            }
        }
    }

    private fun parseVideoRenderer(vr: JSONObject?): TrackItem? {
        if (vr == null) return null
        val videoId = vr.optString("videoId")
        if (videoId.length != 11) return null
        val title = readTextObj(vr.optJSONObject("title")).ifBlank { return null }
        val channel = readTextObj(vr.optJSONObject("ownerText"))
            .ifBlank { readTextObj(vr.optJSONObject("longBylineText")) }
            .ifBlank { "YouTube" }
        val durationText = readTextObj(vr.optJSONObject("lengthText"))
        val durationSec = parseDurationString(durationText)
        val viewsText = readTextObj(vr.optJSONObject("shortViewCountText"))
            .ifBlank { readTextObj(vr.optJSONObject("viewCountText")) }
        val thumb = extractBestThumbnail(vr.optJSONObject("thumbnail"), videoId)
        return TrackItem(
            videoId = videoId,
            title = title,
            channel = channel,
            durationSec = durationSec,
            viewsText = viewsText,
            thumbnailUrl = thumb
        )
    }

    private fun readTextObj(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text") ?: "")
        }
        return sb.toString().trim()
    }

    private fun parseDurationString(text: String): Long {
        if (text.isBlank()) return 0L
        val parts = text.trim().split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            1 -> parts[0]
            else -> 0L
        }
    }

    private fun extractBestThumbnail(thumbObj: JSONObject?, videoId: String): String {
        val arr = thumbObj?.optJSONArray("thumbnails")
        var bestUrl = ""
        var bestWidth = -1
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val url = item.optString("url")
                val w = item.optInt("width", 0)
                if (url.isNotBlank() && w >= bestWidth) {
                    bestWidth = w
                    bestUrl = url
                }
            }
        }
        return bestUrl.ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
