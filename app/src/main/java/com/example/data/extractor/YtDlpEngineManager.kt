package com.example.data.extractor

import android.content.Context
import android.util.Log
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.ExtractionErrorCode
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import com.example.domain.model.StreamKind
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class ParsedFormatSpec(
    val formatId: String,
    val ext: String,
    val formatNote: String?,
    val width: Int,
    val height: Int,
    val fps: Int,
    val vcodec: String,
    val acodec: String,
    val tbrKbps: Int,
    val abrKbps: Int,
    val fileSizeBytes: Long,
    val approxSizeBytes: Long,
    val directUrl: String?,
    val manifestUrl: String?,
    val headers: Map<String, String> = emptyMap()
) {
    val hasVideo: Boolean
        get() = vcodec.isNotBlank() && !vcodec.equals("none", ignoreCase = true)

    val hasAudio: Boolean
        get() = acodec.isNotBlank() && !acodec.equals("none", ignoreCase = true)

    val effectiveSizeBytes: Long
        get() = when {
            fileSizeBytes > 0L -> fileSizeBytes
            approxSizeBytes > 0L -> approxSizeBytes
            else -> 0L
        }
}

data class ParsedVideoMetadata(
    val id: String,
    val title: String,
    val uploader: String?,
    val durationSeconds: Int?,
    val thumbnailUrl: String?,
    val extractorKey: String?,
    val webpageUrl: String?,
    val formats: List<ParsedFormatSpec>
)

sealed interface YtDlpMetadataResult {
    data class Success(val mediaInfo: ExtractedMediaInfo) : YtDlpMetadataResult
    data class Failure(
        val errorCode: ExtractionErrorCode,
        val message: String,
        val thumbnailUrl: String? = null,
        val title: String? = null
    ) : YtDlpMetadataResult
}

class YtDlpEngineManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val warmupScheduled = AtomicBoolean(false)
    private val initMutex = Mutex()
    @Volatile
    private var initializedOnce = false

    @Volatile
    private var initSucceeded = false

    private val activeProcesses = ConcurrentHashMap<String, String>()

    @Volatile
    var lastInitError: String? = null
        private set

    val isReady: Boolean
        get() = initSucceeded

    /**
     * Schedules a single background warm-up after the initial UI + WebView frame settles
     * so decompressing native Python/FFmpeg archives does not trigger WebView OOM on startup.
     */
    fun initAsync(context: Context) {
        if (!warmupScheduled.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        scope.launch {
            delay(4_500L)
            ensureInitialized(appContext)
        }
    }

    suspend fun ensureInitialized(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (initializedOnce) return@withContext initSucceeded
        val appContext = context.applicationContext
        initMutex.withLock {
            if (initializedOnce) return@withLock initSucceeded
            val ok = runCatching {
                YoutubeDL.getInstance().init(appContext)
                FFmpeg.getInstance().init(appContext)
                true
            }.onFailure { err ->
                lastInitError = err.localizedMessage ?: err.javaClass.simpleName
                Log.e(TAG, "Failed to initialize yt-dlp / FFmpeg", err)
            }.getOrDefault(false)
            initSucceeded = ok
            initializedOnce = true
            ok
        }
    }

    suspend fun extractMetadata(
        context: Context,
        url: String,
        platformOverride: String? = null
    ): YtDlpMetadataResult = withContext(Dispatchers.IO) {
        val ready = ensureInitialized(context)
        if (!ready) {
            return@withContext YtDlpMetadataResult.Failure(
                errorCode = ExtractionErrorCode.UNSUPPORTED_PLATFORM,
                message = "Mesin yt-dlp belum siap (${lastInitError ?: "inisialisasi native gagal"})."
            )
        }

        val request = YoutubeDLRequest(url).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--socket-timeout", 20)
        }

        try {
            val videoInfo: VideoInfo = YoutubeDL.getInstance().getInfo(request)
            val parsed = mapVideoInfo(videoInfo, url)
            val platformName = platformOverride ?: normalizeExtractorPlatform(parsed.extractorKey, url)
            val options = buildQualityOptionsFromMetadata(url, parsed)

            val playableCount = options.count { it.mediaType == MediaType.VIDEO || it.mediaType == MediaType.AUDIO }
            if (playableCount == 0) {
                return@withContext YtDlpMetadataResult.Failure(
                    errorCode = ExtractionErrorCode.FORMAT_NOT_FOUND,
                    message = "yt-dlp tidak menemukan stream video atau audio yang dapat diunduh.",
                    thumbnailUrl = parsed.thumbnailUrl,
                    title = parsed.title
                )
            }

            YtDlpMetadataResult.Success(
                ExtractedMediaInfo(
                    sourceUrl = parsed.webpageUrl ?: url,
                    platformName = platformName,
                    title = parsed.title,
                    author = parsed.uploader,
                    thumbnailUrl = parsed.thumbnailUrl,
                    durationSeconds = parsed.durationSeconds,
                    options = options,
                    extractionEngineLabel = "yt-dlp + FFmpeg",
                    isThumbnailOnly = false
                )
            )
        } catch (t: Throwable) {
            val classified = classifyYtDlpError(t)
            YtDlpMetadataResult.Failure(classified.first, classified.second)
        }
    }

    fun registerActiveProcess(downloadId: String, processId: String) {
        activeProcesses[downloadId] = processId
    }

    fun unregisterActiveProcess(downloadId: String) {
        activeProcesses.remove(downloadId)
    }

    fun destroyProcess(downloadId: String): Boolean {
        val processId = activeProcesses.remove(downloadId) ?: return false
        return runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }.getOrDefault(false)
    }

    private fun mapVideoInfo(info: VideoInfo, fallbackUrl: String): ParsedVideoMetadata {
        val formats = info.formats.orEmpty().mapNotNull { fmt -> mapVideoFormat(fmt) }
        val duration = info.duration.takeIf { it > 0 }
        val bestThumb = info.thumbnail?.takeIf { it.startsWith("http") }
            ?: info.thumbnails?.lastOrNull()?.url?.takeIf { it.startsWith("http") }

        return ParsedVideoMetadata(
            id = info.id.orEmpty(),
            title = info.title?.takeIf { it.isNotBlank() }
                ?: info.fulltitle?.takeIf { it.isNotBlank() }
                ?: "Media Snaphub",
            uploader = info.uploader?.takeIf { it.isNotBlank() },
            durationSeconds = duration,
            thumbnailUrl = bestThumb,
            extractorKey = info.extractorKey ?: info.extractor,
            webpageUrl = info.webpageUrl?.takeIf { it.startsWith("http") } ?: fallbackUrl,
            formats = formats
        )
    }

    private fun mapVideoFormat(fmt: VideoFormat): ParsedFormatSpec? {
        val fid = fmt.formatId?.takeIf { it.isNotBlank() } ?: return null
        val ext = fmt.ext?.lowercase(Locale.US)?.ifBlank { "mp4" } ?: "mp4"
        // Filter out storyboards and mhtml previews
        if (ext == "mhtml" || fid.startsWith("sb")) return null
        val note = fmt.formatNote?.takeIf { it.isNotBlank() }
        val vcodec = fmt.vcodec?.takeIf { it.isNotBlank() } ?: "none"
        val acodec = fmt.acodec?.takeIf { it.isNotBlank() } ?: "none"
        if (vcodec == "none" && acodec == "none") return null

        val directUrl = fmt.url?.takeIf { it.startsWith("http") }
        val manifestUrl = fmt.manifestUrl?.takeIf { it.startsWith("http") }
        if (directUrl == null && manifestUrl == null) return null

        return ParsedFormatSpec(
            formatId = fid,
            ext = ext,
            formatNote = note,
            width = fmt.width,
            height = fmt.height,
            fps = fmt.fps,
            vcodec = vcodec,
            acodec = acodec,
            tbrKbps = fmt.tbr,
            abrKbps = fmt.abr,
            fileSizeBytes = fmt.fileSize,
            approxSizeBytes = fmt.fileSizeApproximate,
            directUrl = directUrl,
            manifestUrl = manifestUrl,
            headers = fmt.httpHeaders.orEmpty()
        )
    }

    companion object {
        private const val TAG = "YtDlpEngineManager"

        fun classifyYtDlpError(error: Throwable): Pair<ExtractionErrorCode, String> {
            val raw = (error.message ?: error.localizedMessage ?: "").lowercase(Locale.US)
            return when {
                "drm" in raw || "widevine" in raw || "encrypted" in raw ->
                    ExtractionErrorCode.DRM_PROTECTED to
                        "Konten ini dilindungi DRM sehingga tidak dapat diekstrak atau diunduh."
                "sign in" in raw || "login" in raw || "cookies" in raw || "members-only" in raw ||
                    "private video" in raw || "subscribers-only" in raw ->
                    ExtractionErrorCode.LOGIN_REQUIRED to
                        "Video ini bersifat privat atau memerlukan login akun yang berwenang."
                "unavailable in your country" in raw || "geo" in raw || "age" in raw ||
                    "403" in raw || "blocked" in raw || "rate-limit" in raw || "too many requests" in raw ->
                    ExtractionErrorCode.ACCESS_RESTRICTED to
                        "Platform membatasi akses video ini (wilayah/usia/pembatasan sementara)."
                "unsupported url" in raw ->
                    ExtractionErrorCode.UNSUPPORTED_PLATFORM to
                        "Format URL ini belum didukung oleh extractor."
                "no video formats" in raw || "requested format is not available" in raw ->
                    ExtractionErrorCode.FORMAT_NOT_FOUND to
                        "Tidak ada format video atau audio yang tersedia."
                else ->
                    ExtractionErrorCode.NETWORK_ERROR to
                        "Gagal mengambil metadata media (${error.localizedMessage?.take(120) ?: "kesalahan jaringan"})."
            }
        }

        fun normalizeExtractorPlatform(extractorKey: String?, url: String): String {
            val key = extractorKey?.lowercase(Locale.US).orEmpty()
            return when {
                "youtube" in key && "/shorts/" in url.lowercase(Locale.US) -> "YouTube Shorts"
                "youtube" in key -> "YouTube"
                "tiktok" in key -> "TikTok"
                "instagram" in key -> "Instagram"
                "facebook" in key -> "Facebook"
                "twitter" in key -> "X / Twitter"
                "pinterest" in key -> "Pinterest"
                "reddit" in key -> "Reddit"
                "vimeo" in key -> "Vimeo"
                "dailymotion" in key -> "Dailymotion"
                extractorKey?.isNotBlank() == true -> extractorKey
                else -> "Web Media"
            }
        }

        /**
         * Pure metadata -> MediaQualityOption builder.
         * Produces honest video+audio, video-only (when present), audio, and thumbnail image options.
         */
        fun buildQualityOptionsFromMetadata(
            sourceUrl: String,
            metadata: ParsedVideoMetadata
        ): List<MediaQualityOption> {
            val formats = metadata.formats.filter { !it.hasDrmHint() }
            if (formats.isEmpty()) return emptyList()

            val options = mutableListOf<MediaQualityOption>()
            val durationSec = (metadata.durationSeconds ?: 0).coerceAtLeast(1)

            val combinedFormats = formats.filter { it.hasVideo && it.hasAudio }
            val videoOnlyFormats = formats.filter { it.hasVideo && !it.hasAudio }
            val audioOnlyFormats = formats.filter { !it.hasVideo && it.hasAudio }

            val bestAudio = audioOnlyFormats.maxWithOrNull(
                compareBy<ParsedFormatSpec>(
                    { if (it.ext == "m4a" || it.acodec.startsWith("mp4a")) 2 else 1 },
                    { it.abrKbps },
                    { it.tbrKbps },
                    { it.effectiveSizeBytes }
                )
            )
            val bestM4aAudio = audioOnlyFormats
                .filter { it.ext == "m4a" || it.acodec.startsWith("mp4a") }
                .maxWithOrNull(compareBy<ParsedFormatSpec>({ it.abrKbps }, { it.tbrKbps }))
                ?: bestAudio

            // 1. Group Video + Audio options by height cleanly
            val allVideoHeights = (combinedFormats + videoOnlyFormats)
                .mapNotNull { fmt ->
                    val h = fmt.height.takeIf { it > 0 } ?: extractHeightFromNote(fmt.formatNote)
                    h?.let { it to fmt }
                }
                .groupBy({ it.first }, { it.second })
                .toSortedMap(compareByDescending { it })

            for ((height, candidates) in allVideoHeights) {
                val progressive = candidates
                    .filter { it.hasAudio }
                    .maxWithOrNull(compareBy<ParsedFormatSpec>({ if (it.ext == "mp4") 2 else 1 }, { it.tbrKbps }))

                if (progressive != null) {
                    val estSize = estimateSize(progressive, durationSec, isAudio = false)
                    val isManifest = !progressive.manifestUrl.isNullOrBlank() && progressive.directUrl == null
                    val codecTag = formatCodecSummary(progressive.vcodec, progressive.acodec)
                    options.add(
                        MediaQualityOption(
                            id = "ytdlp_prog_${height}_${progressive.formatId}",
                            label = "Video ${height}p (Dengan Audio)",
                            qualityTag = "${height}p",
                            videoQuality = buildVideoSpecLabel(height, progressive.fps, progressive.vcodec),
                            audioQuality = buildAudioSpecLabel(progressive.abrKbps.takeIf { it > 0 } ?: 128, progressive.acodec),
                            formatExtension = progressive.ext,
                            mimeType = mimeForExtension(progressive.ext, MediaType.VIDEO),
                            estimatedSizeBytes = estSize,
                            streamUrl = progressive.directUrl ?: sourceUrl,
                            mediaType = MediaType.VIDEO,
                            hasAudio = true,
                            isDirectStream = false,
                            engineType = DownloadEngineType.YT_DLP,
                            formatId = progressive.formatId,
                            formatSelector = progressive.formatId,
                            videoCodec = progressive.vcodec,
                            audioCodec = progressive.acodec,
                            bitrateKbps = progressive.tbrKbps.takeIf { it > 0 },
                            requiresMerge = false,
                            streamKind = if (isManifest) StreamKind.HLS_MANIFEST else StreamKind.DIRECT,
                            headers = progressive.headers
                        )
                    )
                }

                // Pair best video-only candidate with compatible audio using FFmpeg merge
                val bestVidOnly = candidates
                    .filter { !it.hasAudio }
                    .maxWithOrNull(
                        compareBy<ParsedFormatSpec>(
                            { if (it.ext == "mp4" || it.vcodec.startsWith("avc")) 3 else 1 },
                            { it.fps },
                            { it.tbrKbps }
                        )
                    )

                if (bestVidOnly != null && bestAudio != null && progressive == null) {
                    val matchedAudio = if (bestVidOnly.ext == "mp4" && bestM4aAudio != null) bestM4aAudio else bestAudio
                    val targetExt = if (bestVidOnly.ext == "mp4" && (matchedAudio.ext == "m4a" || matchedAudio.acodec.startsWith("mp4a"))) {
                        "mp4"
                    } else if (bestVidOnly.ext == "webm" && (matchedAudio.ext == "webm" || matchedAudio.acodec == "opus")) {
                        "webm"
                    } else {
                        "mp4"
                    }
                    val estSize = estimateSize(bestVidOnly, durationSec, isAudio = false) +
                        estimateSize(matchedAudio, durationSec, isAudio = true)

                    options.add(
                        MediaQualityOption(
                            id = "ytdlp_merge_${height}_${bestVidOnly.formatId}_${matchedAudio.formatId}",
                            label = "Video ${height}p (Dengan Audio • Merge FFmpeg)",
                            qualityTag = "${height}p",
                            videoQuality = buildVideoSpecLabel(height, bestVidOnly.fps, bestVidOnly.vcodec),
                            audioQuality = buildAudioSpecLabel(matchedAudio.abrKbps.takeIf { it > 0 } ?: 128, matchedAudio.acodec),
                            formatExtension = targetExt,
                            mimeType = mimeForExtension(targetExt, MediaType.VIDEO),
                            estimatedSizeBytes = estSize,
                            streamUrl = sourceUrl,
                            mediaType = MediaType.VIDEO,
                            hasAudio = true,
                            isDirectStream = false,
                            engineType = DownloadEngineType.YT_DLP,
                            formatId = "${bestVidOnly.formatId}+${matchedAudio.formatId}",
                            formatSelector = "${bestVidOnly.formatId}+${matchedAudio.formatId}",
                            videoCodec = bestVidOnly.vcodec,
                            audioCodec = matchedAudio.acodec,
                            bitrateKbps = (bestVidOnly.tbrKbps + matchedAudio.abrKbps).takeIf { it > 0 },
                            requiresMerge = true,
                            streamKind = StreamKind.SEPARATE_AV,
                            headers = bestVidOnly.headers
                        )
                    )
                }

                // Offer Video Only option when a video-only format genuinely exists
                if (bestVidOnly != null) {
                    options.add(
                        MediaQualityOption(
                            id = "ytdlp_vonly_${height}_${bestVidOnly.formatId}",
                            label = "Video ${height}p (Tanpa Audio)",
                            qualityTag = "${height}p",
                            videoQuality = buildVideoSpecLabel(height, bestVidOnly.fps, bestVidOnly.vcodec),
                            audioQuality = "Tanpa Audio",
                            formatExtension = bestVidOnly.ext,
                            mimeType = mimeForExtension(bestVidOnly.ext, MediaType.VIDEO),
                            estimatedSizeBytes = estimateSize(bestVidOnly, durationSec, isAudio = false),
                            streamUrl = bestVidOnly.directUrl ?: sourceUrl,
                            mediaType = MediaType.VIDEO,
                            hasAudio = false,
                            isDirectStream = false,
                            engineType = DownloadEngineType.YT_DLP,
                            formatId = bestVidOnly.formatId,
                            formatSelector = bestVidOnly.formatId,
                            videoCodec = bestVidOnly.vcodec,
                            audioCodec = "none",
                            bitrateKbps = bestVidOnly.tbrKbps.takeIf { it > 0 },
                            requiresMerge = false,
                            streamKind = StreamKind.DIRECT,
                            headers = bestVidOnly.headers
                        )
                    )
                }
            }

            // 2. Fallback if formats had video streams without explicit integer height
            if (options.none { it.mediaType == MediaType.VIDEO }) {
                val anyVideo = (combinedFormats + videoOnlyFormats).firstOrNull()
                if (anyVideo != null) {
                    val qTag = anyVideo.formatNote ?: "HD"
                    val needsMerge = !anyVideo.hasAudio && bestAudio != null
                    val selector = if (needsMerge) "${anyVideo.formatId}+${bestAudio!!.formatId}" else anyVideo.formatId
                    options.add(
                        MediaQualityOption(
                            id = "ytdlp_vid_fallback_${anyVideo.formatId}",
                            label = if (anyVideo.hasAudio || needsMerge) "Video ($qTag • Dengan Audio)" else "Video ($qTag • Tanpa Audio)",
                            qualityTag = qTag,
                            videoQuality = anyVideo.vcodec,
                            audioQuality = if (anyVideo.hasAudio || needsMerge) (bestAudio?.acodec ?: anyVideo.acodec) else "Tanpa Audio",
                            formatExtension = "mp4",
                            mimeType = "video/mp4",
                            estimatedSizeBytes = estimateSize(anyVideo, durationSec, isAudio = false),
                            streamUrl = sourceUrl,
                            mediaType = MediaType.VIDEO,
                            hasAudio = anyVideo.hasAudio || needsMerge,
                            isDirectStream = false,
                            engineType = DownloadEngineType.YT_DLP,
                            formatId = selector,
                            formatSelector = selector,
                            videoCodec = anyVideo.vcodec,
                            audioCodec = if (needsMerge) bestAudio?.acodec else anyVideo.acodec,
                            requiresMerge = needsMerge,
                            streamKind = if (needsMerge) StreamKind.SEPARATE_AV else StreamKind.DIRECT
                        )
                    )
                }
            }

            // 3. Audio-only & FFmpeg converted M4A / MP3 options
            val audioCandidates = audioOnlyFormats
                .sortedByDescending { it.abrKbps.takeIf { a -> a > 0 } ?: it.tbrKbps }
                .distinctBy { "${it.ext}|${it.abrKbps}" }
                .take(3)

            audioCandidates.forEach { aud ->
                val kbps = aud.abrKbps.takeIf { it > 0 } ?: aud.tbrKbps.takeIf { it > 0 } ?: 128
                val ext = if (aud.ext == "mp4") "m4a" else aud.ext
                options.add(
                    MediaQualityOption(
                        id = "ytdlp_aud_${aud.formatId}",
                        label = "Audio Asli (${ext.uppercase(Locale.US)})",
                        qualityTag = "${kbps}kbps",
                        audioQuality = buildAudioSpecLabel(kbps, aud.acodec),
                        formatExtension = ext,
                        mimeType = mimeForExtension(ext, MediaType.AUDIO),
                        estimatedSizeBytes = estimateSize(aud, durationSec, isAudio = true),
                        streamUrl = aud.directUrl ?: sourceUrl,
                        mediaType = MediaType.AUDIO,
                        hasAudio = true,
                        isDirectStream = false,
                        engineType = DownloadEngineType.YT_DLP,
                        formatId = aud.formatId,
                        formatSelector = aud.formatId,
                        audioCodec = aud.acodec,
                        bitrateKbps = kbps,
                        streamKind = StreamKind.DIRECT,
                        headers = aud.headers
                    )
                )
            }

            val sourceForAudioConvert = bestAudio ?: combinedFormats.firstOrNull()
            if (sourceForAudioConvert != null) {
                val estAudioSize = ((durationSec * 192_000L) / 8L).coerceAtLeast(350_000L)
                if (audioCandidates.none { it.ext == "m4a" }) {
                    options.add(
                        MediaQualityOption(
                            id = "ytdlp_conv_m4a",
                            label = "Audio M4A (AAC • FFmpeg)",
                            qualityTag = "192kbps",
                            audioQuality = "AAC 192kbps",
                            formatExtension = "m4a",
                            mimeType = "audio/mp4",
                            estimatedSizeBytes = estAudioSize,
                            streamUrl = sourceUrl,
                            mediaType = MediaType.AUDIO,
                            hasAudio = true,
                            isDirectStream = false,
                            engineType = DownloadEngineType.YT_DLP,
                            formatId = sourceForAudioConvert.formatId,
                            formatSelector = if (bestAudio != null) bestAudio.formatId else "ba/b",
                            audioCodec = "aac",
                            bitrateKbps = 192,
                            requiresAudioExtraction = true,
                            targetAudioFormat = "m4a",
                            streamKind = StreamKind.AUDIO_CONVERSION
                        )
                    )
                }
                options.add(
                    MediaQualityOption(
                        id = "ytdlp_conv_mp3",
                        label = "Audio MP3 (Konversi FFmpeg)",
                        qualityTag = "192kbps",
                        audioQuality = "MP3 192kbps",
                        formatExtension = "mp3",
                        mimeType = "audio/mpeg",
                        estimatedSizeBytes = estAudioSize,
                        streamUrl = sourceUrl,
                        mediaType = MediaType.AUDIO,
                        hasAudio = true,
                        isDirectStream = false,
                        engineType = DownloadEngineType.YT_DLP,
                        formatId = sourceForAudioConvert.formatId,
                        formatSelector = if (bestAudio != null) bestAudio.formatId else "ba/b",
                        audioCodec = "mp3",
                        bitrateKbps = 192,
                        requiresAudioExtraction = true,
                        targetAudioFormat = "mp3",
                        streamKind = StreamKind.AUDIO_CONVERSION
                    )
                )
            }

            // 4. Thumbnail strictly under MediaType.IMAGE (never Video)
            metadata.thumbnailUrl?.takeIf { it.startsWith("http") }?.let { thumbUrl ->
                options.add(
                    MediaQualityOption(
                        id = "ytdlp_thumb_img",
                        label = "Thumbnail Video (Gambar)",
                        qualityTag = "HD",
                        formatExtension = "jpg",
                        mimeType = "image/jpeg",
                        estimatedSizeBytes = 250_000L,
                        streamUrl = thumbUrl,
                        mediaType = MediaType.IMAGE,
                        hasAudio = false,
                        isDirectStream = true,
                        engineType = DownloadEngineType.DIRECT_HTTP,
                        streamKind = StreamKind.DIRECT
                    )
                )
            }

            return options
        }

        private fun ParsedFormatSpec.hasDrmHint(): Boolean {
            val combined = "${formatId} ${formatNote.orEmpty()} ${directUrl.orEmpty()}".lowercase(Locale.US)
            return "drm" in combined || "widevine" in combined || "cenc" in combined
        }

        private fun extractHeightFromNote(note: String?): Int? {
            if (note.isNullOrBlank()) return null
            return Regex("""(\d{3,4})p""").find(note)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }

        private fun estimateSize(fmt: ParsedFormatSpec, durationSec: Int, isAudio: Boolean): Long {
            if (fmt.effectiveSizeBytes > 0L) return fmt.effectiveSizeBytes
            val kbps = fmt.tbrKbps.takeIf { it > 0 }
                ?: fmt.abrKbps.takeIf { it > 0 }
                ?: if (isAudio) 128 else 1500
            return ((kbps.toLong() * 1000L * durationSec.toLong()) / 8L).coerceAtLeast(180_000L)
        }

        private fun buildVideoSpecLabel(height: Int, fps: Int, codec: String): String {
            val fpsPart = if (fps > 30) " ${fps}fps" else ""
            val shortCodec = codec.substringBefore(".").uppercase(Locale.US)
            return "${height}p$fpsPart ($shortCodec)"
        }

        private fun buildAudioSpecLabel(kbps: Int, codec: String): String {
            val shortCodec = codec.substringBefore(".").uppercase(Locale.US)
            return "${kbps}kbps $shortCodec"
        }

        private fun formatCodecSummary(vcodec: String, acodec: String): String =
            "${vcodec.substringBefore(".")}+${acodec.substringBefore(".")}"

        private fun mimeForExtension(ext: String, type: MediaType): String = when (ext.lowercase(Locale.US)) {
            "mp4" -> if (type == MediaType.AUDIO) "audio/mp4" else "video/mp4"
            "m4a" -> "audio/mp4"
            "webm" -> if (type == MediaType.AUDIO) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "opus" -> "audio/opus"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> when (type) {
                MediaType.VIDEO -> "video/mp4"
                MediaType.AUDIO -> "audio/mp4"
                MediaType.IMAGE -> "image/jpeg"
            }
        }
    }
}
