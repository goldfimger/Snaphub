package com.example

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.example.domain.model.ExtractionResult
import com.example.ui.components.MediaQualityBottomSheet
import com.example.ui.theme.SnaphubTheme
import kotlinx.coroutines.launch

class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val appContainer = (application as SnaphubApplication).container
        val sharedText = extractIncomingText(intent)
        val parsedUrl = sharedText?.let {
            appContainer.mediaExtractorRepository.extractUrlFromSharedText(it)
        }

        if (parsedUrl.isNullOrBlank()) {
            Toast.makeText(this, "Tidak ditemukan tautan media yang valid", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContent {
            SnaphubTheme(transparentSystemBars = true) {
                var extractionResult by remember {
                    mutableStateOf<ExtractionResult>(ExtractionResult.Loading(parsedUrl))
                }
                val scope = rememberCoroutineScope()

                fun runExtraction(targetUrl: String) {
                    extractionResult = ExtractionResult.Loading(targetUrl)
                    scope.launch {
                        extractionResult = appContainer.mediaExtractorRepository.extractMedia(targetUrl)
                    }
                }

                LaunchedEffect(parsedUrl) {
                    runExtraction(parsedUrl)
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Transparent)
                ) {
                    MediaQualityBottomSheet(
                        extractionResult = extractionResult,
                        onDismiss = { finish() },
                        onRetry = { url -> runExtraction(url) },
                        onDownloadSelected = { media, option ->
                            appContainer.downloadCoordinator.enqueueDownload(media, option)
                            Toast.makeText(
                                this@ShareReceiverActivity,
                                "Mengunduh ${media.title} (${option.qualityTag})…",
                                Toast.LENGTH_SHORT
                            ).show()
                            finish()
                        }
                    )
                }
            }
        }
    }

    private fun extractIncomingText(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val extraSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        return extraText ?: extraSubject
    }
}
