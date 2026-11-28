package com.example.data.extractor

import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.regex.Pattern

private const val MOBILE_CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

/**
 * Extracts YouTube videos & YouTube Shorts via InnerTube player API.
 */
class YouTubeExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val videoIdPattern = Pattern.compile(
        """(?:youtube\.com/(?:shorts/|watch\?(?:[^#&]*&)*v=|embed/|v/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})""",
        Pattern.CASE_INSENSITIVE
    )

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "youtube.com" in host || "youtu.be" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val matcher = videoIdPattern.matcher(url)
        val videoId = if (matcher.find()) matcher.group(1) else null
        if (videoId.isNullOrBlank()) return null

        val isShort = "/shorts/" in url.lowercase()
        val platformLabel = if (isShort) "YouTube Shorts" else "YouTube"

        val profiles = listOf(
            InnerTubeProfile(
                clientName = "IOS",
                clientVersion = "19.45.4",
                userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
                extraContext = JSONObject().apply {
                    put("deviceMake", "Apple")
                    put("deviceModel", "iPhone16,2")
                    put("osName", "iPhone")
                    put("osVersion", "18.1.0.22B83")
                }
            ),
            InnerTubeProfile(
                clientName = "ANDROID_VR",
                clientVersion = "1.60.19",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                extraContext = JSONObject().apply {
                    put("deviceMake", "Oculus")
                    put("deviceModel", "Quest 3")
                    put("osName", "Android")
                    put("osVersion", "12L")
                    put("androidSdkVersion", 32)
                }
            ),
            InnerTubeProfile(
                clientName = "ANDROID",
                clientVersion = "19.44.38",
                userAgent = "com.google.android.youtube/19.44.38 (Linux; U; Android 14) gzip",
                extraContext = JSONObject().apply {
                    put("osName", "Android")
                    put("osVersion", "14")
                    put("androidSdkVersion", 34)
                }
            ),
            InnerTubeProfile(
                clientName = "WEB_EMBEDDED_PLAYER",
                clientVersion = "1.20241120.01.00",
                userAgent = MOBILE_CHROME_UA,
                extraContext = JSONObject().apply {
                    put("platform", "DESKTOP")
                }
            )
        )

        var bestTitle: String? = null
        var bestAuthor: String? = null
        var bestThumb: String? = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        var durationSec: Int? = null
        val collectedOptions = mutableListOf<MediaQualityOption>()
        val seenKeys = hashSetOf<String>()

        for (profile in profiles) {
            val playerJson = callInnerTubePlayer(videoId, profile) ?: continue
            val videoDetails = playerJson.optJSONObject("videoDetails")
            if (bestTitle.isNullOrBlank()) {
                bestTitle = videoDetails?.optString("title")?.takeIf { it.isNotBlank() }
            }
            if (bestAuthor.isNullOrBlank()) {
                bestAuthor = videoDetails?.optString("author")?.takeIf { it.isNotBlank() }
            }
            if (durationSec == null) {
                durationSec = videoDetails?.optString("lengthSeconds")?.toIntOrNull()
            }
            videoDetails?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { thumbs ->
                if (thumbs.length() > 0) {
                    val last = thumbs.optJSONObject(thumbs.length() - 1)
                    last?.optString("url")?.takeIf { it.isNotBlank() }?.let { bestThumb = it }
                }
            }

            val streamingData = playerJson.optJSONObject("streamingData") ?: continue
            parseFormatArray(
                array = streamingData.optJSONArray("formats"),
                hasAudioDefault = true,
                durationSec = durationSec,
                seenKeys = seenKeys,
                out = collectedOptions
            )
            parseFormatArray(
                array = streamingData.optJSONArray("adaptiveFormats"),
                hasAudioDefault = false,
                durationSec = durationSec,
                seenKeys = seenKeys,
                out = collectedOptions
            )

            if (collectedOptions.any { it.mediaType == MediaType.VIDEO && it.hasAudio } &&
                collectedOptions.any { it.mediaType == MediaType.AUDIO }
            ) {
                break
            }
        }

        if (collectedOptions.isEmpty()) {
            // Try oEmbed with canonical watch URL (works reliably even for /shorts/ IDs)
            val canonicalUrl = "https://www.youtube.com/watch?v=$videoId"
            val oembed = fetchJson("https://www.youtube.com/oembed?url=${URLEncoder.encode(canonicalUrl, "UTF-8")}&format=json")
            if (oembed != null) {
                bestTitle = bestTitle ?: oembed.optString("title").takeIf { it.isNotBlank() }
                bestAuthor = bestAuthor ?: oembed.optString("author_name").takeIf { it.isNotBlank() }
                bestThumb = oembed.optString("thumbnail_url").takeIf { it.isNotBlank() } ?: bestThumb
                bestThumb?.let { thumb ->
                    collectedOptions.add(
                        MediaQualityOption(
                            id = "yt_thumb_hd",
                            label = "Thumbnail HD",
                            qualityTag = "HD",
                            formatExtension = "jpg",
                            mimeType = "image/jpeg",
                            estimatedSizeBytes = 250_000L,
                            streamUrl = thumb,
                            mediaType = MediaType.IMAGE
                        )
                    )
                }
                return ExtractedMediaInfo(
                    sourceUrl = url,
                    platformName = platformLabel,
                    title = bestTitle ?: "$platformLabel ($videoId)",
                    author = bestAuthor,
                    thumbnailUrl = bestThumb,
                    durationSeconds = durationSec,
                    options = collectedOptions,
                    extractionNote = "YouTube membatasi ekstraksi langsung dari IP ini. Buka video di tab Browser lalu putar sejenak sebelum menekan Pindai Media."
                )
            }
            return null
        }

        // Also add high-res thumbnail as downloadable image
        bestThumb?.let { thumb ->
            if (seenKeys.add("IMAGE|thumb")) {
                collectedOptions.add(
                    MediaQualityOption(
                        id = "yt_thumb",
                        label = "Gambar Thumbnail HD",
                        qualityTag = "HD",
                        formatExtension = "jpg",
                        mimeType = "image/jpeg",
                        estimatedSizeBytes = 240_000L,
                        streamUrl = thumb,
                        mediaType = MediaType.IMAGE
                    )
                )
            }
        }

        val sorted = collectedOptions.sortedWith(
            compareBy<MediaQualityOption>(
                {
                    when (it.mediaType) {
                        MediaType.VIDEO -> if (it.hasAudio) 0 else 1
                        MediaType.AUDIO -> 2
                        MediaType.IMAGE -> 3
                    }
                },
                { -extractNumericQuality(it.qualityTag) }
            )
        )

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = platformLabel,
            title = bestTitle ?: "$platformLabel ($videoId)",
            author = bestAuthor,
            thumbnailUrl = bestThumb,
            durationSeconds = durationSec,
            options = sorted
        )
    }

    private data class InnerTubeProfile(
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val extraContext: JSONObject
    )

    private fun callInnerTubePlayer(videoId: String, profile: InnerTubeProfile): JSONObject? {
        val clientObj = JSONObject().apply {
            put("clientName", profile.clientName)
            put("clientVersion", profile.clientVersion)
            put("hl", "id")
            put("gl", "ID")
            val keys = profile.extraContext.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                put(k, profile.extraContext.get(k))
            }
        }
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().put("client", clientObj))
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", profile.userAgent)
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com")
            .post(body)
            .build()

        return runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string() ?: return@use null
                JSONObject(raw)
            }
        }.getOrNull()
    }

    private fun parseFormatArray(
        array: JSONArray?,
        hasAudioDefault: Boolean,
        durationSec: Int?,
        seenKeys: MutableSet<String>,
        out: MutableList<MediaQualityOption>
    ) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val fmt = array.optJSONObject(i) ?: continue
            val directUrl = fmt.optString("url").takeIf { it.startsWith("http") } ?: continue
            val rawMime = fmt.optString("mimeType", "")
            val mime = rawMime.substringBefore(";").trim().ifBlank { "video/mp4" }

            val mediaType = when {
                mime.startsWith("audio/") -> MediaType.AUDIO
                mime.startsWith("video/") -> MediaType.VIDEO
                else -> continue
            }

            if (mediaType == MediaType.VIDEO && !mime.contains("mp4") && !mime.contains("webm")) continue

            val ext = when {
                mime == "audio/mp4" -> "m4a"
                mime.startsWith("audio/") -> "webm"
                mime == "video/webm" -> "webm"
                else -> "mp4"
            }

            val qualityLabel = fmt.optString("qualityLabel").takeIf { it.isNotBlank() }
                ?: fmt.optInt("height").takeIf { it > 0 }?.let { "${it}p" }
                ?: if (mediaType == MediaType.AUDIO) {
                    val kbps = (fmt.optLong("bitrate") / 1000L).coerceAtLeast(128L)
                    "${kbps}kbps"
                } else {
                    "HD"
                }

            val dedupeKey = "${mediaType.name}|$qualityLabel|$ext|$hasAudioDefault"
            if (!seenKeys.add(dedupeKey)) continue

            val contentLength = fmt.optString("contentLength").toLongOrNull()?.takeIf { it > 0L }
                ?: run {
                    val bitrate = fmt.optLong("bitrate", 0L)
                    val dur = durationSec ?: 30
                    if (bitrate > 0L) (bitrate * dur) / 8L else if (mediaType == MediaType.AUDIO) 2_400_000L else 12_000_000L
                }

            val label = when {
                mediaType == MediaType.VIDEO && hasAudioDefault -> "Video $qualityLabel (Dengan Audio)"
                mediaType == MediaType.VIDEO -> "Video $qualityLabel (Video Only • ${ext.uppercase()})"
                else -> "Audio (${ext.uppercase()} • $qualityLabel)"
            }

            out.add(
                MediaQualityOption(
                    id = "yt_${fmt.optInt("itag", i)}_${out.size}",
                    label = label,
                    qualityTag = qualityLabel,
                    formatExtension = ext,
                    mimeType = mime,
                    estimatedSizeBytes = contentLength,
                    streamUrl = directUrl,
                    mediaType = mediaType,
                    hasAudio = hasAudioDefault || mediaType == MediaType.AUDIO
                )
            )
        }
    }

    private fun extractNumericQuality(tag: String): Int {
        return Regex("""(\d+)""").find(tag)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private fun fetchJson(url: String): JSONObject? {
        val req = Request.Builder().url(url).header("User-Agent", MOBILE_CHROME_UA).get().build()
        return runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.let { JSONObject(it) }
            }
        }.getOrNull()
    }
}

/**
 * Extracts TikTok videos (HD no watermark, SD, MP3 audio, and photo carousels).
 */
class TikTokExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "tiktok.com" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val encoded = URLEncoder.encode(url, "UTF-8")
        val apiReq = Request.Builder()
            .url("https://www.tikwm.com/api/?url=$encoded&hd=1")
            .header("User-Agent", MOBILE_CHROME_UA)
            .get()
            .build()

        val root = runCatching {
            okHttpClient.newCall(apiReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.let { JSONObject(it) }
            }
        }.getOrNull() ?: return null

        if (root.optInt("code", -1) != 0) return null
        val data = root.optJSONObject("data") ?: return null

        val title = data.optString("title").takeIf { it.isNotBlank() } ?: "Video TikTok"
        val author = data.optJSONObject("author")?.optString("nickname")?.takeIf { it.isNotBlank() }
        val cover = data.optString("origin_cover").takeIf { it.startsWith("http") }
            ?: data.optString("cover").takeIf { it.startsWith("http") }
        val duration = data.optInt("duration").takeIf { it > 0 }

        val options = mutableListOf<MediaQualityOption>()

        data.optString("hdplay").takeIf { it.startsWith("http") }?.let { hdUrl ->
            options.add(
                MediaQualityOption(
                    id = "tt_hd",
                    label = "Video HD Tanpa Watermark",
                    qualityTag = "1080p",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = data.optLong("hd_size").takeIf { it > 0L } ?: 14_000_000L,
                    streamUrl = hdUrl,
                    mediaType = MediaType.VIDEO
                )
            )
        }

        data.optString("play").takeIf { it.startsWith("http") }?.let { sdUrl ->
            options.add(
                MediaQualityOption(
                    id = "tt_sd",
                    label = "Video Tanpa Watermark",
                    qualityTag = "720p",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = data.optLong("size").takeIf { it > 0L } ?: 8_000_000L,
                    streamUrl = sdUrl,
                    mediaType = MediaType.VIDEO
                )
            )
        }

        data.optString("wmplay").takeIf { it.startsWith("http") }?.let { wmUrl ->
            options.add(
                MediaQualityOption(
                    id = "tt_wm",
                    label = "Video Asli (Watermark)",
                    qualityTag = "480p",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = data.optLong("wm_size").takeIf { it > 0L } ?: 7_000_000L,
                    streamUrl = wmUrl,
                    mediaType = MediaType.VIDEO
                )
            )
        }

        data.optJSONArray("images")?.let { imgs ->
            for (i in 0 until imgs.length()) {
                val imgUrl = imgs.optString(i)
                if (imgUrl.startsWith("http")) {
                    options.add(
                        MediaQualityOption(
                            id = "tt_img_$i",
                            label = "Foto Slide #${i + 1}",
                            qualityTag = "HD",
                            formatExtension = "jpg",
                            mimeType = "image/jpeg",
                            estimatedSizeBytes = 900_000L,
                            streamUrl = imgUrl,
                            mediaType = MediaType.IMAGE
                        )
                    )
                }
            }
        }

        data.optString("music").takeIf { it.startsWith("http") }?.let { musicUrl ->
            options.add(
                MediaQualityOption(
                    id = "tt_mp3",
                    label = "Audio / Musik TikTok (MP3)",
                    qualityTag = "320kbps",
                    formatExtension = "mp3",
                    mimeType = "audio/mpeg",
                    estimatedSizeBytes = 2_800_000L,
                    streamUrl = musicUrl,
                    mediaType = MediaType.AUDIO
                )
            )
        }

        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "TikTok",
            title = title,
            author = author,
            thumbnailUrl = cover,
            durationSeconds = duration,
            options = options
        )
    }
}

/**
 * Extracts X / Twitter videos, GIFs, and HD photos via FxTwitter / VxTwitter JSON APIs.
 */
class TwitterXExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val tweetPattern = Pattern.compile(
        """(?:twitter\.com|x\.com|fxtwitter\.com|vxtwitter\.com)/([^/]+)/status/(\d+)""",
        Pattern.CASE_INSENSITIVE
    )

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "x.com" in host || "twitter.com" in host || "fxtwitter.com" in host || "vxtwitter.com" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val matcher = tweetPattern.matcher(url)
        if (!matcher.find()) return null
        val user = matcher.group(1) ?: "i"
        val statusId = matcher.group(2) ?: return null

        val req = Request.Builder()
            .url("https://api.fxtwitter.com/$user/status/$statusId")
            .header("User-Agent", MOBILE_CHROME_UA)
            .get()
            .build()

        val json = runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.let { JSONObject(it) }
            }
        }.getOrNull() ?: return null

        val tweet = json.optJSONObject("tweet") ?: return null
        val title = tweet.optString("text").takeIf { it.isNotBlank() }?.take(90) ?: "Post X / Twitter"
        val author = tweet.optJSONObject("author")?.optString("name")?.takeIf { it.isNotBlank() }
        val media = tweet.optJSONObject("media") ?: return null

        val options = mutableListOf<MediaQualityOption>()
        var thumb: String? = null

        media.optJSONArray("videos")?.let { videos ->
            for (i in 0 until videos.length()) {
                val vid = videos.optJSONObject(i) ?: continue
                if (thumb == null) thumb = vid.optString("thumbnail_url").takeIf { it.startsWith("http") }
                val formats = vid.optJSONArray("formats")
                if (formats != null && formats.length() > 0) {
                    for (j in 0 until formats.length()) {
                        val fmt = formats.optJSONObject(j) ?: continue
                        val vUrl = fmt.optString("url").takeIf { it.startsWith("http") } ?: continue
                        val bitrate = fmt.optLong("bitrate", 0L)
                        val quality = when {
                            bitrate >= 2_000_000L -> "1080p"
                            bitrate >= 800_000L -> "720p"
                            bitrate > 0L -> "480p"
                            else -> "HD"
                        }
                        options.add(
                            MediaQualityOption(
                                id = "x_vid_${i}_$j",
                                label = "Video X ($quality)",
                                qualityTag = quality,
                                formatExtension = "mp4",
                                mimeType = "video/mp4",
                                estimatedSizeBytes = if (bitrate > 0L) (bitrate * 15L) / 8L else 9_000_000L,
                                streamUrl = vUrl,
                                mediaType = MediaType.VIDEO
                            )
                        )
                    }
                } else {
                    val vUrl = vid.optString("url").takeIf { it.startsWith("http") }
                    if (vUrl != null) {
                        options.add(
                            MediaQualityOption(
                                id = "x_vid_$i",
                                label = "Video X HD",
                                qualityTag = "720p",
                                formatExtension = "mp4",
                                mimeType = "video/mp4",
                                estimatedSizeBytes = 10_000_000L,
                                streamUrl = vUrl,
                                mediaType = MediaType.VIDEO
                            )
                        )
                    }
                }
            }
        }

        media.optJSONArray("photos")?.let { photos ->
            for (i in 0 until photos.length()) {
                val p = photos.optJSONObject(i) ?: continue
                val pUrl = p.optString("url").takeIf { it.startsWith("http") } ?: continue
                if (thumb == null) thumb = pUrl
                options.add(
                    MediaQualityOption(
                        id = "x_img_$i",
                        label = "Gambar HD #${i + 1}",
                        qualityTag = "HD",
                        formatExtension = "jpg",
                        mimeType = "image/jpeg",
                        estimatedSizeBytes = 1_200_000L,
                        streamUrl = pUrl,
                        mediaType = MediaType.IMAGE
                    )
                )
            }
        }

        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "X / Twitter",
            title = title,
            author = author,
            thumbnailUrl = thumb,
            options = options
        )
    }
}

/**
 * Extracts Reddit videos, audio, and gallery images via Reddit's .json endpoint.
 */
class RedditExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "reddit.com" in host || "redd.it" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val cleanBase = url.substringBefore("?").trimEnd('/')
        val jsonUrl = "$cleanBase.json?raw_json=1"
        val req = Request.Builder()
            .url(jsonUrl)
            .header("User-Agent", "android:com.aistudio.snaphub:v1.0")
            .get()
            .build()

        val rootArray = runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.let { JSONArray(it) }
            }
        }.getOrNull() ?: return null

        val postData = rootArray.optJSONObject(0)
            ?.optJSONObject("data")
            ?.optJSONArray("children")
            ?.optJSONObject(0)
            ?.optJSONObject("data")
            ?: return null

        val title = postData.optString("title").takeIf { it.isNotBlank() } ?: "Post Reddit"
        val author = postData.optString("author").takeIf { it.isNotBlank() }
        val thumb = postData.optString("thumbnail").takeIf { it.startsWith("http") }
        val options = mutableListOf<MediaQualityOption>()

        val redditVideo = postData.optJSONObject("secure_media")?.optJSONObject("reddit_video")
            ?: postData.optJSONObject("media")?.optJSONObject("reddit_video")
        if (redditVideo != null) {
            val fallbackUrl = redditVideo.optString("fallback_url").takeIf { it.startsWith("http") }
            if (fallbackUrl != null) {
                val height = redditVideo.optInt("height", 720)
                val duration = redditVideo.optInt("duration", 20)
                options.add(
                    MediaQualityOption(
                        id = "reddit_vid_primary",
                        label = "Video Reddit (${height}p)",
                        qualityTag = "${height}p",
                        formatExtension = "mp4",
                        mimeType = "video/mp4",
                        estimatedSizeBytes = (duration * 650_000L).coerceAtLeast(2_000_000L),
                        streamUrl = fallbackUrl,
                        mediaType = MediaType.VIDEO
                    )
                )
                val baseDir = fallbackUrl.substringBeforeLast("/")
                options.add(
                    MediaQualityOption(
                        id = "reddit_audio",
                        label = "Audio Reddit (M4A)",
                        qualityTag = "128kbps",
                        formatExtension = "m4a",
                        mimeType = "audio/mp4",
                        estimatedSizeBytes = (duration * 16_000L).coerceAtLeast(300_000L),
                        streamUrl = "$baseDir/DASH_AUDIO_128.mp4",
                        mediaType = MediaType.AUDIO
                    )
                )
            }
        }

        postData.optJSONObject("preview")?.optJSONArray("images")?.let { imgs ->
            for (i in 0 until imgs.length()) {
                val srcUrl = imgs.optJSONObject(i)?.optJSONObject("source")?.optString("url")
                if (!srcUrl.isNullOrBlank() && srcUrl.startsWith("http")) {
                    options.add(
                        MediaQualityOption(
                            id = "reddit_img_$i",
                            label = "Gambar HD #${i + 1}",
                            qualityTag = "HD",
                            formatExtension = "jpg",
                            mimeType = "image/jpeg",
                            estimatedSizeBytes = 1_100_000L,
                            streamUrl = srcUrl,
                            mediaType = MediaType.IMAGE
                        )
                    )
                }
            }
        }

        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "Reddit",
            title = title,
            author = author,
            thumbnailUrl = thumb,
            options = options
        )
    }
}

/**
 * Extracts Vimeo progressive MP4 streams directly from Vimeo's player config JSON.
 */
class VimeoExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val vimeoIdPattern = Pattern.compile("""vimeo\.com/(?:video/)?(\d+)""", Pattern.CASE_INSENSITIVE)

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "vimeo.com" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val matcher = vimeoIdPattern.matcher(url)
        val id = if (matcher.find()) matcher.group(1) else null
        if (id.isNullOrBlank()) return null

        val req = Request.Builder()
            .url("https://player.vimeo.com/video/$id/config")
            .header("User-Agent", MOBILE_CHROME_UA)
            .header("Referer", "https://vimeo.com/")
            .get()
            .build()

        val json = runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.let { JSONObject(it) }
            }
        }.getOrNull() ?: return null

        val videoObj = json.optJSONObject("video")
        val title = videoObj?.optString("title")?.takeIf { it.isNotBlank() } ?: "Video Vimeo"
        val thumb = videoObj?.optJSONObject("thumbs")?.optString("base")?.takeIf { it.startsWith("http") }
        val progressive = json.optJSONObject("request")?.optJSONObject("files")?.optJSONArray("progressive")
            ?: return null

        val options = mutableListOf<MediaQualityOption>()
        for (i in 0 until progressive.length()) {
            val item = progressive.optJSONObject(i) ?: continue
            val streamUrl = item.optString("url").takeIf { it.startsWith("http") } ?: continue
            val quality = item.optString("quality", "720p")
            options.add(
                MediaQualityOption(
                    id = "vimeo_$i",
                    label = "Video Vimeo $quality",
                    qualityTag = quality,
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = 16_000_000L,
                    streamUrl = streamUrl,
                    mediaType = MediaType.VIDEO
                )
            )
        }
        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "Vimeo",
            title = title,
            thumbnailUrl = thumb,
            options = options
        )
    }
}

/**
 * Extracts Instagram Reels, Posts, and IGTV videos/images via embed & GraphQL metadata scraping.
 */
class InstagramExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val igPattern = Pattern.compile(
        """instagram\.com/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""",
        Pattern.CASE_INSENSITIVE
    )

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "instagram.com" in host || "instagr.am" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val matcher = igPattern.matcher(url)
        val shortcode = if (matcher.find()) matcher.group(1) else return null
        val candidates = listOf(
            "https://www.instagram.com/p/$shortcode/embed/captioned/",
            "https://www.instagram.com/reel/$shortcode/embed/",
            url
        )

        val videoUrls = linkedSetOf<String>()
        val imageUrls = linkedSetOf<String>()
        var title: String? = null

        val videoRegex = Regex(
            """"(?:video_url|contentUrl|src)"\s*:\s*"(https?:[^"]+\.mp4[^"]*)"|property="og:video(?::secure_url)?"\s+content="(https?:[^"]+)"|<(?:video|source)[^>]+src="(https?:[^"]+)"""",
            RegexOption.IGNORE_CASE
        )
        val imgRegex = Regex(
            """"(?:display_url|thumbnail_src)"\s*:\s*"(https?:[^"]+)"|property="og:image"\s+content="(https?:[^"]+)"""",
            RegexOption.IGNORE_CASE
        )
        val titleRegex = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        for (target in candidates) {
            val req = Request.Builder()
                .url(target)
                .header("User-Agent", MOBILE_CHROME_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .get()
                .build()

            val html = runCatching {
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }
            }.getOrNull() ?: continue

            if (title.isNullOrBlank()) {
                title = titleRegex.find(html)?.groupValues?.getOrNull(1)
                    ?.replace(Regex("\\s+"), " ")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("Instagram", ignoreCase = true) }
            }

            videoRegex.findAll(html).forEach { m ->
                val raw = m.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: return@forEach
                val clean = raw.replace("\\u0026", "&").replace("\\/", "/").replace("&amp;", "&")
                if (clean.startsWith("http")) videoUrls.add(clean)
            }

            imgRegex.findAll(html).forEach { m ->
                val raw = m.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: return@forEach
                val clean = raw.replace("\\u0026", "&").replace("\\/", "/").replace("&amp;", "&")
                if (clean.startsWith("http")) imageUrls.add(clean)
            }

            if (videoUrls.isNotEmpty()) break
        }

        val options = mutableListOf<MediaQualityOption>()
        videoUrls.forEachIndexed { idx, vUrl ->
            options.add(
                MediaQualityOption(
                    id = "ig_vid_$idx",
                    label = if (idx == 0) "Video Instagram HD (MP4)" else "Video Instagram Alternatif #${idx + 1}",
                    qualityTag = if (idx == 0) "1080p" else "720p",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = 12_000_000L,
                    streamUrl = vUrl,
                    mediaType = MediaType.VIDEO
                )
            )
        }
        imageUrls.take(5).forEachIndexed { idx, iUrl ->
            options.add(
                MediaQualityOption(
                    id = "ig_img_$idx",
                    label = if (idx == 0) "Gambar / Sampul Instagram HD" else "Gambar Instagram #${idx + 1}",
                    qualityTag = "HD",
                    formatExtension = "jpg",
                    mimeType = "image/jpeg",
                    estimatedSizeBytes = 1_100_000L,
                    streamUrl = iUrl,
                    mediaType = MediaType.IMAGE
                )
            )
        }

        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "Instagram",
            title = title ?: "Post Instagram ($shortcode)",
            thumbnailUrl = imageUrls.firstOrNull(),
            options = options
        )
    }
}

/**
 * Extracts Facebook Videos & Reels HD/SD streams from embedded JSON fields.
 */
class FacebookExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "facebook.com" in host || "fb.watch" in host || "fb.com" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val req = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
            )
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        val html = runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return null

        val options = mutableListOf<MediaQualityOption>()
        val seen = hashSetOf<String>()

        fun captureField(pattern: String, id: String, label: String, quality: String) {
            val match = Regex(pattern).find(html)?.groupValues?.getOrNull(1) ?: return
            val clean = match.replace("\\u0025", "%")
                .replace("\\u0026", "&")
                .replace("\\/", "/")
                .replace("&amp;", "&")
            if (clean.startsWith("http") && seen.add(clean)) {
                options.add(
                    MediaQualityOption(
                        id = id,
                        label = label,
                        qualityTag = quality,
                        formatExtension = "mp4",
                        mimeType = "video/mp4",
                        estimatedSizeBytes = if (quality == "1080p") 18_000_000L else 9_000_000L,
                        streamUrl = clean,
                        mediaType = MediaType.VIDEO
                    )
                )
            }
        }

        captureField(""""browser_native_hd_url"\s*:\s*"([^"]+)"""", "fb_hd_1", "Video Facebook HD", "1080p")
        captureField(""""playable_url_quality_hd"\s*:\s*"([^"]+)"""", "fb_hd_2", "Video Facebook HD", "1080p")
        captureField(""""hd_src(?:_no_ratelimit)?"\s*:\s*"([^"]+)"""", "fb_hd_3", "Video Facebook HD", "720p")
        captureField(""""browser_native_sd_url"\s*:\s*"([^"]+)"""", "fb_sd_1", "Video Facebook SD", "480p")
        captureField(""""playable_url"\s*:\s*"([^"]+)"""", "fb_sd_2", "Video Facebook SD", "480p")
        captureField(""""sd_src(?:_no_ratelimit)?"\s*:\s*"([^"]+)"""", "fb_sd_3", "Video Facebook SD", "360p")

        if (options.isEmpty()) return null

        val title = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), " ")?.trim()
            ?.takeIf { it.isNotBlank() } ?: "Video Facebook"

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "Facebook",
            title = title,
            options = options
        )
    }
}

/**
 * Extracts Pinterest MP4 videos and original HD images (including pin.it short links).
 */
class PinterestExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "pinterest." in host || "pin.it" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MOBILE_CHROME_UA)
            .get()
            .build()

        val (finalUrl, html) = runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.request.url.toString() to (resp.body?.string() ?: "")
            }
        }.getOrNull() ?: return null

        val options = mutableListOf<MediaQualityOption>()
        val seen = hashSetOf<String>()

        Regex("""https://v\d*\.pinimg\.com/videos/[^"'\s\\]+\.mp4""").findAll(html).forEachIndexed { idx, m ->
            val vUrl = m.value.replace("\\/", "/")
            if (seen.add(vUrl)) {
                options.add(
                    MediaQualityOption(
                        id = "pin_vid_$idx",
                        label = "Video Pinterest HD",
                        qualityTag = "720p",
                        formatExtension = "mp4",
                        mimeType = "video/mp4",
                        estimatedSizeBytes = 7_500_000L,
                        streamUrl = vUrl,
                        mediaType = MediaType.VIDEO
                    )
                )
            }
        }

        Regex("""https://i\.pinimg\.com/originals/[^"'\s\\]+\.(?:jpg|jpeg|png|webp)""").findAll(html).take(4).forEachIndexed { idx, m ->
            val imgUrl = m.value.replace("\\/", "/")
            if (seen.add(imgUrl)) {
                options.add(
                    MediaQualityOption(
                        id = "pin_img_$idx",
                        label = "Gambar Pinterest Asli",
                        qualityTag = "HD",
                        formatExtension = imgUrl.substringAfterLast('.').lowercase().ifBlank { "jpg" },
                        mimeType = "image/jpeg",
                        estimatedSizeBytes = 1_500_000L,
                        streamUrl = imgUrl,
                        mediaType = MediaType.IMAGE
                    )
                )
            }
        }

        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = finalUrl,
            platformName = "Pinterest",
            title = "Pin Pinterest",
            thumbnailUrl = options.firstOrNull { it.mediaType == MediaType.IMAGE }?.streamUrl,
            options = options
        )
    }
}

/**
 * Extracts Dailymotion videos via Dailymotion's player metadata endpoint.
 */
class DailymotionExtractorPlugin(
    private val okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val dmPattern = Pattern.compile(
        """(?:dailymotion\.com/(?:video|embed/video)/|dai\.ly/)([A-Za-z0-9]+)""",
        Pattern.CASE_INSENSITIVE
    )

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "dailymotion.com" in host || "dai.ly" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val m = dmPattern.matcher(url)
        val id = if (m.find()) m.group(1) else return null
        val req = Request.Builder()
            .url("https://www.dailymotion.com/player/metadata/video/$id")
            .header("User-Agent", MOBILE_CHROME_UA)
            .get()
            .build()

        val json = runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.let { JSONObject(it) }
            }
        }.getOrNull() ?: return null

        val title = json.optString("title").takeIf { it.isNotBlank() } ?: "Video Dailymotion"
        val thumb = json.optJSONObject("posters")?.optString("720")?.takeIf { it.startsWith("http") }
            ?: json.optString("poster_url").takeIf { it.startsWith("http") }
        val duration = json.optInt("duration").takeIf { it > 0 }
        val qualities = json.optJSONObject("qualities") ?: return null

        val options = mutableListOf<MediaQualityOption>()
        val keys = qualities.keys()
        while (keys.hasNext()) {
            val qKey = keys.next()
            val arr = qualities.optJSONArray(qKey) ?: continue
            for (i in 0 until arr.length()) {
                val entry = arr.optJSONObject(i) ?: continue
                val type = entry.optString("type")
                val streamUrl = entry.optString("url").takeIf { it.startsWith("http") } ?: continue
                if (type == "video/mp4") {
                    val labelTag = if (qKey.all { it.isDigit() }) "${qKey}p" else qKey
                    options.add(
                        MediaQualityOption(
                            id = "dm_${qKey}_$i",
                            label = "Video Dailymotion $labelTag",
                            qualityTag = labelTag,
                            formatExtension = "mp4",
                            mimeType = "video/mp4",
                            estimatedSizeBytes = 14_000_000L,
                            streamUrl = streamUrl,
                            mediaType = MediaType.VIDEO
                        )
                    )
                }
            }
        }
        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "Dailymotion",
            title = title,
            thumbnailUrl = thumb,
            durationSeconds = duration,
            options = options
        )
    }
}
