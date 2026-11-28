package com.example.domain.model

enum class MediaType(val displayLabel: String) {
    VIDEO("Video"),
    IMAGE("Gambar"),
    AUDIO("Audio")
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
    val isDirectStream: Boolean = true
)

data class ExtractedMediaInfo(
    val sourceUrl: String,
    val platformName: String,
    val title: String,
    val author: String? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int? = null,
    val options: List<MediaQualityOption>,
    val extractionNote: String? = null
)

sealed interface ExtractionResult {
    data object Idle : ExtractionResult
    data class Loading(val url: String) : ExtractionResult
    data class Success(val media: ExtractedMediaInfo) : ExtractionResult
    data class Error(val url: String, val message: String) : ExtractionResult
}

data class DetectedDomMedia(
    val url: String,
    val mediaType: MediaType,
    val mimeType: String,
    val label: String
)
