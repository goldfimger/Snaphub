package com.example.data.extractor

import android.webkit.MimeTypeMap
import com.example.domain.model.DetectedDomMedia
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.ExtractionResult
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.regex.Pattern

/**
 * Modular interface for media URL extraction.
 * Plug in custom backend extractors or open-source parsers (e.g., youtubedl-android)
 * by registering an [ExtractorPlugin] or swapping the repository implementation.
 */
interface MediaExtractorRepository {
    suspend fun extractMedia(
        url: String,
        domHints: List<DetectedDomMedia> = emptyList(),
        pageTitleHint: String? = null
    ): ExtractionResult

    fun extractUrlFromSharedText(rawText: String): String?
}

/**
 * Extension hook for external extractor engines such as `youtubedl-android`
 * (`YoutubeDL.getInstance().getInfo(url)`) or a dedicated extractor API service.
 */
interface ExtractorPlugin {
    fun supports(url: String): Boolean
    suspend fun extract(url: String): ExtractedMediaInfo?
}

class DefaultMediaExtractorRepository(
    private val okHttpClient: OkHttpClient,
    private val plugins: List<ExtractorPlugin> = emptyList()
) : MediaExtractorRepository {

    companion object {
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        private val URL_REGEX = Pattern.compile(
            """https?://[^\s<>"'\]\)]+""",
            Pattern.CASE_INSENSITIVE
        )

        private val OG_META_REGEX = Pattern.compile(
            """<meta[^>]+(?:property|name)=["']([^"']+)["'][^>]+content=["']([^"']+)["'][^>]*>""",
            Pattern.CASE_INSENSITIVE
        )

        private val OG_META_REV_REGEX = Pattern.compile(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']([^"']+)["'][^>]*>""",
            Pattern.CASE_INSENSITIVE
        )

        private val TITLE_REGEX = Pattern.compile(
            """<title[^>]*>(.*?)</title>""",
            Pattern.CASE_INSENSITIVE or Pattern.DOTALL
        )

        private val VIDEO_SRC_REGEX = Pattern.compile(
            """<(?:video|source)[^>]+(?:src|data-src)=["']([^"']+)["']""",
            Pattern.CASE_INSENSITIVE
        )

        private val AUDIO_SRC_REGEX = Pattern.compile(
            """<audio[^>]+(?:src|data-src)=["']([^"']+)["']""",
            Pattern.CASE_INSENSITIVE
        )

        private val JSON_MEDIA_FIELD_REGEX = Pattern.compile(
            """"(?:contentUrl|video_url|playAddr|downloadAddr|playable_url|playable_url_quality_hd|sd_src|hd_src|mp4|audio_url)"\s*:\s*"(https?:[^"]+)"""",
            Pattern.CASE_INSENSITIVE
        )

        private val DIRECT_MEDIA_REGEX = Pattern.compile(
            """https?:(?:\\/|/)+[^\s"'<>\\]+?\.(?:mp4|webm|mov|mp3|m4a|ogg|wav|jpg|jpeg|png|webp)(?:\?[^\s"'<>\\]*)?""",
            Pattern.CASE_INSENSITIVE
        )
    }

    override fun extractUrlFromSharedText(rawText: String): String? {
        val matcher = URL_REGEX.matcher(rawText.trim())
        return if (matcher.find()) matcher.group() else null
    }

    override suspend fun extractMedia(
        url: String,
        domHints: List<DetectedDomMedia>,
        pageTitleHint: String?
    ): ExtractionResult = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeUrl(url)
            ?: return@withContext ExtractionResult.Error(url, "URL tidak valid. Pastikan dimulai dengan http:// atau https://")

        // 1. Check modular external extractor plugins first (and merge any live WebView DOM/network hints)
        for (plugin in plugins) {
            if (plugin.supports(normalizedUrl)) {
                val pluginResult = runCatching { plugin.extract(normalizedUrl) }.getOrNull()
                if (pluginResult != null) {
                    if (domHints.isEmpty()) {
                        return@withContext ExtractionResult.Success(pluginResult)
                    }
                    val existingUrls = pluginResult.options.map { it.streamUrl }.toHashSet()
                    val extraDomOptions = domHints.mapIndexedNotNull { idx, hint ->
                        val cleanUrl = if (hint.url.startsWith("data:")) hint.url
                        else resolveRelativeUrl(normalizedUrl, hint.url) ?: return@mapIndexedNotNull null
                        if (!existingUrls.add(cleanUrl)) return@mapIndexedNotNull null
                        val ext = guessExtension(cleanUrl, hint.mimeType, hint.mediaType)
                        MediaQualityOption(
                            id = "dom_merge_${idx}_${UUID.randomUUID().toString().take(6)}",
                            label = hint.label.ifBlank { "${hint.mediaType.displayLabel} Live Stream" },
                            qualityTag = when (hint.mediaType) {
                                MediaType.VIDEO -> "Live HD"
                                MediaType.IMAGE -> "HD"
                                MediaType.AUDIO -> "Audio"
                            },
                            formatExtension = ext,
                            mimeType = hint.mimeType,
                            estimatedSizeBytes = defaultEstimatedSize(hint.mediaType, idx),
                            streamUrl = cleanUrl,
                            mediaType = hint.mediaType,
                            hasAudio = true,
                            isDirectStream = true
                        )
                    }
                    val mergedOptions = (pluginResult.options + extraDomOptions).sortedBy {
                        when (it.mediaType) {
                            MediaType.VIDEO -> 0
                            MediaType.AUDIO -> 1
                            MediaType.IMAGE -> 2
                        }
                    }
                    val hasVideoOrAudio = mergedOptions.any {
                        it.mediaType == MediaType.VIDEO || it.mediaType == MediaType.AUDIO
                    }
                    return@withContext ExtractionResult.Success(
                        pluginResult.copy(
                            options = mergedOptions,
                            extractionNote = if (hasVideoOrAudio) null else pluginResult.extractionNote
                        )
                    )
                }
            }
        }

        val platform = detectPlatform(normalizedUrl)

        // 2. Inspect URL via HTTP GET to determine direct media vs HTML page
        val probe = probeRemoteUrl(normalizedUrl)
        if (probe != null && probe.isDirectMedia) {
            val directInfo = buildDirectMediaInfo(
                url = probe.finalUrl,
                platform = platform,
                contentType = probe.contentType,
                contentLength = probe.contentLength,
                titleHint = pageTitleHint
            )
            return@withContext ExtractionResult.Success(directInfo)
        }

        // 3. Parse HTML metadata, JSON fields & embedded streams
        val html = probe?.bodySnippet
        val metaMap = if (!html.isNullOrBlank()) parseMetaTags(html) else emptyMap()

        // Try oEmbed metadata enrichment for major social platforms if HTML meta is sparse
        val oEmbedMeta = if (metaMap["og:title"].isNullOrBlank() || metaMap["og:image"].isNullOrBlank()) {
            fetchOEmbedMetadata(normalizedUrl, platform)
        } else {
            null
        }

        val parsedTitle = metaMap["og:title"]
            ?: metaMap["twitter:title"]
            ?: oEmbedMeta?.title
            ?: html?.let { extractHtmlTitle(it) }
            ?: pageTitleHint
            ?: defaultTitleForPlatform(platform, normalizedUrl)

        val thumbnail = resolveRelativeUrl(
            normalizedUrl,
            metaMap["og:image"]
                ?: metaMap["og:image:secure_url"]
                ?: metaMap["og:image:url"]
                ?: metaMap["twitter:image"]
                ?: oEmbedMeta?.thumbnailUrl
        )
        val author = metaMap["og:site_name"] ?: metaMap["author"] ?: oEmbedMeta?.author

        val discoveredOptions = mutableListOf<MediaQualityOption>()
        val seenUrls = hashSetOf<String>()

        fun addOption(option: MediaQualityOption) {
            if (seenUrls.add("${option.streamUrl}|${option.mediaType}")) {
                discoveredOptions.add(option)
            }
        }

        // 3a. Live DOM/Network captured streams from WebView (highest reliability for JS sites!)
        domHints.forEachIndexed { index, hint ->
            val cleanUrl = if (hint.url.startsWith("data:")) {
                hint.url
            } else {
                resolveRelativeUrl(normalizedUrl, hint.url) ?: return@forEachIndexed
            }
            val ext = guessExtension(cleanUrl, hint.mimeType, hint.mediaType)
            val estSize = if (index < 4 && cleanUrl.startsWith("http")) {
                probeContentLength(cleanUrl, normalizedUrl) ?: defaultEstimatedSize(hint.mediaType, index)
            } else {
                defaultEstimatedSize(hint.mediaType, index)
            }
            addOption(
                MediaQualityOption(
                    id = "dom_${index}_${UUID.randomUUID().toString().take(6)}",
                    label = hint.label.ifBlank { "${hint.mediaType.displayLabel} Terdeteksi #${index + 1}" },
                    qualityTag = when (hint.mediaType) {
                        MediaType.VIDEO -> if (index == 0) "1080p / HD" else "720p"
                        MediaType.IMAGE -> "HD"
                        MediaType.AUDIO -> "320kbps"
                    },
                    formatExtension = ext,
                    mimeType = hint.mimeType,
                    estimatedSizeBytes = estSize,
                    streamUrl = cleanUrl,
                    mediaType = hint.mediaType,
                    hasAudio = true,
                    isDirectStream = true
                )
            )
        }

        // 3b. OpenGraph & Twitter video/audio tags
        listOfNotNull(
            metaMap["og:video:secure_url"],
            metaMap["og:video:url"],
            metaMap["og:video"],
            metaMap["twitter:player:stream"]
        ).forEachIndexed { idx, rawVideoUrl ->
            val resolved = resolveRelativeUrl(normalizedUrl, rawVideoUrl) ?: return@forEachIndexed
            val size = probeContentLength(resolved, normalizedUrl) ?: (18_500_000L / (idx + 1))
            val ext = guessExtension(resolved, "video/mp4", MediaType.VIDEO)
            addOption(
                MediaQualityOption(
                    id = "og_vid_$idx",
                    label = if (idx == 0) "Video HD (OpenGraph)" else "Video Alternatif #${idx + 1}",
                    qualityTag = if (idx == 0) "720p" else "480p",
                    formatExtension = ext,
                    mimeType = defaultMimeForExtension(ext, MediaType.VIDEO),
                    estimatedSizeBytes = size,
                    streamUrl = resolved,
                    mediaType = MediaType.VIDEO,
                    isDirectStream = true
                )
            )
        }

        listOfNotNull(
            metaMap["og:audio:secure_url"],
            metaMap["og:audio"]
        ).forEachIndexed { idx, rawAudioUrl ->
            val resolved = resolveRelativeUrl(normalizedUrl, rawAudioUrl) ?: return@forEachIndexed
            val ext = guessExtension(resolved, "audio/mpeg", MediaType.AUDIO)
            val size = probeContentLength(resolved, normalizedUrl) ?: 4_500_000L
            addOption(
                MediaQualityOption(
                    id = "og_aud_$idx",
                    label = "Audio Stream (${ext.uppercase()})",
                    qualityTag = "320kbps",
                    formatExtension = ext,
                    mimeType = defaultMimeForExtension(ext, MediaType.AUDIO),
                    estimatedSizeBytes = size,
                    streamUrl = resolved,
                    mediaType = MediaType.AUDIO,
                    isDirectStream = true
                )
            )
        }

        // 3c. Embedded HTML <video>/<audio>, JSON fields, and direct media URLs
        if (!html.isNullOrBlank()) {
            extractRegexMatches(JSON_MEDIA_FIELD_REGEX, html).take(8).forEachIndexed { idx, rawJsonUrl ->
                val unescaped = unescapeJsonUrl(rawJsonUrl)
                val resolved = resolveRelativeUrl(normalizedUrl, unescaped) ?: return@forEachIndexed
                val type = classifyMediaUrl(resolved)
                val ext = guessExtension(resolved, defaultMimeForType(type), type)
                val size = if (idx < 2) probeContentLength(resolved, normalizedUrl) ?: defaultEstimatedSize(type, idx)
                else defaultEstimatedSize(type, idx)
                addOption(
                    MediaQualityOption(
                        id = "json_media_$idx",
                        label = when (type) {
                            MediaType.VIDEO -> "Video Sumber HD (${ext.uppercase()})"
                            MediaType.IMAGE -> "Gambar Resolusi Tinggi"
                            MediaType.AUDIO -> "Audio Asli (${ext.uppercase()})"
                        },
                        qualityTag = when (type) {
                            MediaType.VIDEO -> if (idx == 0) "1080p" else "720p"
                            MediaType.IMAGE -> "HD"
                            MediaType.AUDIO -> "320kbps"
                        },
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, type),
                        estimatedSizeBytes = size,
                        streamUrl = resolved,
                        mediaType = type,
                        isDirectStream = true
                    )
                )
            }

            extractRegexMatches(VIDEO_SRC_REGEX, html).take(6).forEachIndexed { idx, rawSrc ->
                val resolved = resolveRelativeUrl(normalizedUrl, rawSrc) ?: return@forEachIndexed
                val ext = guessExtension(resolved, "video/mp4", MediaType.VIDEO)
                val size = probeContentLength(resolved, normalizedUrl) ?: (22_000_000L - idx * 3_000_000L).coerceAtLeast(2_000_000L)
                addOption(
                    MediaQualityOption(
                        id = "html_vid_$idx",
                        label = "Video Halaman (${ext.uppercase()})",
                        qualityTag = if (idx == 0) "1080p" else "720p",
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, MediaType.VIDEO),
                        estimatedSizeBytes = size,
                        streamUrl = resolved,
                        mediaType = MediaType.VIDEO,
                        isDirectStream = true
                    )
                )
            }

            extractRegexMatches(AUDIO_SRC_REGEX, html).take(4).forEachIndexed { idx, rawSrc ->
                val resolved = resolveRelativeUrl(normalizedUrl, rawSrc) ?: return@forEachIndexed
                val ext = guessExtension(resolved, "audio/mpeg", MediaType.AUDIO)
                val size = probeContentLength(resolved, normalizedUrl) ?: 4_200_000L
                addOption(
                    MediaQualityOption(
                        id = "html_aud_$idx",
                        label = "Audio Asli (${ext.uppercase()})",
                        qualityTag = "320kbps",
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, MediaType.AUDIO),
                        estimatedSizeBytes = size,
                        streamUrl = resolved,
                        mediaType = MediaType.AUDIO,
                        isDirectStream = true
                    )
                )
            }

            extractRegexMatches(DIRECT_MEDIA_REGEX, html).take(8).forEachIndexed { idx, rawUrl ->
                val clean = unescapeJsonUrl(rawUrl)
                val type = classifyMediaUrl(clean)
                val ext = guessExtension(clean, defaultMimeForType(type), type)
                val size = if (idx < 2) probeContentLength(clean, normalizedUrl) ?: defaultEstimatedSize(type, idx)
                else defaultEstimatedSize(type, idx)
                addOption(
                    MediaQualityOption(
                        id = "inline_${type.name}_$idx",
                        label = when (type) {
                            MediaType.VIDEO -> "Video Stream (${ext.uppercase()})"
                            MediaType.IMAGE -> "Gambar HD (${ext.uppercase()})"
                            MediaType.AUDIO -> "Audio Stream (${ext.uppercase()})"
                        },
                        qualityTag = when (type) {
                            MediaType.VIDEO -> "720p"
                            MediaType.IMAGE -> "HD"
                            MediaType.AUDIO -> "192kbps"
                        },
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, type),
                        estimatedSizeBytes = size,
                        streamUrl = clean,
                        mediaType = type,
                        isDirectStream = true
                    )
                )
            }
        }

        // 3d. Thumbnail / OG Image as downloadable HD image option
        if (!thumbnail.isNullOrBlank()) {
            val imgExt = guessExtension(thumbnail, "image/jpeg", MediaType.IMAGE)
            val imgSize = probeContentLength(thumbnail, normalizedUrl) ?: 850_000L
            addOption(
                MediaQualityOption(
                    id = "og_img_hd",
                    label = "Gambar Sampul HD",
                    qualityTag = "HD",
                    formatExtension = imgExt,
                    mimeType = defaultMimeForExtension(imgExt, MediaType.IMAGE),
                    estimatedSizeBytes = imgSize,
                    streamUrl = thumbnail,
                    mediaType = MediaType.IMAGE,
                    isDirectStream = true
                )
            )
        }

        val note = if (discoveredOptions.isEmpty()) {
            "Situs $platform memuat stream secara dinamis via JavaScript. Buka halaman di tab Browser dan tekan Pindai Media setelah pemutar termuat."
        } else {
            null
        }

        if (discoveredOptions.isEmpty() && probe == null && oEmbedMeta == null) {
            return@withContext ExtractionResult.Error(
                normalizedUrl,
                "Gagal terhubung ke server ($platform). Periksa koneksi internet atau buka tautan lewat tab Browser."
            )
        }

        // Prioritize Video, then Audio, then Image
        val sortedOptions = discoveredOptions.sortedBy {
            when (it.mediaType) {
                MediaType.VIDEO -> 0
                MediaType.AUDIO -> 1
                MediaType.IMAGE -> 2
            }
        }

        ExtractionResult.Success(
            ExtractedMediaInfo(
                sourceUrl = normalizedUrl,
                platformName = platform,
                title = parsedTitle,
                author = author,
                thumbnailUrl = thumbnail,
                options = sortedOptions,
                extractionNote = note
            )
        )
    }

    private data class OEmbedMeta(
        val title: String?,
        val author: String?,
        val thumbnailUrl: String?
    )

    private fun fetchOEmbedMetadata(url: String, platform: String): OEmbedMeta? {
        val encoded = runCatching { URLEncoder.encode(url, "UTF-8") }.getOrNull() ?: return null
        val endpoint = when (platform) {
            "YouTube" -> "https://www.youtube.com/oembed?url=$encoded&format=json"
            "TikTok" -> "https://www.tiktok.com/oembed?url=$encoded"
            "Vimeo" -> "https://vimeo.com/api/oembed.json?url=$encoded"
            else -> return null
        }
        val req = Request.Builder()
            .url(endpoint)
            .header("User-Agent", BROWSER_USER_AGENT)
            .get()
            .build()
        return runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                OEmbedMeta(
                    title = json.optString("title").takeIf { it.isNotBlank() },
                    author = json.optString("author_name").takeIf { it.isNotBlank() },
                    thumbnailUrl = json.optString("thumbnail_url").takeIf { it.isNotBlank() }
                )
            }
        }.getOrNull()
    }

    private data class ProbeResult(
        val finalUrl: String,
        val contentType: String,
        val contentLength: Long?,
        val isDirectMedia: Boolean,
        val bodySnippet: String?
    )

    private fun probeRemoteUrl(url: String): ProbeResult? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Referer", url)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,video/*,image/*,audio/*,*/*;q=0.8")
            .get()
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    return@use null
                }
                val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                val contentLength = response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
                val finalUrl = response.request.url.toString()
                val isDirect = contentType.startsWith("video/") ||
                    contentType.startsWith("image/") ||
                    contentType.startsWith("audio/") ||
                    contentType.contains("application/octet-stream") ||
                    isDirectMediaExtension(finalUrl)

                val bodySnippet = if (!isDirect) {
                    response.body?.source()?.let { source ->
                        source.request(524_288L)
                        source.buffer.clone().readUtf8()
                    }
                } else {
                    null
                }

                ProbeResult(
                    finalUrl = finalUrl,
                    contentType = contentType,
                    contentLength = contentLength,
                    isDirectMedia = isDirect,
                    bodySnippet = bodySnippet
                )
            }
        }.getOrNull()
    }

    private fun probeContentLength(url: String, referer: String): Long? {
        if (!url.startsWith("http")) return null
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Referer", referer)
            .head()
            .build()
        return runCatching {
            okHttpClient.newCall(req).execute().use { resp ->
                resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
            }
        }.getOrNull()
    }

    private fun buildDirectMediaInfo(
        url: String,
        platform: String,
        contentType: String,
        contentLength: Long?,
        titleHint: String?
    ): ExtractedMediaInfo {
        val mediaType = when {
            contentType.startsWith("video/") -> MediaType.VIDEO
            contentType.startsWith("audio/") -> MediaType.AUDIO
            contentType.startsWith("image/") -> MediaType.IMAGE
            else -> classifyMediaUrl(url)
        }
        val ext = guessExtension(url, contentType, mediaType)
        val mime = if (contentType.contains("/")) contentType.substringBefore(";").trim()
        else defaultMimeForExtension(ext, mediaType)
        val fileNameTitle = titleHint?.takeIf { it.isNotBlank() } ?: runCatching {
            URLDecoder.decode(url.substringAfterLast("/").substringBefore("?"), "UTF-8")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Snaphub_${mediaType.displayLabel}"

        val size = contentLength ?: defaultEstimatedSize(mediaType, 0)
        val primaryOption = MediaQualityOption(
            id = "direct_primary",
            label = when (mediaType) {
                MediaType.VIDEO -> "Video Asli (${ext.uppercase()})"
                MediaType.IMAGE -> "Gambar Resolusi Penuh (${ext.uppercase()})"
                MediaType.AUDIO -> "Audio Asli (${ext.uppercase()})"
            },
            qualityTag = when (mediaType) {
                MediaType.VIDEO -> "1080p / Asli"
                MediaType.IMAGE -> "HD Asli"
                MediaType.AUDIO -> "320kbps"
            },
            formatExtension = ext,
            mimeType = mime,
            estimatedSizeBytes = size,
            streamUrl = url,
            mediaType = mediaType,
            isDirectStream = true
        )

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = platform,
            title = fileNameTitle,
            thumbnailUrl = if (mediaType == MediaType.IMAGE) url else null,
            options = listOf(primaryOption)
        )
    }

    private fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val candidate = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else if (trimmed.contains(".") && !trimmed.contains(" ")) {
            "https://$trimmed"
        } else {
            return null
        }
        return runCatching {
            val uri = URI(candidate)
            if (uri.host.isNullOrBlank()) null else candidate
        }.getOrNull()
    }

    private fun detectPlatform(url: String): String {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return when {
            "youtube.com" in host || "youtu.be" in host -> "YouTube"
            "instagram.com" in host -> "Instagram"
            "tiktok.com" in host -> "TikTok"
            "twitter.com" in host || "x.com" in host -> "X / Twitter"
            "facebook.com" in host || "fb.watch" in host -> "Facebook"
            "reddit.com" in host || "redd.it" in host -> "Reddit"
            "pinterest." in host || "pin.it" in host -> "Pinterest"
            "vimeo.com" in host -> "Vimeo"
            "wikimedia.org" in host || "wikipedia.org" in host -> "Wikimedia"
            else -> host.removePrefix("www.").ifBlank { "Web Media" }
        }
    }

    private fun parseMetaTags(html: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        val m1 = OG_META_REGEX.matcher(html)
        while (m1.find()) {
            val key = m1.group(1)?.lowercase()?.trim() ?: continue
            val value = decodeHtmlEntities(m1.group(2)?.trim().orEmpty())
            if (value.isNotBlank() && key !in map) map[key] = value
        }
        val m2 = OG_META_REV_REGEX.matcher(html)
        while (m2.find()) {
            val value = decodeHtmlEntities(m2.group(1)?.trim().orEmpty())
            val key = m2.group(2)?.lowercase()?.trim() ?: continue
            if (value.isNotBlank() && key !in map) map[key] = value
        }
        return map
    }

    private fun extractHtmlTitle(html: String): String? {
        val matcher = TITLE_REGEX.matcher(html)
        return if (matcher.find()) {
            decodeHtmlEntities(matcher.group(1)?.replace(Regex("\\s+"), " ")?.trim().orEmpty())
                .takeIf { it.isNotBlank() }
        } else null
    }

    private fun extractRegexMatches(pattern: Pattern, input: String): List<String> {
        val list = mutableListOf<String>()
        val matcher = pattern.matcher(input)
        while (matcher.find()) {
            val match = if (matcher.groupCount() >= 1) matcher.group(1) else matcher.group()
            if (!match.isNullOrBlank()) list.add(decodeHtmlEntities(match.trim()))
        }
        return list.distinct()
    }

    private fun unescapeJsonUrl(raw: String): String =
        raw.replace("\\u0026", "&")
            .replace("\\u002F", "/")
            .replace("\\/", "/")

    private fun resolveRelativeUrl(baseUrl: String, candidate: String?): String? {
        if (candidate.isNullOrBlank()) return null
        if (candidate.startsWith("data:") || candidate.startsWith("blob:")) return null
        return runCatching {
            URI(baseUrl).resolve(candidate).toString()
        }.getOrNull()
    }

    private fun isDirectMediaExtension(url: String): Boolean {
        val path = url.substringBefore("?").lowercase()
        return path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mov") ||
            path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".ogg") ||
            path.endsWith(".wav") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
            path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".gif")
    }

    private fun classifyMediaUrl(url: String): MediaType {
        val lower = url.substringBefore("?").lowercase()
        return when {
            lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".ogg") ||
                lower.endsWith(".wav") || lower.endsWith(".aac") -> MediaType.AUDIO
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
                lower.endsWith(".webp") || lower.endsWith(".gif") -> MediaType.IMAGE
            else -> MediaType.VIDEO
        }
    }

    private fun guessExtension(url: String, mimeType: String, fallbackType: MediaType): String {
        val cleanPath = url.substringBefore("?").substringBefore("#")
        val pathExt = cleanPath.substringAfterLast('.', "").lowercase()
        if (pathExt in setOf("mp4", "webm", "mov", "mkv", "mp3", "m4a", "ogg", "wav", "jpg", "jpeg", "png", "webp")) {
            return pathExt
        }
        MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType.substringBefore(";").trim())
            ?.takeIf { it.isNotBlank() }?.let { return it }
        return when (fallbackType) {
            MediaType.VIDEO -> "mp4"
            MediaType.IMAGE -> "jpg"
            MediaType.AUDIO -> "mp3"
        }
    }

    private fun defaultMimeForType(type: MediaType): String = when (type) {
        MediaType.VIDEO -> "video/mp4"
        MediaType.IMAGE -> "image/jpeg"
        MediaType.AUDIO -> "audio/mpeg"
    }

    private fun defaultMimeForExtension(ext: String, type: MediaType): String = when (ext.lowercase()) {
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "jpg", "jpeg" -> "image/jpeg"
        else -> defaultMimeForType(type)
    }

    private fun defaultEstimatedSize(type: MediaType, index: Int): Long = when (type) {
        MediaType.VIDEO -> (24_000_000L / (index + 1)).coerceAtLeast(3_500_000L)
        MediaType.IMAGE -> 1_450_000L
        MediaType.AUDIO -> 4_800_000L
    }

    private fun defaultTitleForPlatform(platform: String, url: String): String {
        val slug = runCatching { URI(url).path?.trim('/')?.substringAfterLast('/') }.getOrNull()
        return if (!slug.isNullOrBlank() && slug.length <= 40) "$platform • $slug" else "Media $platform"
    }

    private fun decodeHtmlEntities(text: String): String =
        text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
}
