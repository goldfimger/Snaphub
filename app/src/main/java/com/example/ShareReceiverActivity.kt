package com.example

import android.content.Intent
import android.net.Uri
import android.os.Build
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
import com.example.data.extractor.DefaultMediaExtractorRepository
import com.example.domain.model.ExtractionResult
import com.example.ui.components.MediaQualityBottomSheet
import com.example.ui.theme.SnaphubTheme
import kotlinx.coroutines.launch
import java.util.regex.Pattern

class ShareReceiverActivity : ComponentActivity() {

    private val sharedUrlState = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialUrl = extractSharedUrl(intent)
        if (initialUrl.isNullOrBlank()) {
            Toast.makeText(this, "Tidak ditemukan tautan web http/https yang valid", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        sharedUrlState.value = initialUrl

        val appContainer = (application as SnaphubApplication).container

        setContent {
            SnaphubTheme(transparentSystemBars = true) {
                val activeUrl by sharedUrlState
                var extractionResult by remember(activeUrl) {
                    mutableStateOf<ExtractionResult>(ExtractionResult.Loading(activeUrl.orEmpty()))
                }
                val scope = rememberCoroutineScope()

                fun runExtraction(targetUrl: String) {
                    extractionResult = ExtractionResult.Loading(targetUrl)
                    scope.launch {
                        extractionResult = appContainer.mediaExtractorRepository.extractMedia(targetUrl)
                    }
                }

                LaunchedEffect(activeUrl) {
                    val target = activeUrl
                    if (!target.isNullOrBlank()) {
                        runExtraction(target)
                    }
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val updatedUrl = extractSharedUrl(intent)
        if (updatedUrl.isNullOrBlank()) {
            Toast.makeText(this, "Tidak ditemukan tautan web http/https yang valid", Toast.LENGTH_SHORT).show()
            finish()
        } else {
            sharedUrlState.value = updatedUrl
        }
    }

    companion object {
        private val URL_SCAN_PATTERN = Pattern.compile(
            """https?://[^\s<>"'\]\)]+""",
            Pattern.CASE_INSENSITIVE
        )

        private val HTML_HREF_PATTERN = Pattern.compile(
            """href\s*=\s*["'](https?://[^"']+)["']""",
            Pattern.CASE_INSENSITIVE
        )

        fun extractSharedUrl(intent: Intent?): String? {
            if (intent == null) return null
            val action = intent.action
            if (action != null &&
                action != Intent.ACTION_SEND &&
                action != Intent.ACTION_SEND_MULTIPLE &&
                action != Intent.ACTION_VIEW
            ) {
                return null
            }

            val candidates = mutableListOf<String>()

            // 1. Direct Intent.data / dataString
            intent.dataString?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            intent.data?.toString()?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }

            // 2. Standard share text extras (EXTRA_TEXT, EXTRA_HTML_TEXT, EXTRA_SUBJECT)
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { candidates.add(it) }
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let { candidates.add(it) }
            intent.getStringArrayListExtra(Intent.EXTRA_TEXT)?.let { candidates.addAll(it) }

            intent.getStringExtra(Intent.EXTRA_HTML_TEXT)?.let { html ->
                extractHrefFromHtml(html)?.let { candidates.add(it) }
                candidates.add(stripHtmlTags(html))
            }

            intent.getStringExtra(Intent.EXTRA_SUBJECT)?.let { candidates.add(it) }

            // 3. EXTRA_STREAM (only HTTP/HTTPS URLs; file:// or content:// URIs are safely ignored)
            extractStreamUris(intent).forEach { uri ->
                candidates.add(uri.toString())
            }

            // 4. ClipData items (many browsers, X, TikTok, Instagram share via ClipData)
            intent.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) {
                    val item = clip.getItemAt(i) ?: continue
                    item.uri?.toString()?.let { candidates.add(it) }
                    item.text?.toString()?.let { candidates.add(it) }
                    item.htmlText?.let { html ->
                        extractHrefFromHtml(html)?.let { candidates.add(it) }
                        candidates.add(stripHtmlTags(html))
                    }
                }
            }

            for (raw in candidates) {
                val found = extractFirstSafeHttpUrl(raw)
                if (found != null) return found
            }
            return null
        }

        private fun extractStreamUris(intent: Intent): List<Uri> {
            val result = mutableListOf<Uri>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { result.add(it) }
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { result.addAll(it) }
            } else {
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { result.add(it) }
                @Suppress("DEPRECATION")
                (intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))?.let { result.addAll(it) }
            }
            return result
        }

        private fun extractHrefFromHtml(html: String): String? {
            val m = HTML_HREF_PATTERN.matcher(html)
            return if (m.find()) m.group(1) else null
        }

        private fun stripHtmlTags(html: String): String =
            html.replace(Regex("<[^>]+>"), " ")

        fun extractFirstSafeHttpUrl(rawText: String): String? {
            val trimmed = rawText.trim()
            if (trimmed.isBlank()) return null

            // Reject local/dangerous URIs if passed directly
            val lower = trimmed.lowercase()
            if (lower.startsWith("file:") ||
                lower.startsWith("content:") ||
                lower.startsWith("javascript:") ||
                lower.startsWith("data:") ||
                lower.startsWith("blob:")
            ) {
                return null
            }

            val matcher = URL_SCAN_PATTERN.matcher(trimmed)
            while (matcher.find()) {
                val valid = DefaultMediaExtractorRepository.sanitizeAndValidateHttpUrl(matcher.group())
                if (valid != null) return valid
            }
            return null
        }
    }
}
