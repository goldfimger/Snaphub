package com.example.domain.model

enum class MediaType(val displayLabel: String) {
    VIDEO("Video"),
    IMAGE("Gambar"),
    AUDIO("Audio")
}

enum class DownloadEngineType(val displayName: String) {
    DIRECT_HTTP("Direct HTTP"),
    YT_DLP("yt-dlp Engine"),
    CUSTOM_EXTRACTOR("Custom Extractor")
}

enum class StreamKind(val displayLabel: String) {
    DIRECT("Stream Langsung"),
    HLS_MANIFEST("HLS Manifest (.m3u8)"),
    DASH_MANIFEST("DASH Manifest (.mpd)"),
    SEPARATE_AV("Video + Audio Terpisah"),
    AUDIO_CONVERSION("Konversi Audio"),
    THUMBNAIL_ONLY("Thumbnail Saja"),
    DRM_PROTECTED("Dilindungi DRM")
}

enum class ExtractionErrorCode(
    val title: String,
    val defaultMessage: String,
    val retryable: Boolean
) {
    NETWORK_ERROR(
        title = "NETWORK_ERROR",
        defaultMessage = "Koneksi jaringan gagal atau habis waktu saat menghubungi server.",
        retryable = true
    ),
    ACCESS_RESTRICTED(
        title = "ACCESS_RESTRICTED",
        defaultMessage = "Akses ke media ini dibatasi oleh platform atau wilayah.",
        retryable = true
    ),
    LOGIN_REQUIRED(
        title = "LOGIN_REQUIRED",
        defaultMessage = "Konten ini memerlukan login/akun yang berwenang untuk diakses.",
        retryable = false
    ),
    UNSUPPORTED_PLATFORM(
        title = "UNSUPPORTED_PLATFORM",
        defaultMessage = "Platform atau format tautan ini belum didukung untuk ekstraksi langsung.",
        retryable = false
    ),
    FORMAT_NOT_FOUND(
        title = "FORMAT_NOT_FOUND",
        defaultMessage = "Tidak ada format video atau audio yang valid ditemukan pada tautan ini.",
        retryable = true
    ),
    DRM_PROTECTED(
        title = "DRM_PROTECTED",
        defaultMessage = "Media dilindungi DRM dan tidak dapat diunduh oleh Snaphub.",
        retryable = false
    ),
    DOWNLOAD_FAILED(
        title = "DOWNLOAD_FAILED",
        defaultMessage = "Proses pengunduhan atau pemrosesan media gagal diselesaikan.",
        retryable = true
    )
}

data class MediaQualityOption(
    val id: String,
    val label: String,
    val qualityTag: String,
    val formatExtension: String,
    val mimeType: String,
    val estimatedSizeBytes: Long,
    val streamUrl: String,
    val mediaType: MediaType,
    val hasAudio: Boolean = true,
    val isDirectStream: Boolean = true,
    val engineType: DownloadEngineType = DownloadEngineType.DIRECT_HTTP,
    val formatId: String? = null,
    val formatSelector: String? = null,
    val audioStreamUrl: String? = null,
    val videoQuality: String? = null,
    val audioQuality: String? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val bitrateKbps: Int? = null,
    val requiresMerge: Boolean = false,
    val requiresAudioExtraction: Boolean = false,
    val targetAudioFormat: String? = null,
    val streamKind: StreamKind = StreamKind.DIRECT,
    val headers: Map<String, String> = emptyMap()
)

data class ExtractedMediaInfo(
    val sourceUrl: String,
    val platformName: String,
    val title: String,
    val author: String? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int? = null,
    val options: List<MediaQualityOption>,
    val extractionNote: String? = null,
    val extractionEngineLabel: String = "Snaphub Extractor",
    val isThumbnailOnly: Boolean = false
)

sealed interface ExtractionResult {
    data object Idle : ExtractionResult
    data class Loading(val url: String) : ExtractionResult
    data class Success(val media: ExtractedMediaInfo) : ExtractionResult
    data class Error(
        val url: String,
        val message: String,
        val errorCode: ExtractionErrorCode = ExtractionErrorCode.NETWORK_ERROR,
        val canRetry: Boolean = errorCode.retryable
    ) : ExtractionResult
}

data class DetectedDomMedia(
    val url: String,
    val mediaType: MediaType,
    val mimeType: String,
    val label: String,
    val streamKind: StreamKind = StreamKind.DIRECT,
    val isDrmProtected: Boolean = false
)
