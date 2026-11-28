package com.example.data.extractor

import android.content.Context
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.ExtractionErrorCode
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import com.example.domain.model.StreamKind
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

private const val MOBILE_CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

private fun OkHttpClient.withExtractorTimeout(): OkHttpClient =
    newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

sealed interface PluginExtractionOutcome {
    data class Success(val mediaInfo: ExtractedMediaInfo) : PluginExtractionOutcome
    data class Failure(
        val errorCode: ExtractionErrorCode,
        val message: String,
        val thumbnailUrl: String? = null,
        val title: String? = null,
        val stopFallback: Boolean = false
    ) : PluginExtractionOutcome
    data object NotHandled : PluginExtractionOutcome
}

/**
 * Primary YouTube & YouTube Shorts extractor powered by `youtubedl-android` (yt-dlp + FFmpeg).
 * Never fakes video results using thumbnails or brittle custom InnerTube requests.
 */
class YouTubeExtractorPlugin(
    private val context: Context,
    private val ytDlpEngineManager: YtDlpEngineManager
) : ExtractorPlugin {

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "youtube.com" in host || "youtu.be" in host
    }

    override suspend fun extractWithOutcome(url: String): PluginExtractionOutcome {
        val isShort = "/shorts/" in url.lowercase()
        val platformOverride = if (isShort) "YouTube Shorts" else "YouTube"
        return when (val res = ytDlpEngineManager.extractMetadata(context, url, platformOverride)) {
            is YtDlpMetadataResult.Success -> PluginExtractionOutcome.Success(res.mediaInfo)
            is YtDlpMetadataResult.Failure -> {
                if (res.errorCode == ExtractionErrorCode.FORMAT_NOT_FOUND && !res.thumbnailUrl.isNullOrBlank()) {
                    PluginExtractionOutcome.Success(
                        ExtractedMediaInfo(
                            sourceUrl = url,
                            platformName = platformOverride,
                            title = res.title ?: platformOverride,
                            thumbnailUrl = res.thumbnailUrl,
                            options = listOf(
                                MediaQualityOption(
                                    id = "yt_thumb_only",
                                    label = "Thumbnail Video (Gambar Saja)",
                                    qualityTag = "HD",
                                    formatExtension = "jpg",
                                    mimeType = "image/jpeg",
                                    estimatedSizeBytes = 240_000L,
                                    streamUrl = res.thumbnailUrl,
                                    mediaType = MediaType.IMAGE,
                                    hasAudio = false,
                                    engineType = DownloadEngineType.DIRECT_HTTP,
                                    streamKind = StreamKind.THUMBNAIL_ONLY
                                )
                            ),
                            extractionNote = "Video dan audio tidak tersedia dari server; hanya thumbnail yang dapat diambil.",
                            extractionEngineLabel = "yt-dlp",
                            isThumbnailOnly = true
                        )
                    )
                } else {
                    PluginExtractionOutcome.Failure(
                        errorCode = res.errorCode,
                        message = res.message,
                        thumbnailUrl = res.thumbnailUrl,
                        title = res.title,
                        stopFallback = true
                    )
                }
            }
        }
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? =
        (extractWithOutcome(url) as? PluginExtractionOutcome.Success)?.mediaInfo
}

/**
 * Primary yt-dlp extractor for supported social media platforms (TikTok, Instagram, Facebook, X, Reddit, Vimeo, Dailymotion, Pinterest, etc.).
 * Falls back cleanly to specialized platform plugins only when non-fatal extraction errors occur.
 */
class YtDlpSocialExtractorPlugin(
    private val context: Context,
    private val ytDlpEngineManager: YtDlpEngineManager
) : ExtractorPlugin {

    private val supportedHosts = listOf(
        "tiktok.com", "instagram.com", "instagr.am",
        "facebook.com", "fb.watch", "fb.com",
        "x.com", "twitter.com", "fxtwitter.com", "vxtwitter.com",
        "reddit.com", "redd.it", "vimeo.com",
        "dailymotion.com", "dai.ly", "pinterest.", "pin.it",
        "soundcloud.com", "twitch.tv", "bilibili.com", "b23.tv",
        "threads.net"
    )

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return supportedHosts.any { it in host }
    }

    override suspend fun extractWithOutcome(url: String): PluginExtractionOutcome {
        return when (val res = ytDlpEngineManager.extractMetadata(context, url)) {
            is YtDlpMetadataResult.Success -> PluginExtractionOutcome.Success(res.mediaInfo)
            is YtDlpMetadataResult.Failure -> {
                val hardStop = res.errorCode == ExtractionErrorCode.DRM_PROTECTED ||
                    res.errorCode == ExtractionErrorCode.LOGIN_REQUIRED
                PluginExtractionOutcome.Failure(
                    errorCode = res.errorCode,
                    message = res.message,
                    thumbnailUrl = res.thumbnailUrl,
                    title = res.title,
                    stopFallback = hardStop
                )
            }
        }
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? =
        (extractWithOutcome(url) as? PluginExtractionOutcome.Success)?.mediaInfo
}

/**
 * Fallback TikTok extractor (TikWM JSON API with strict validation and timeout).
 */
class TikTokExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()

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
            client.newCall(apiReq).execute().use { resp ->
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
        val headers = mapOf("Referer" to "https://www.tiktok.com/")

        data.optString("hdplay").takeIf { it.startsWith("http") }?.let { hdUrl ->
            options.add(
                MediaQualityOption(
                    id = "tt_hd",
                    label = "Video HD Tanpa Watermark",
                    qualityTag = "1080p",
                    videoQuality = "1080p",
                    audioQuality = "AAC",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = data.optLong("hd_size").takeIf { it > 0L } ?: 14_000_000L,
                    streamUrl = hdUrl,
                    mediaType = MediaType.VIDEO,
                    engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                    headers = headers
                )
            )
        }

        data.optString("play").takeIf { it.startsWith("http") }?.let { sdUrl ->
            options.add(
                MediaQualityOption(
                    id = "tt_sd",
                    label = "Video Tanpa Watermark",
                    qualityTag = "720p",
                    videoQuality = "720p",
                    audioQuality = "AAC",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = data.optLong("size").takeIf { it > 0L } ?: 8_000_000L,
                    streamUrl = sdUrl,
                    mediaType = MediaType.VIDEO,
                    engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                    headers = headers
                )
            )
        }

        data.optString("wmplay").takeIf { it.startsWith("http") }?.let { wmUrl ->
            options.add(
                MediaQualityOption(
                    id = "tt_wm",
                    label = "Video Asli (Watermark)",
                    qualityTag = "480p",
                    videoQuality = "480p",
                    audioQuality = "AAC",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = data.optLong("wm_size").takeIf { it > 0L } ?: 7_000_000L,
                    streamUrl = wmUrl,
                    mediaType = MediaType.VIDEO,
                    engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                    headers = headers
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
                            mediaType = MediaType.IMAGE,
                            hasAudio = false,
                            engineType = DownloadEngineType.DIRECT_HTTP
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
                    audioQuality = "MP3 320kbps",
                    formatExtension = "mp3",
                    mimeType = "audio/mpeg",
                    estimatedSizeBytes = 2_800_000L,
                    streamUrl = musicUrl,
                    mediaType = MediaType.AUDIO,
                    engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                    headers = headers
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
            options = options,
            extractionEngineLabel = "TikTok Fallback Extractor"
        )
    }
}

/**
 * Fallback X / Twitter extractor via FxTwitter JSON API.
 */
class TwitterXExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()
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
            client.newCall(req).execute().use { resp ->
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
        val headers = mapOf("Referer" to "https://x.com/")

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
                                videoQuality = quality,
                                audioQuality = "AAC",
                                formatExtension = "mp4",
                                mimeType = "video/mp4",
                                estimatedSizeBytes = if (bitrate > 0L) (bitrate * 15L) / 8L else 9_000_000L,
                                streamUrl = vUrl,
                                mediaType = MediaType.VIDEO,
                                engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                                headers = headers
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
                                videoQuality = "720p",
                                audioQuality = "AAC",
                                formatExtension = "mp4",
                                mimeType = "video/mp4",
                                estimatedSizeBytes = 10_000_000L,
                                streamUrl = vUrl,
                                mediaType = MediaType.VIDEO,
                                engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                                headers = headers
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
                        mediaType = MediaType.IMAGE,
                        hasAudio = false,
                        engineType = DownloadEngineType.DIRECT_HTTP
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
            options = options,
            extractionEngineLabel = "X / Twitter Fallback"
        )
    }
}

/**
 * Fallback Reddit extractor via Reddit's .json endpoint.
 */
class RedditExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()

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
            client.newCall(req).execute().use { resp ->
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
                val baseDir = fallbackUrl.substringBeforeLast("/")
                val audioUrl = "$baseDir/DASH_AUDIO_128.mp4"

                options.add(
                    MediaQualityOption(
                        id = "reddit_vid_merged",
                        label = "Video Reddit (${height}p • Dengan Audio)",
                        qualityTag = "${height}p",
                        videoQuality = "${height}p",
                        audioQuality = "128kbps AAC",
                        formatExtension = "mp4",
                        mimeType = "video/mp4",
                        estimatedSizeBytes = (duration * 680_000L).coerceAtLeast(2_000_000L),
                        streamUrl = fallbackUrl,
                        audioStreamUrl = audioUrl,
                        mediaType = MediaType.VIDEO,
                        hasAudio = true,
                        engineType = DownloadEngineType.DIRECT_HTTP,
                        requiresMerge = true,
                        streamKind = StreamKind.SEPARATE_AV
                    )
                )
                options.add(
                    MediaQualityOption(
                        id = "reddit_vid_only",
                        label = "Video Reddit (${height}p • Tanpa Audio)",
                        qualityTag = "${height}p",
                        videoQuality = "${height}p",
                        audioQuality = "Tanpa Audio",
                        formatExtension = "mp4",
                        mimeType = "video/mp4",
                        estimatedSizeBytes = (duration * 650_000L).coerceAtLeast(2_000_000L),
                        streamUrl = fallbackUrl,
                        mediaType = MediaType.VIDEO,
                        hasAudio = false,
                        engineType = DownloadEngineType.DIRECT_HTTP
                    )
                )
                options.add(
                    MediaQualityOption(
                        id = "reddit_audio",
                        label = "Audio Reddit (M4A)",
                        qualityTag = "128kbps",
                        audioQuality = "128kbps AAC",
                        formatExtension = "m4a",
                        mimeType = "audio/mp4",
                        estimatedSizeBytes = (duration * 16_000L).coerceAtLeast(300_000L),
                        streamUrl = audioUrl,
                        mediaType = MediaType.AUDIO,
                        engineType = DownloadEngineType.DIRECT_HTTP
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
                            mediaType = MediaType.IMAGE,
                            hasAudio = false,
                            engineType = DownloadEngineType.DIRECT_HTTP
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
            options = options,
            extractionEngineLabel = "Reddit JSON Extractor"
        )
    }
}

/**
 * Fallback Vimeo extractor via player config JSON.
 */
class VimeoExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()
    private val vimeoIdPattern = Pattern.compile("""vimeo\.com/(?:video/)?(\d+)""", Pattern.CASE_INSENSITIVE)

    override fun supports(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return "vimeo.com" in host
    }

    override suspend fun extract(url: String): ExtractedMediaInfo? {
        val matcher = vimeoIdPattern.matcher(url)
        val id = if (matcher.find()) matcher.group(1) else return null

        val req = Request.Builder()
            .url("https://player.vimeo.com/video/$id/config")
            .header("User-Agent", MOBILE_CHROME_UA)
            .header("Referer", "https://vimeo.com/")
            .get()
            .build()

        val json = runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()?.let { JSONObject(it) }
            }
        }.getOrNull() ?: return null

        val videoObj = json.optJSONObject("video")
        val title = videoObj?.optString("title")?.takeIf { it.isNotBlank() } ?: "Video Vimeo"
        val duration = videoObj?.optInt("duration")?.takeIf { it > 0 }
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
                    videoQuality = quality,
                    audioQuality = "AAC",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = 16_000_000L,
                    streamUrl = streamUrl,
                    mediaType = MediaType.VIDEO,
                    engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                    headers = mapOf("Referer" to "https://vimeo.com/")
                )
            )
        }
        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "Vimeo",
            title = title,
            thumbnailUrl = thumb,
            durationSeconds = duration,
            options = options,
            extractionEngineLabel = "Vimeo Config Fallback"
        )
    }
}

/**
 * Fallback Instagram extractor (Reels/Posts/IGTV embed metadata).
 */
class InstagramExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()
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
                client.newCall(req).execute().use { resp ->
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
        val headers = mapOf("Referer" to "https://www.instagram.com/")

        videoUrls.forEachIndexed { idx, vUrl ->
            options.add(
                MediaQualityOption(
                    id = "ig_vid_$idx",
                    label = if (idx == 0) "Video Instagram HD (MP4)" else "Video Instagram Alternatif #${idx + 1}",
                    qualityTag = if (idx == 0) "1080p" else "720p",
                    videoQuality = if (idx == 0) "1080p" else "720p",
                    audioQuality = "AAC",
                    formatExtension = "mp4",
                    mimeType = "video/mp4",
                    estimatedSizeBytes = 12_000_000L,
                    streamUrl = vUrl,
                    mediaType = MediaType.VIDEO,
                    engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                    headers = headers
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
                    mediaType = MediaType.IMAGE,
                    hasAudio = false,
                    engineType = DownloadEngineType.DIRECT_HTTP
                )
            )
        }

        if (options.isEmpty()) return null

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = "Instagram",
            title = title ?: "Post Instagram ($shortcode)",
            thumbnailUrl = imageUrls.firstOrNull(),
            options = options,
            extractionEngineLabel = "Instagram Embed Fallback",
            isThumbnailOnly = videoUrls.isEmpty()
        )
    }
}

/**
 * Fallback Facebook extractor.
 */
class FacebookExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()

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
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return null

        val options = mutableListOf<MediaQualityOption>()
        val seen = hashSetOf<String>()
        val headers = mapOf("Referer" to "https://www.facebook.com/")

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
                        videoQuality = quality,
                        audioQuality = "AAC",
                        formatExtension = "mp4",
                        mimeType = "video/mp4",
                        estimatedSizeBytes = if (quality == "1080p") 18_000_000L else 9_000_000L,
                        streamUrl = clean,
                        mediaType = MediaType.VIDEO,
                        engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                        headers = headers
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
            options = options,
            extractionEngineLabel = "Facebook HTML Fallback"
        )
    }
}

/**
 * Fallback Pinterest extractor.
 */
class PinterestExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()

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
            client.newCall(req).execute().use { resp ->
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
                        videoQuality = "720p",
                        audioQuality = "AAC",
                        formatExtension = "mp4",
                        mimeType = "video/mp4",
                        estimatedSizeBytes = 7_500_000L,
                        streamUrl = vUrl,
                        mediaType = MediaType.VIDEO,
                        engineType = DownloadEngineType.DIRECT_HTTP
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
                        mediaType = MediaType.IMAGE,
                        hasAudio = false,
                        engineType = DownloadEngineType.DIRECT_HTTP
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
            options = options,
            extractionEngineLabel = "Pinterest Extractor"
        )
    }
}

/**
 * Fallback Dailymotion extractor.
 */
class DailymotionExtractorPlugin(
    okHttpClient: OkHttpClient
) : ExtractorPlugin {

    private val client = okHttpClient.withExtractorTimeout()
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
            client.newCall(req).execute().use { resp ->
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
                            videoQuality = labelTag,
                            audioQuality = "AAC",
                            formatExtension = "mp4",
                            mimeType = "video/mp4",
                            estimatedSizeBytes = 14_000_000L,
                            streamUrl = streamUrl,
                            mediaType = MediaType.VIDEO,
                            engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                            headers = mapOf("Referer" to "https://www.dailymotion.com/")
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
            options = options,
            extractionEngineLabel = "Dailymotion Metadata Fallback"
        )
    }
}
