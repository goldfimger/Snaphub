package com.example.data.extractor

import android.webkit.MimeTypeMap
import com.example.domain.model.DetectedDomMedia
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.ExtractionErrorCode
import com.example.domain.model.ExtractionResult
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import com.example.domain.model.StreamKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Modular interface for media URL extraction.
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
 * Extension hook for extractor engines (yt-dlp or platform fallback parsers).
 */
interface ExtractorPlugin {
    fun supports(url: String): Boolean
    suspend fun extract(url: String): ExtractedMediaInfo?
    suspend fun extractWithOutcome(url: String): PluginExtractionOutcome {
        val info = extract(url)
        return if (info != null) PluginExtractionOutcome.Success(info) else PluginExtractionOutcome.NotHandled
    }
}

class DefaultMediaExtractorRepository(
    okHttpClient: OkHttpClient,
    private val plugins: List<ExtractorPlugin> = emptyList()
) : MediaExtractorRepository {

    private val client: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    companion object {
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        private val SHORTENER_HOSTS = setOf(
            "youtu.be", "vt.tiktok.com", "vm.tiktok.com", "fb.watch", "pin.it",
            "t.co", "dai.ly", "instagr.am", "bit.ly", "tinyurl.com", "goo.gl"
        )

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
            """https?:(?:\\/|/)+[^\s"'<>\\]+?\.(?:mp4|webm|mov|m3u8|mpd|mp3|m4a|ogg|wav|jpg|jpeg|png|webp)(?:\?[^\s"'<>\\]*)?""",
            Pattern.CASE_INSENSITIVE
        )

        fun sanitizeAndValidateHttpUrl(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim().trimEnd('.', ',', ';', ')', ']', '"', '\'')
            val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase(Locale.US) ?: return null
            if (host.isBlank() || "." !in host) return null
            return cleaned
        }
    }

    override fun extractUrlFromSharedText(rawText: String): String? {
        val matcher = URL_REGEX.matcher(rawText.trim())
        while (matcher.find()) {
            val candidate = sanitizeAndValidateHttpUrl(matcher.group())
            if (candidate != null) return candidate
        }
        return null
    }

    override suspend fun extractMedia(
        url: String,
        domHints: List<DetectedDomMedia>,
        pageTitleHint: String?
    ): ExtractionResult = withContext(Dispatchers.IO) {
        val normalizedInput = normalizeUrl(url)
            ?: return@withContext ExtractionResult.Error(
                url = url,
                message = "URL tidak valid atau memakai skema berbahaya. Hanya tautan http:// atau https:// yang diizinkan.",
                errorCode = ExtractionErrorCode.UNSUPPORTED_PLATFORM,
                canRetry = false
            )

        // Safely unwrap shortener redirects (max 5 hops, http/https only)
        val normalizedUrl = resolveShortUrlSafely(normalizedInput)
        val platform = detectPlatform(normalizedUrl)

        // If Browser scanner explicitly detected DRM on this page without any clear unprotected direct stream
        val hasDrmDomSignal = domHints.any { it.isDrmProtected }

        // 1. Direct media URL check (MP4, WebM, MP3, M4A, JPG, PNG, HLS/DASH)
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

        // 2. Run modular plugins (YouTube/yt-dlp first, then social yt-dlp, then custom fallbacks)
        var lastPluginFailure: PluginExtractionOutcome.Failure? = null
        for (plugin in plugins) {
            if (plugin.supports(normalizedUrl)) {
                when (val outcome = runCatching { plugin.extractWithOutcome(normalizedUrl) }.getOrNull()) {
                    is PluginExtractionOutcome.Success -> {
                        return@withContext ExtractionResult.Success(
                            mergeDomHintsIntoMediaInfo(outcome.mediaInfo, domHints)
                        )
                    }
                    is PluginExtractionOutcome.Failure -> {
                        lastPluginFailure = outcome
                        if (outcome.stopFallback) {
                            // If Browser sniffed unprotected live streams on this page, offer those instead of failing blindly
                            if (outcome.errorCode != ExtractionErrorCode.DRM_PROTECTED &&
                                outcome.errorCode != ExtractionErrorCode.LOGIN_REQUIRED &&
                                domHints.any { !it.isDrmProtected && it.url.startsWith("http") }
                            ) {
                                break
                            }
                            return@withContext ExtractionResult.Error(
                                url = normalizedUrl,
                                message = outcome.message,
                                errorCode = outcome.errorCode,
                                canRetry = outcome.errorCode.retryable
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }

        // 3. Parse HTML metadata, manifests, live Browser DOM/Network streams & OpenGraph
        val html = probe?.bodySnippet
        if (hasDrmDomSignal || (!html.isNullOrBlank() && containsDrmSignature(html))) {
            return@withContext ExtractionResult.Error(
                url = normalizedUrl,
                message = ExtractionErrorCode.DRM_PROTECTED.defaultMessage,
                errorCode = ExtractionErrorCode.DRM_PROTECTED,
                canRetry = false
            )
        }

        val metaMap = if (!html.isNullOrBlank()) parseMetaTags(html) else emptyMap()
        val oEmbedMeta = if (metaMap["og:title"].isNullOrBlank() || metaMap["og:image"].isNullOrBlank()) {
            fetchOEmbedMetadata(normalizedUrl, platform)
        } else {
            null
        }

        val parsedTitle = metaMap["og:title"]
            ?: metaMap["twitter:title"]
            ?: oEmbedMeta?.title
            ?: lastPluginFailure?.title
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
                ?: lastPluginFailure?.thumbnailUrl
        )
        val author = metaMap["og:site_name"] ?: metaMap["author"] ?: oEmbedMeta?.author

        val discoveredOptions = mutableListOf<MediaQualityOption>()
        val seenUrls = hashSetOf<String>()

        fun addOption(option: MediaQualityOption) {
            if (seenUrls.add("${option.streamUrl}|${option.mediaType}|${option.formatExtension}")) {
                discoveredOptions.add(option)
            }
        }

        // 3a. Live DOM/Network captured streams from WebView (skip blob: & DRM URLs)
        domHints.filter { !it.isDrmProtected }.forEachIndexed { index, hint ->
            if (hint.url.startsWith("blob:", ignoreCase = true)) return@forEachIndexed
            val cleanUrl = if (hint.url.startsWith("data:")) {
                hint.url
            } else {
                resolveRelativeUrl(normalizedUrl, hint.url) ?: return@forEachIndexed
            }
            val isManifest = hint.streamKind == StreamKind.HLS_MANIFEST ||
                hint.streamKind == StreamKind.DASH_MANIFEST ||
                ".m3u8" in cleanUrl.lowercase(Locale.US) ||
                ".mpd" in cleanUrl.lowercase(Locale.US)

            val ext = if (isManifest) "mp4" else guessExtension(cleanUrl, hint.mimeType, hint.mediaType)
            val estSize = if (!isManifest && index < 3 && cleanUrl.startsWith("http")) {
                probeContentLength(cleanUrl, normalizedUrl) ?: defaultEstimatedSize(hint.mediaType, index)
            } else {
                defaultEstimatedSize(hint.mediaType, index)
            }
            addOption(
                MediaQualityOption(
                    id = "dom_${index}_${UUID.randomUUID().toString().take(6)}",
                    label = hint.label.ifBlank {
                        if (isManifest) "Stream Manifest (${hint.streamKind.displayLabel})"
                        else "${hint.mediaType.displayLabel} Terdeteksi #${index + 1}"
                    },
                    qualityTag = when {
                        isManifest -> "Adaptive"
                        hint.mediaType == MediaType.VIDEO -> if (index == 0) "HD" else "SD"
                        hint.mediaType == MediaType.IMAGE -> "HD"
                        else -> "Audio"
                    },
                    formatExtension = ext,
                    mimeType = if (isManifest) "video/mp4" else hint.mimeType,
                    estimatedSizeBytes = estSize,
                    streamUrl = if (isManifest) cleanUrl else cleanUrl,
                    mediaType = hint.mediaType,
                    hasAudio = true,
                    isDirectStream = !isManifest,
                    engineType = if (isManifest) DownloadEngineType.YT_DLP else DownloadEngineType.CUSTOM_EXTRACTOR,
                    formatSelector = if (isManifest) "bestvideo+bestaudio/best" else null,
                    requiresMerge = isManifest,
                    streamKind = if (".m3u8" in cleanUrl.lowercase()) StreamKind.HLS_MANIFEST
                    else if (".mpd" in cleanUrl.lowercase()) StreamKind.DASH_MANIFEST
                    else hint.streamKind,
                    headers = mapOf("Referer" to normalizedUrl)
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
            val isManifest = ".m3u8" in resolved.lowercase() || ".mpd" in resolved.lowercase()
            val size = if (isManifest) 18_500_000L else (probeContentLength(resolved, normalizedUrl) ?: (18_500_000L / (idx + 1)))
            val ext = if (isManifest) "mp4" else guessExtension(resolved, "video/mp4", MediaType.VIDEO)
            addOption(
                MediaQualityOption(
                    id = "og_vid_$idx",
                    label = if (isManifest) "Video Manifest (OpenGraph)" else "Video HD (OpenGraph)",
                    qualityTag = if (idx == 0) "720p" else "480p",
                    formatExtension = ext,
                    mimeType = defaultMimeForExtension(ext, MediaType.VIDEO),
                    estimatedSizeBytes = size,
                    streamUrl = resolved,
                    mediaType = MediaType.VIDEO,
                    isDirectStream = !isManifest,
                    engineType = if (isManifest) DownloadEngineType.YT_DLP else DownloadEngineType.CUSTOM_EXTRACTOR,
                    formatSelector = if (isManifest) "best" else null,
                    streamKind = if (".m3u8" in resolved.lowercase()) StreamKind.HLS_MANIFEST
                    else if (".mpd" in resolved.lowercase()) StreamKind.DASH_MANIFEST
                    else StreamKind.DIRECT,
                    headers = mapOf("Referer" to normalizedUrl)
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
                    label = "Audio Stream (${ext.uppercase(Locale.US)})",
                    qualityTag = "192kbps",
                    formatExtension = ext,
                    mimeType = defaultMimeForExtension(ext, MediaType.AUDIO),
                    estimatedSizeBytes = size,
                    streamUrl = resolved,
                    mediaType = MediaType.AUDIO,
                    isDirectStream = true,
                    engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                    headers = mapOf("Referer" to normalizedUrl)
                )
            )
        }

        // 3c. Embedded HTML <video>/<audio>, JSON fields, and direct/manifest media URLs
        if (!html.isNullOrBlank()) {
            extractRegexMatches(JSON_MEDIA_FIELD_REGEX, html).take(8).forEachIndexed { idx, rawJsonUrl ->
                val unescaped = unescapeJsonUrl(rawJsonUrl)
                val resolved = resolveRelativeUrl(normalizedUrl, unescaped) ?: return@forEachIndexed
                val type = classifyMediaUrl(resolved)
                val isManifest = ".m3u8" in resolved.lowercase() || ".mpd" in resolved.lowercase()
                val ext = if (isManifest) "mp4" else guessExtension(resolved, defaultMimeForType(type), type)
                val size = if (!isManifest && idx < 2) probeContentLength(resolved, normalizedUrl) ?: defaultEstimatedSize(type, idx)
                else defaultEstimatedSize(type, idx)
                addOption(
                    MediaQualityOption(
                        id = "json_media_$idx",
                        label = when (type) {
                            MediaType.VIDEO -> "Video Sumber (${ext.uppercase(Locale.US)})"
                            MediaType.IMAGE -> "Gambar Resolusi Tinggi"
                            MediaType.AUDIO -> "Audio Asli (${ext.uppercase(Locale.US)})"
                        },
                        qualityTag = when (type) {
                            MediaType.VIDEO -> if (idx == 0) "HD" else "SD"
                            MediaType.IMAGE -> "HD"
                            MediaType.AUDIO -> "Audio"
                        },
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, type),
                        estimatedSizeBytes = size,
                        streamUrl = resolved,
                        mediaType = type,
                        isDirectStream = !isManifest,
                        engineType = if (isManifest) DownloadEngineType.YT_DLP else DownloadEngineType.CUSTOM_EXTRACTOR,
                        formatSelector = if (isManifest) "best" else null,
                        streamKind = if (".m3u8" in resolved.lowercase()) StreamKind.HLS_MANIFEST
                        else if (".mpd" in resolved.lowercase()) StreamKind.DASH_MANIFEST
                        else StreamKind.DIRECT,
                        headers = mapOf("Referer" to normalizedUrl)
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
                        label = "Video Halaman (${ext.uppercase(Locale.US)})",
                        qualityTag = if (idx == 0) "HD" else "SD",
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, MediaType.VIDEO),
                        estimatedSizeBytes = size,
                        streamUrl = resolved,
                        mediaType = MediaType.VIDEO,
                        isDirectStream = true,
                        engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                        headers = mapOf("Referer" to normalizedUrl)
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
                        label = "Audio Asli (${ext.uppercase(Locale.US)})",
                        qualityTag = "192kbps",
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, MediaType.AUDIO),
                        estimatedSizeBytes = size,
                        streamUrl = resolved,
                        mediaType = MediaType.AUDIO,
                        isDirectStream = true,
                        engineType = DownloadEngineType.CUSTOM_EXTRACTOR,
                        headers = mapOf("Referer" to normalizedUrl)
                    )
                )
            }

            extractRegexMatches(DIRECT_MEDIA_REGEX, html).take(8).forEachIndexed { idx, rawUrl ->
                val clean = unescapeJsonUrl(rawUrl)
                val type = classifyMediaUrl(clean)
                val isManifest = ".m3u8" in clean.lowercase() || ".mpd" in clean.lowercase()
                val ext = if (isManifest) "mp4" else guessExtension(clean, defaultMimeForType(type), type)
                val size = if (!isManifest && idx < 2) probeContentLength(clean, normalizedUrl) ?: defaultEstimatedSize(type, idx)
                else defaultEstimatedSize(type, idx)
                addOption(
                    MediaQualityOption(
                        id = "inline_${type.name}_$idx",
                        label = when {
                            isManifest -> "Stream Manifest (${if (".m3u8" in clean.lowercase()) "HLS" else "DASH"})"
                            type == MediaType.VIDEO -> "Video Stream (${ext.uppercase(Locale.US)})"
                            type == MediaType.IMAGE -> "Gambar HD (${ext.uppercase(Locale.US)})"
                            else -> "Audio Stream (${ext.uppercase(Locale.US)})"
                        },
                        qualityTag = when (type) {
                            MediaType.VIDEO -> if (isManifest) "Adaptive" else "720p"
                            MediaType.IMAGE -> "HD"
                            MediaType.AUDIO -> "192kbps"
                        },
                        formatExtension = ext,
                        mimeType = defaultMimeForExtension(ext, type),
                        estimatedSizeBytes = size,
                        streamUrl = clean,
                        mediaType = type,
                        isDirectStream = !isManifest,
                        engineType = if (isManifest) DownloadEngineType.YT_DLP else DownloadEngineType.DIRECT_HTTP,
                        formatSelector = if (isManifest) "best" else null,
                        streamKind = if (".m3u8" in clean.lowercase()) StreamKind.HLS_MANIFEST
                        else if (".mpd" in clean.lowercase()) StreamKind.DASH_MANIFEST
                        else StreamKind.DIRECT,
                        headers = mapOf("Referer" to normalizedUrl)
                    )
                )
            }
        }

        // 3d. Thumbnail / OG Image strictly under MediaType.IMAGE (never offered as video!)
        val hasPlayableAV = discoveredOptions.any { it.mediaType == MediaType.VIDEO || it.mediaType == MediaType.AUDIO }
        if (!thumbnail.isNullOrBlank()) {
            val imgExt = guessExtension(thumbnail, "image/jpeg", MediaType.IMAGE)
            val imgSize = probeContentLength(thumbnail, normalizedUrl) ?: 450_000L
            addOption(
                MediaQualityOption(
                    id = "og_img_hd",
                    label = if (hasPlayableAV) "Gambar Sampul / Thumbnail" else "Thumbnail (Gambar Saja)",
                    qualityTag = "HD",
                    formatExtension = imgExt,
                    mimeType = defaultMimeForExtension(imgExt, MediaType.IMAGE),
                    estimatedSizeBytes = imgSize,
                    streamUrl = thumbnail,
                    mediaType = MediaType.IMAGE,
                    hasAudio = false,
                    isDirectStream = true,
                    engineType = DownloadEngineType.DIRECT_HTTP,
                    streamKind = if (hasPlayableAV) StreamKind.DIRECT else StreamKind.THUMBNAIL_ONLY
                )
            )
        }

        if (discoveredOptions.isEmpty()) {
            val errCode = lastPluginFailure?.errorCode ?: if (probe == null && oEmbedMeta == null) {
                ExtractionErrorCode.NETWORK_ERROR
            } else {
                ExtractionErrorCode.FORMAT_NOT_FOUND
            }
            val msg = lastPluginFailure?.message ?: when (errCode) {
                ExtractionErrorCode.NETWORK_ERROR ->
                    "Gagal terhubung ke server ($platform). Periksa koneksi internet Anda lalu coba lagi."
                else ->
                    "Tidak ditemukan stream video, audio, atau gambar yang dapat diunduh pada halaman ini."
            }
            return@withContext ExtractionResult.Error(
                url = normalizedUrl,
                message = msg,
                errorCode = errCode,
                canRetry = errCode.retryable
            )
        }

        val sortedOptions = discoveredOptions.sortedBy {
            when (it.mediaType) {
                MediaType.VIDEO -> 0
                MediaType.AUDIO -> 1
                MediaType.IMAGE -> 2
            }
        }

        val thumbnailOnly = !hasPlayableAV && sortedOptions.all { it.mediaType == MediaType.IMAGE }
        val note = if (thumbnailOnly) {
            lastPluginFailure?.message
                ?: "Video atau audio langsung tidak tersedia pada tautan ini. Hanya thumbnail gambar yang berhasil diperoleh."
        } else {
            null
        }

        ExtractionResult.Success(
            ExtractedMediaInfo(
                sourceUrl = normalizedUrl,
                platformName = platform,
                title = parsedTitle,
                author = author,
                thumbnailUrl = thumbnail,
                options = sortedOptions,
                extractionNote = note,
                extractionEngineLabel = if (domHints.isNotEmpty()) "Browser Scanner" else "Snaphub HTML Extractor",
                isThumbnailOnly = thumbnailOnly
            )
        )
    }

    private fun mergeDomHintsIntoMediaInfo(
        pluginInfo: ExtractedMediaInfo,
        domHints: List<DetectedDomMedia>
    ): ExtractedMediaInfo {
        val validHints = domHints.filter {
            !it.isDrmProtected && !it.url.startsWith("blob:", ignoreCase = true)
        }
        if (validHints.isEmpty()) return pluginInfo

        val existingUrls = pluginInfo.options.map { it.streamUrl }.toHashSet()
        val extraDomOptions = validHints.mapIndexedNotNull { idx, hint ->
            val cleanUrl = if (hint.url.startsWith("data:")) hint.url
            else resolveRelativeUrl(pluginInfo.sourceUrl, hint.url) ?: return@mapIndexedNotNull null
            if (!existingUrls.add(cleanUrl)) return@mapIndexedNotNull null
            val isManifest = ".m3u8" in cleanUrl.lowercase() || ".mpd" in cleanUrl.lowercase()
            val ext = if (isManifest) "mp4" else guessExtension(cleanUrl, hint.mimeType, hint.mediaType)
            MediaQualityOption(
                id = "dom_merge_${idx}_${UUID.randomUUID().toString().take(6)}",
                label = hint.label.ifBlank { "${hint.mediaType.displayLabel} Live Stream" },
                qualityTag = when {
                    isManifest -> "Adaptive"
                    hint.mediaType == MediaType.VIDEO -> "Live HD"
                    hint.mediaType == MediaType.IMAGE -> "HD"
                    else -> "Audio"
                },
                formatExtension = ext,
                mimeType = if (isManifest) "video/mp4" else hint.mimeType,
                estimatedSizeBytes = defaultEstimatedSize(hint.mediaType, idx),
                streamUrl = cleanUrl,
                mediaType = hint.mediaType,
                hasAudio = hint.mediaType != MediaType.IMAGE,
                isDirectStream = !isManifest,
                engineType = if (isManifest) DownloadEngineType.YT_DLP else DownloadEngineType.CUSTOM_EXTRACTOR,
                formatSelector = if (isManifest) "best" else null,
                streamKind = if (".m3u8" in cleanUrl.lowercase()) StreamKind.HLS_MANIFEST
                else if (".mpd" in cleanUrl.lowercase()) StreamKind.DASH_MANIFEST
                else hint.streamKind,
                headers = mapOf("Referer" to pluginInfo.sourceUrl)
            )
        }
        if (extraDomOptions.isEmpty()) return pluginInfo

        val mergedOptions = (pluginInfo.options + extraDomOptions).sortedBy {
            when (it.mediaType) {
                MediaType.VIDEO -> 0
                MediaType.AUDIO -> 1
                MediaType.IMAGE -> 2
            }
        }
        val hasVideoOrAudio = mergedOptions.any {
            it.mediaType == MediaType.VIDEO || it.mediaType == MediaType.AUDIO
        }
        return pluginInfo.copy(
            options = mergedOptions,
            extractionNote = if (hasVideoOrAudio) null else pluginInfo.extractionNote,
            isThumbnailOnly = !hasVideoOrAudio
        )
    }

    private fun resolveShortUrlSafely(url: String): String {
        val host = runCatching { URI(url).host?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
        if (SHORTENER_HOSTS.none { it in host }) return url

        var current = url
        val noRedirectClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        repeat(5) {
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", BROWSER_USER_AGENT)
                .head()
                .build()
            val nextUrl = runCatching {
                noRedirectClient.newCall(req).execute().use { resp ->
                    if (resp.isRedirect) {
                        val loc = resp.header("Location") ?: return@use null
                        val resolved = URI(current).resolve(loc).toString()
                        sanitizeAndValidateHttpUrl(resolved)
                    } else {
                        null
                    }
                }
            }.getOrNull() ?: return current
            current = nextUrl
        }
        return current
    }

    private fun containsDrmSignature(html: String): Boolean {
        val lower = html.lowercase(Locale.US)
        return "com.widevine.alpha" in lower ||
            "com.microsoft.playready" in lower ||
            "org.w3.clearkey" in lower ||
            "\"isdrm\":true" in lower
    }

    private data class OEmbedMeta(
        val title: String?,
        val author: String?,
        val thumbnailUrl: String?
    )

    private fun fetchOEmbedMetadata(url: String, platform: String): OEmbedMeta? {
        val encoded = runCatching { URLEncoder.encode(url, "UTF-8") }.getOrNull() ?: return null
        val endpoint = when (platform) {
            "YouTube", "YouTube Shorts" -> "https://www.youtube.com/oembed?url=$encoded&format=json"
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
            client.newCall(req).execute().use { resp ->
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
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    return@use null
                }
                val contentType = response.header("Content-Type")?.lowercase(Locale.US).orEmpty()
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
            client.newCall(req).execute().use { resp ->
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
        val isManifest = ".m3u8" in url.lowercase() || ".mpd" in url.lowercase()
        val primaryOption = MediaQualityOption(
            id = "direct_primary",
            label = when {
                isManifest -> "Stream Manifest (${if (".m3u8" in url.lowercase()) "HLS" else "DASH"})"
                mediaType == MediaType.VIDEO -> "Video Asli (${ext.uppercase(Locale.US)})"
                mediaType == MediaType.IMAGE -> "Gambar Resolusi Penuh (${ext.uppercase(Locale.US)})"
                else -> "Audio Asli (${ext.uppercase(Locale.US)})"
            },
            qualityTag = when {
                isManifest -> "Adaptive"
                mediaType == MediaType.VIDEO -> "Asli / HD"
                mediaType == MediaType.IMAGE -> "HD Asli"
                else -> "Audio Asli"
            },
            formatExtension = if (isManifest) "mp4" else ext,
            mimeType = if (isManifest) "video/mp4" else mime,
            estimatedSizeBytes = size,
            streamUrl = url,
            mediaType = mediaType,
            hasAudio = mediaType != MediaType.IMAGE,
            isDirectStream = !isManifest,
            engineType = if (isManifest) DownloadEngineType.YT_DLP else DownloadEngineType.DIRECT_HTTP,
            formatSelector = if (isManifest) "best" else null,
            streamKind = if (".m3u8" in url.lowercase()) StreamKind.HLS_MANIFEST
            else if (".mpd" in url.lowercase()) StreamKind.DASH_MANIFEST
            else StreamKind.DIRECT
        )

        return ExtractedMediaInfo(
            sourceUrl = url,
            platformName = platform,
            title = fileNameTitle,
            thumbnailUrl = if (mediaType == MediaType.IMAGE) url else null,
            options = listOf(primaryOption),
            extractionEngineLabel = if (isManifest) "Manifest Stream" else "Direct HTTP"
        )
    }

    private fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("file:") || lower.startsWith("content:") ||
            lower.startsWith("javascript:") || lower.startsWith("blob:") ||
            lower.startsWith("data:")
        ) {
            return null
        }
        val candidate = if (lower.startsWith("http://") || lower.startsWith("https://")) {
            trimmed
        } else if (trimmed.contains(".") && !trimmed.contains(" ") && !trimmed.startsWith("/")) {
            "https://$trimmed"
        } else {
            return null
        }
        return sanitizeAndValidateHttpUrl(candidate)
    }

    private fun detectPlatform(url: String): String {
        val host = runCatching { URI(url).host?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
        return when {
            ("youtube.com" in host || "youtu.be" in host) && "/shorts/" in url.lowercase(Locale.US) -> "YouTube Shorts"
            "youtube.com" in host || "youtu.be" in host -> "YouTube"
            "instagram.com" in host || "instagr.am" in host -> "Instagram"
            "tiktok.com" in host -> "TikTok"
            "twitter.com" in host || "x.com" in host || "t.co" in host -> "X / Twitter"
            "facebook.com" in host || "fb.watch" in host || "fb.com" in host -> "Facebook"
            "reddit.com" in host || "redd.it" in host -> "Reddit"
            "pinterest." in host || "pin.it" in host -> "Pinterest"
            "vimeo.com" in host -> "Vimeo"
            "dailymotion.com" in host || "dai.ly" in host -> "Dailymotion"
            "wikimedia.org" in host || "wikipedia.org" in host -> "Wikimedia"
            else -> host.removePrefix("www.").ifBlank { "Web Media" }
        }
    }

    private fun parseMetaTags(html: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        val m1 = OG_META_REGEX.matcher(html)
        while (m1.find()) {
            val key = m1.group(1)?.lowercase(Locale.US)?.trim() ?: continue
            val value = decodeHtmlEntities(m1.group(2)?.trim().orEmpty())
            if (value.isNotBlank() && key !in map) map[key] = value
        }
        val m2 = OG_META_REV_REGEX.matcher(html)
        while (m2.find()) {
            val value = decodeHtmlEntities(m2.group(1)?.trim().orEmpty())
            val key = m2.group(2)?.lowercase(Locale.US)?.trim() ?: continue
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
        val lower = candidate.trim().lowercase(Locale.US)
        if (lower.startsWith("data:") || lower.startsWith("blob:") ||
            lower.startsWith("javascript:") || lower.startsWith("file:")
        ) {
            return null
        }
        return runCatching {
            val resolved = URI(baseUrl).resolve(candidate.trim()).toString()
            sanitizeAndValidateHttpUrl(resolved)
        }.getOrNull()
    }

    private fun isDirectMediaExtension(url: String): Boolean {
        val path = url.substringBefore("?").lowercase(Locale.US)
        return path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mov") ||
            path.endsWith(".m3u8") || path.endsWith(".mpd") ||
            path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".ogg") ||
            path.endsWith(".wav") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
            path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".gif")
    }

    private fun classifyMediaUrl(url: String): MediaType {
        val lower = url.substringBefore("?").lowercase(Locale.US)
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
        val pathExt = cleanPath.substringAfterLast('.', "").lowercase(Locale.US)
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

    private fun defaultMimeForExtension(ext: String, type: MediaType): String = when (ext.lowercase(Locale.US)) {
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
