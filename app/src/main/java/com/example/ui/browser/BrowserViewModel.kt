package com.example.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.download.DownloadCoordinator
import com.example.data.extractor.MediaExtractorRepository
import com.example.domain.model.DetectedDomMedia
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.ExtractionResult
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray

data class QuickBookmark(
    val label: String,
    val url: String
)

data class BrowserUiState(
    val addressInput: String = "",
    val currentUrl: String = BrowserViewModel.START_PAGE_URL,
    val pageTitle: String = "Browser Snaphub",
    val pageProgress: Int = 0,
    val isPageLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val detectedDomMedia: List<DetectedDomMedia> = emptyList(),
    val showQualitySheet: Boolean = false,
    val extractionResult: ExtractionResult = ExtractionResult.Idle,
    val webViewInstanceKey: Int = 0,
    val rendererRecoveredMessage: String? = null,
    val bookmarks: List<QuickBookmark> = listOf(
        QuickBookmark("Wikimedia", "https://commons.wikimedia.org/wiki/Category:Featured_videos"),
        QuickBookmark("YouTube", "https://m.youtube.com"),
        QuickBookmark("Instagram", "https://www.instagram.com"),
        QuickBookmark("TikTok", "https://www.tiktok.com"),
        QuickBookmark("X / Twitter", "https://x.com")
    )
)

class BrowserViewModel(
    private val extractorRepository: MediaExtractorRepository,
    private val downloadCoordinator: DownloadCoordinator
) : ViewModel() {

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    fun onAddressInputChanged(value: String) {
        _uiState.update { it.copy(addressInput = value) }
    }

    fun resolveNavigationUrl(input: String): String {
        val trimmed = input.trim()
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
        }
    }

    fun onPageStarted(url: String) {
        val displayUrl = if (url == START_PAGE_URL) "" else url
        _uiState.update {
            it.copy(
                currentUrl = url,
                addressInput = displayUrl,
                isPageLoading = url != START_PAGE_URL,
                detectedDomMedia = emptyList()
            )
        }
    }

    fun onProgressChanged(progress: Int, canBack: Boolean, canForward: Boolean) {
        _uiState.update {
            it.copy(
                pageProgress = progress,
                isPageLoading = progress in 1..99 && it.currentUrl != START_PAGE_URL,
                canGoBack = canBack,
                canGoForward = canForward
            )
        }
    }

    fun onPageFinished(url: String, title: String?, canBack: Boolean, canForward: Boolean) {
        val displayUrl = if (url == START_PAGE_URL) "" else url
        _uiState.update {
            it.copy(
                currentUrl = url,
                addressInput = displayUrl,
                pageTitle = title?.takeIf { t -> t.isNotBlank() } ?: it.pageTitle,
                isPageLoading = false,
                pageProgress = 100,
                canGoBack = canBack,
                canGoForward = canForward
            )
        }
    }

    fun onRenderProcessCrashRecovered() {
        _uiState.update {
            it.copy(
                webViewInstanceKey = it.webViewInstanceKey + 1,
                isPageLoading = false,
                rendererRecoveredMessage = "Renderer WebView dipulihkan otomatis"
            )
        }
    }

    fun clearRendererRecoveredMessage() {
        _uiState.update { it.copy(rendererRecoveredMessage = null) }
    }

    fun onDomMediaJsonReceived(rawJson: String) {
        val parsed = parseDomMediaJson(rawJson)
        _uiState.update { state ->
            val merged = (state.detectedDomMedia + parsed).distinctBy { it.url }
            state.copy(detectedDomMedia = merged)
        }
    }

    fun onNetworkMediaSniffed(resourceUrl: String) {
        val lower = resourceUrl.substringBefore("?").lowercase()
        val mediaType = when {
            lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".mov") ||
                "videoplayback" in resourceUrl.lowercase() -> MediaType.VIDEO
            lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".ogg") ||
                lower.endsWith(".wav") -> MediaType.AUDIO
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
                lower.endsWith(".webp") -> MediaType.IMAGE
            else -> return
        }
        val mime = when (mediaType) {
            MediaType.VIDEO -> if (lower.endsWith(".webm")) "video/webm" else "video/mp4"
            MediaType.AUDIO -> if (lower.endsWith(".m4a")) "audio/mp4" else "audio/mpeg"
            MediaType.IMAGE -> if (lower.endsWith(".png")) "image/png" else "image/jpeg"
        }
        val item = DetectedDomMedia(
            url = resourceUrl,
            mediaType = mediaType,
            mimeType = mime,
            label = "Stream ${mediaType.displayLabel} (Live)"
        )
        _uiState.update { state ->
            if (state.detectedDomMedia.any { it.url == resourceUrl }) {
                state
            } else {
                state.copy(detectedDomMedia = (listOf(item) + state.detectedDomMedia).take(30))
            }
        }
    }

    fun scanAndOpenSheet(overrideUrl: String? = null) {
        val targetUrl = overrideUrl ?: _uiState.value.currentUrl
        val domHints = if (overrideUrl == null) _uiState.value.detectedDomMedia else emptyList()
        val titleHint = if (overrideUrl == null) _uiState.value.pageTitle else null

        _uiState.update {
            it.copy(
                showQualitySheet = true,
                extractionResult = ExtractionResult.Loading(targetUrl)
            )
        }

        viewModelScope.launch {
            val result = extractorRepository.extractMedia(
                url = targetUrl,
                domHints = domHints,
                pageTitleHint = titleHint
            )
            _uiState.update { it.copy(extractionResult = result) }
        }
    }

    fun dismissSheet() {
        _uiState.update { it.copy(showQualitySheet = false) }
    }

    fun startDownload(media: ExtractedMediaInfo, option: MediaQualityOption) {
        downloadCoordinator.enqueueDownload(media, option)
        _uiState.update { it.copy(showQualitySheet = false) }
    }

    private fun parseDomMediaJson(rawJson: String): List<DetectedDomMedia> {
        val cleaned = rawJson.trim()
        if (cleaned.isEmpty() || cleaned == "null") return emptyList()
        return runCatching {
            val unescaped = if (cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
                org.json.JSONTokener(cleaned).nextValue().toString()
            } else {
                cleaned
            }
            val array = JSONArray(unescaped)
            val result = mutableListOf<DetectedDomMedia>()
            val seen = hashSetOf<String>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val url = obj.optString("url")
                if ((!url.startsWith("http") && !url.startsWith("data:")) || !seen.add(url)) continue
                val typeStr = obj.optString("type", "VIDEO")
                val type = runCatching { MediaType.valueOf(typeStr) }.getOrDefault(MediaType.VIDEO)
                val mime = obj.optString("mime", "video/mp4")
                val label = obj.optString("label", type.displayLabel)
                result.add(DetectedDomMedia(url = url, mediaType = type, mimeType = mime, label = label))
            }
            result
        }.getOrDefault(emptyList())
    }

    companion object {
        const val START_PAGE_URL = "https://snaphub.local/home"

        const val START_PAGE_HTML = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <style>
                body {
                  margin: 0; padding: 32px 20px; font-family: sans-serif;
                  background: #0f101a; color: #f1f5f9; text-align: center;
                }
                .card {
                  max-width: 440px; margin: 24px auto; padding: 24px;
                  border-radius: 20px; background: #1c1e2e;
                  border: 1px solid rgba(148,163,184,0.18);
                }
                h2 { margin: 0 0 8px 0; font-size: 22px; }
                p { margin: 0 0 18px 0; color: #94a3b8; font-size: 14px; line-height: 1.5; }
                .grid { display: flex; flex-wrap: wrap; gap: 10px; justify-content: center; }
                a {
                  text-decoration: none; color: #e0e7ff; background: #312e81;
                  padding: 10px 14px; border-radius: 12px; font-size: 13px; font-weight: 600;
                }
              </style>
            </head>
            <body>
              <div class="card">
                <h2>Snaphub Browser</h2>
                <p>Masukkan tautan media sosial di bilah alamat atas atau pilih platform di bawah ini, lalu tekan <b>Pindai Media</b>.</p>
                <div class="grid">
                  <a href="https://commons.wikimedia.org/wiki/Category:Featured_videos">Wikimedia</a>
                  <a href="https://m.youtube.com">YouTube</a>
                  <a href="https://www.instagram.com">Instagram</a>
                  <a href="https://www.tiktok.com">TikTok</a>
                  <a href="https://x.com">X / Twitter</a>
                </div>
              </div>
            </body>
            </html>
        """

        const val DOM_MEDIA_SCANNER_JS = """
            (function() {
                var results = [];
                var seen = {};
                function pushItem(url, type, mime, label) {
                    if (!url || typeof url !== 'string') return;
                    if (url.indexOf('http') !== 0 && url.indexOf('data:image') !== 0) return;
                    if (seen[url]) return;
                    seen[url] = true;
                    results.push({ url: url, type: type, mime: mime, label: label });
                }
                document.querySelectorAll('video').forEach(function(v, idx) {
                    pushItem(v.currentSrc || v.src || v.getAttribute('data-src'), 'VIDEO', 'video/mp4', 'Video Pemutar #' + (idx + 1));
                    if (v.poster) pushItem(v.poster, 'IMAGE', 'image/jpeg', 'Poster Video #' + (idx + 1));
                    v.querySelectorAll('source').forEach(function(s) {
                        pushItem(s.src || s.getAttribute('data-src'), 'VIDEO', s.type || 'video/mp4', 'Video Source');
                    });
                });
                document.querySelectorAll('audio').forEach(function(a, idx) {
                    pushItem(a.currentSrc || a.src || a.getAttribute('data-src'), 'AUDIO', 'audio/mpeg', 'Audio Pemutar #' + (idx + 1));
                    a.querySelectorAll('source').forEach(function(s) {
                        pushItem(s.src || s.getAttribute('data-src'), 'AUDIO', s.type || 'audio/mpeg', 'Audio Source');
                    });
                });
                document.querySelectorAll('img').forEach(function(img) {
                    var src = img.currentSrc || img.src || img.getAttribute('data-src');
                    if (img.naturalWidth >= 220 && img.naturalHeight >= 180) {
                        pushItem(src, 'IMAGE', 'image/jpeg', 'Gambar HD (' + img.naturalWidth + 'x' + img.naturalHeight + ')');
                    }
                });
                document.querySelectorAll('a[href]').forEach(function(a) {
                    var href = a.href || '';
                    if (/\.(mp4|webm|mov|mp3|m4a|jpg|jpeg|png|webp)(\?|$)/i.test(href)) {
                        var t = /\.(mp3|m4a)/i.test(href) ? 'AUDIO' : (/\.(jpg|jpeg|png|webp)/i.test(href) ? 'IMAGE' : 'VIDEO');
                        pushItem(href, t, t === 'AUDIO' ? 'audio/mpeg' : (t === 'IMAGE' ? 'image/jpeg' : 'video/mp4'), 'Tautan Media Langsung');
                    }
                });
                return JSON.stringify(results.slice(0, 25));
            })();
        """

        fun factory(
            extractorRepository: MediaExtractorRepository,
            downloadCoordinator: DownloadCoordinator
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BrowserViewModel(extractorRepository, downloadCoordinator) as T
            }
        }
    }
}
