package com.example.ui.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.ExtractionResult
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import com.example.ui.components.MediaQualityBottomSheet
import com.example.ui.splash.SnaphubSplashScreen
import com.example.ui.theme.SnaphubTheme

@Preview(name = "Splash Screen", showBackground = true, showSystemUi = true)
@Composable
private fun SplashScreenPreview() {
    SnaphubTheme(dynamicColor = false) {
        SnaphubSplashScreen(onSplashFinished = {})
    }
}

@Preview(name = "Quality Picker Sheet (Dark)", showBackground = true)
@Composable
private fun MediaQualitySheetPreview() {
    val sampleInfo = ExtractedMediaInfo(
        sourceUrl = "https://example.com/watch?v=snaphub-demo",
        platformName = "YouTube",
        title = "Contoh Video Snaphub Full HD",
        options = listOf(
            MediaQualityOption(
                id = "1080p",
                label = "Video Full HD (MP4)",
                qualityTag = "1080p",
                formatExtension = "mp4",
                mimeType = "video/mp4",
                estimatedSizeBytes = 42_500_000L,
                streamUrl = "https://example.com/video_1080.mp4",
                mediaType = MediaType.VIDEO
            ),
            MediaQualityOption(
                id = "720p",
                label = "Video HD (MP4)",
                qualityTag = "720p",
                formatExtension = "mp4",
                mimeType = "video/mp4",
                estimatedSizeBytes = 21_200_000L,
                streamUrl = "https://example.com/video_720.mp4",
                mediaType = MediaType.VIDEO
            ),
            MediaQualityOption(
                id = "mp3",
                label = "Audio Kualitas Tinggi (MP3)",
                qualityTag = "320kbps",
                formatExtension = "mp3",
                mimeType = "audio/mpeg",
                estimatedSizeBytes = 5_400_000L,
                streamUrl = "https://example.com/audio.mp3",
                mediaType = MediaType.AUDIO
            )
        )
    )

    SnaphubTheme(darkTheme = true, dynamicColor = false) {
        Box(modifier = Modifier.fillMaxSize()) {
            MediaQualityBottomSheet(
                extractionResult = ExtractionResult.Success(sampleInfo),
                onDismiss = {},
                onRetry = {},
                onDownloadSelected = { _, _ -> }
            )
        }
    }
}
