package com.example.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.download.DownloadCoordinator
import com.example.data.extractor.MediaExtractorRepository
import com.example.data.local.BrowserHistoryEntity
import com.example.data.local.BrowserHistoryRepository
import com.example.domain.model.DetectedDomMedia
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.ExtractionResult
import com.example.domain.model.MediaQualityOption
import com.example.domain.model.MediaType
import com.example.domain.model.StreamKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.net.URI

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
    val showHistorySheet: Boolean = false,
    val historySearchQuery: String = "",
    val extractionResult: ExtractionResult = ExtractionResult.Idle,
    val webViewInstanceKey: Int = 0,
    val consecutiveCrashCount: Int = 0,
    val rendererRecoveredMessage: String? = null,
    val bookmarks: List<QuickBookmark> = listOf(
        QuickBookmark("Wikimedia", "https://commons.wikimedia.org/wiki/Category:Featured_videos"),
        QuickBookmark("YouTube", "https://m.youtube.com"),
        QuickBookmark("Shorts", "https://m.youtube.com/shorts"),
        QuickBookmark("Instagram", "https://www.instagram.com"),
        QuickBookmark("TikTok", "https://www.tiktok.com"),
        QuickBookmark("X / Twitter", "https://x.com")
    )
)

class BrowserViewModel(
    private val extractorRepository: MediaExtractorRepository,
    private val downloadCoordinator: DownloadCoordinator,
    private val historyRepository: BrowserHistoryRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    val historyItems: StateFlow<List<BrowserHistoryEntity>> =
        (historyRepository?.history ?: flowOf(emptyList()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptyList()
            )

    private var lastRecordedUrl: String? = null
    private var lastRecordedAt: Long = 0L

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
        _uiState.update { state ->
            val urlChanged = state.currentUrl != url
            state.copy(
                currentUrl = url,
                addressInput = displayUrl,
                isPageLoading = url != START_PAGE_URL,
                detectedDomMedia = if (urlChanged) emptyList() else state.detectedDomMedia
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
        val resolvedTitle = title?.takeIf { t -> t.isNotBlank() && t != "about:blank" }
        _uiState.update {
            it.copy(
                currentUrl = url,
                addressInput = displayUrl,
                pageTitle = resolvedTitle ?: it.pageTitle,
                isPageLoading = false,
                pageProgress = 100,
                consecutiveCrashCount = 0,
                canGoBack = canBack,
                canGoForward = canForward
            )
        }
        recordHistoryIfEligible(url = url, title = resolvedTitle)
    }

    fun onSpaUrlChanged(url: String, title: String?, canBack: Boolean, canForward: Boolean) {
        val displayUrl = if (url == START_PAGE_URL) "" else url
        val resolvedTitle = title?.takeIf { t -> t.isNotBlank() && t != "about:blank" }
        _uiState.update { state ->
            val urlChanged = state.currentUrl != url
            state.copy(
                currentUrl = url,
                addressInput = displayUrl,
                pageTitle = resolvedTitle ?: state.pageTitle,
                canGoBack = canBack,
                canGoForward = canForward,
                detectedDomMedia = if (urlChanged) emptyList() else state.detectedDomMedia
            )
        }
        recordHistoryIfEligible(url = url, title = resolvedTitle)
    }

    private fun recordHistoryIfEligible(url: String, title: String?) {
        val repo = historyRepository ?: return
        if (url == START_PAGE_URL || !url.startsWith("http")) return
        val now = System.currentTimeMillis()
        if (url == lastRecordedUrl && now - lastRecordedAt < 3500L) return

        lastRecordedUrl = url
        lastRecordedAt = now

        val domain = runCatching {
            URI(url).host?.removePrefix("www.").orEmpty()
        }.getOrDefault("").ifBlank { "Web" }
        val finalTitle = title?.takeIf { it.isNotBlank() } ?: domain

        viewModelScope.launch {
            repo.recordVisit(url = url, title = finalTitle, domain = domain)
        }
    }

    fun openHistorySheet() {
        _uiState.update { it.copy(showHistorySheet = true, historySearchQuery = "") }
    }

    fun dismissHistorySheet() {
        _uiState.update { it.copy(showHistorySheet = false) }
    }

    fun onHistorySearchChanged(query: String) {
        _uiState.update { it.copy(historySearchQuery = query) }
    }

    fun deleteHistoryItem(id: Long) {
        val repo = historyRepository ?: return
        viewModelScope.launch {
            repo.deleteById(id)
        }
    }

    fun clearAllHistory() {
        val repo = historyRepository ?: return
        viewModelScope.launch {
            repo.clearAll()
        }
    }

    fun onRenderProcessCrashRecovered() {
        _uiState.update { state ->
            val nextCrashes = state.consecutiveCrashCount + 1
            val resetToHome = nextCrashes >= 2 && state.currentUrl != START_PAGE_URL
            state.copy(
                webViewInstanceKey = state.webViewInstanceKey + 1,
                currentUrl = if (resetToHome) START_PAGE_URL else state.currentUrl,
                addressInput = if (resetToHome) "" else state.addressInput,
                consecutiveCrashCount = if (resetToHome) 0 else nextCrashes,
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
        val item = sniffNetworkMediaUrl(resourceUrl) ?: return
        _uiState.update { state ->
            if (state.detectedDomMedia.any { it.url == item.url }) {
                state
            } else {
                val updated = if (item.mediaType == MediaType.VIDEO) {
                    listOf(item) + state.detectedDomMedia
                } else {
                    state.detectedDomMedia + item
                }
                state.copy(detectedDomMedia = updated.take(30))
            }
        }
    }

    fun scanAndOpenSheet(
        overrideUrl: String? = null,
        useLiveDomHints: Boolean = true
    ) {
        val targetUrl = overrideUrl ?: _uiState.value.currentUrl
        val domHints = if (useLiveDomHints) _uiState.value.detectedDomMedia else emptyList()
        val titleHint = if (useLiveDomHints) _uiState.value.pageTitle else null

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
                val isDrm = obj.optBoolean("isDrmProtected", false)
                if (!isDrm && (!url.startsWith("http") && !url.startsWith("data:"))) continue
                if (url.startsWith("blob:", ignoreCase = true) || !seen.add(url)) continue
                val typeStr = obj.optString("type", "VIDEO")
                val type = runCatching { MediaType.valueOf(typeStr) }.getOrDefault(MediaType.VIDEO)
                val streamKindStr = obj.optString("streamKind", "DIRECT")
                val streamKind = runCatching { StreamKind.valueOf(streamKindStr) }.getOrDefault(StreamKind.DIRECT)
                val mime = obj.optString("mime", "video/mp4")
                val label = obj.optString("label", type.displayLabel)
                result.add(
                    DetectedDomMedia(
                        url = url,
                        mediaType = type,
                        mimeType = mime,
                        label = label,
                        streamKind = streamKind,
                        isDrmProtected = isDrm
                    )
                )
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
                  <a href="https://m.youtube.com/shorts">Shorts</a>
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
                function isDrmUrl(u) {
                    var low = (u || '').toLowerCase();
                    return low.indexOf('widevine') !== -1 || low.indexOf('playready') !== -1 ||
                        low.indexOf('clearkey') !== -1 || low.indexOf('drmlicense') !== -1;
                }
                function inferKind(u) {
                    var low = (u || '').toLowerCase();
                    if (isDrmUrl(low)) return 'DRM_PROTECTED';
                    if (low.indexOf('.m3u8') !== -1 || low.indexOf('format=m3u8') !== -1) return 'HLS_MANIFEST';
                    if (low.indexOf('.mpd') !== -1 || low.indexOf('format=mpd') !== -1) return 'DASH_MANIFEST';
                    return 'DIRECT';
                }
                function pushItem(url, type, mime, label) {
                    if (!url || typeof url !== 'string') return;
                    if (url.indexOf('blob:') === 0) return;
                    if (url.indexOf('http') !== 0 && url.indexOf('data:image') !== 0) return;
                    if (seen[url]) return;
                    seen[url] = true;
                    var kind = inferKind(url);
                    results.push({
                        url: url,
                        type: type,
                        mime: mime,
                        label: label,
                        streamKind: kind,
                        isDrmProtected: kind === 'DRM_PROTECTED'
                    });
                }
                document.querySelectorAll('video').forEach(function(v, idx) {
                    var src = v.currentSrc || v.src || v.getAttribute('data-src');
                    if (v.mediaKeys) {
                        results.push({
                            url: src || window.location.href + '#drm-' + idx,
                            type: 'VIDEO',
                            mime: 'video/mp4',
                            label: 'Video Terproteksi DRM',
                            streamKind: 'DRM_PROTECTED',
                            isDrmProtected: true
                        });
                    } else {
                        pushItem(src, 'VIDEO', 'video/mp4', 'Video Pemutar #' + (idx + 1));
                    }
                    if (v.poster) pushItem(v.poster, 'IMAGE', 'image/jpeg', 'Poster Video #' + (idx + 1));
                    v.querySelectorAll('source').forEach(function(s) {
                        var sSrc = s.src || s.getAttribute('data-src');
                        pushItem(sSrc, 'VIDEO', s.type || 'video/mp4', 'Video Source');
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
                    if (/\.(mp4|webm|mov|m3u8|mpd|mp3|m4a|jpg|jpeg|png|webp)(\?|$)/i.test(href)) {
                        var t = /\.(mp3|m4a)/i.test(href) ? 'AUDIO' : (/\.(jpg|jpeg|png|webp)/i.test(href) ? 'IMAGE' : 'VIDEO');
                        var m = /\.m3u8/i.test(href) ? 'application/x-mpegURL' : (/\.mpd/i.test(href) ? 'application/dash+xml' : (t === 'AUDIO' ? 'audio/mpeg' : (t === 'IMAGE' ? 'image/jpeg' : 'video/mp4')));
                        pushItem(href, t, m, /\.m3u8|\.mpd/i.test(href) ? 'Manifest Streaming' : 'Tautan Media Langsung');
                    }
                });
                if (window.performance && performance.getEntriesByType) {
                    performance.getEntriesByType('resource').forEach(function(entry) {
                        var u = entry.name || '';
                        if (/\.(mp4|webm|m3u8|mpd|mp3|m4a)(\?|$)/i.test(u)) {
                            var t = /\.(mp3|m4a)/i.test(u) ? 'AUDIO' : 'VIDEO';
                            var m = /\.m3u8/i.test(u) ? 'application/x-mpegURL' : (/\.mpd/i.test(u) ? 'application/dash+xml' : (t === 'AUDIO' ? 'audio/mpeg' : 'video/mp4'));
                            pushItem(u, t, m, /\.m3u8/i.test(u) ? 'HLS Manifest (.m3u8)' : (/\.mpd/i.test(u) ? 'DASH Manifest (.mpd)' : 'Resource Media Terdeteksi'));
                        }
                    });
                }
                return JSON.stringify(results.slice(0, 25));
            })();
        """

        fun sniffNetworkMediaUrl(resourceUrl: String): DetectedDomMedia? {
            val lowerFull = resourceUrl.lowercase()
            if (lowerFull.startsWith("blob:") || lowerFull.startsWith("data:") || lowerFull.startsWith("javascript:")) {
                return null
            }
            val lowerPath = resourceUrl.substringBefore("?").lowercase()

            if ("widevine" in lowerFull || "playready" in lowerFull || "clearkey" in lowerFull ||
                "drmlicense" in lowerFull || "/license?" in lowerFull
            ) {
                return DetectedDomMedia(
                    url = resourceUrl,
                    mediaType = MediaType.VIDEO,
                    mimeType = "video/mp4",
                    label = "Media Dilindungi DRM",
                    streamKind = StreamKind.DRM_PROTECTED,
                    isDrmProtected = true
                )
            }

            val isHls = lowerPath.endsWith(".m3u8") || "format=m3u8" in lowerFull || "mime=application/vnd.apple.mpegurl" in lowerFull
            val isDash = lowerPath.endsWith(".mpd") || "format=mpd" in lowerFull || "mime=application/dash+xml" in lowerFull

            val mediaType = when {
                isHls || isDash -> MediaType.VIDEO
                "googlevideo.com/videoplayback" in lowerFull -> {
                    if ("mime=audio" in lowerFull || "mime%3daudio" in lowerFull) MediaType.AUDIO else MediaType.VIDEO
                }
                "video.twimg.com/" in lowerFull && (".mp4" in lowerPath || ".m3u8" in lowerPath) -> MediaType.VIDEO
                ("cdninstagram.com" in lowerFull || "fbcdn.net" in lowerFull || "tiktokcdn.com" in lowerFull) &&
                    (".mp4" in lowerFull || "mime_type=video" in lowerFull) -> MediaType.VIDEO
                lowerPath.endsWith(".mp4") || lowerPath.endsWith(".webm") || lowerPath.endsWith(".mov") -> MediaType.VIDEO
                lowerPath.endsWith(".mp3") || lowerPath.endsWith(".m4a") || lowerPath.endsWith(".ogg") ||
                    lowerPath.endsWith(".wav") -> MediaType.AUDIO
                lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg") || lowerPath.endsWith(".png") ||
                    lowerPath.endsWith(".webp") -> MediaType.IMAGE
                else -> return null
            }

            // Strip range/rbuf query params on googlevideo chunk URLs so the full stream downloads
            val cleanedUrl = if ("googlevideo.com/videoplayback" in lowerFull) {
                resourceUrl
                    .replace(Regex("[?&]range=[^&]*"), "")
                    .replace(Regex("[?&]rn=[^&]*"), "")
                    .replace(Regex("[?&]rbuf=[^&]*"), "")
                    .replace("videoplayback&", "videoplayback?")
            } else {
                resourceUrl
            }

            val streamKind = when {
                isHls -> StreamKind.HLS_MANIFEST
                isDash -> StreamKind.DASH_MANIFEST
                else -> StreamKind.DIRECT
            }

            val mime = when {
                isHls -> "application/x-mpegURL"
                isDash -> "application/dash+xml"
                mediaType == MediaType.VIDEO -> if (lowerPath.endsWith(".webm")) "video/webm" else "video/mp4"
                mediaType == MediaType.AUDIO -> if (lowerPath.endsWith(".m4a") || "mime=audio" in lowerFull) "audio/mp4" else "audio/mpeg"
                else -> if (lowerPath.endsWith(".png")) "image/png" else "image/jpeg"
            }

            val label = when {
                isHls -> "HLS Manifest (.m3u8)"
                isDash -> "DASH Manifest (.mpd)"
                "googlevideo.com" in lowerFull -> "YouTube ${mediaType.displayLabel} Stream"
                else -> "Stream ${mediaType.displayLabel} (Live)"
            }

            return DetectedDomMedia(
                url = cleanedUrl,
                mediaType = mediaType,
                mimeType = mime,
                label = label,
                streamKind = streamKind,
                isDrmProtected = false
            )
        }

        fun factory(
            extractorRepository: MediaExtractorRepository,
            downloadCoordinator: DownloadCoordinator,
            historyRepository: BrowserHistoryRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BrowserViewModel(extractorRepository, downloadCoordinator, historyRepository) as T
            }
        }
    }
}
