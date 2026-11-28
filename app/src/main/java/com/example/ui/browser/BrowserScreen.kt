package com.example.ui.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Build
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.MediaQualityBottomSheet

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onDownloadStarted: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(state.rendererRecoveredMessage) {
        if (state.rendererRecoveredMessage != null) {
            viewModel.clearRendererRecoveredMessage()
        }
    }

    fun navigateTo(rawInput: String) {
        val url = viewModel.resolveNavigationUrl(rawInput)
        focusManager.clearFocus()
        webViewRef?.loadUrl(url)
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Address & Controls Bar
            Surface(
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(
                            onClick = { webViewRef?.goBack() },
                            enabled = state.canGoBack,
                            modifier = Modifier.testTag("browser_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Kembali"
                            )
                        }

                        IconButton(
                            onClick = { webViewRef?.goForward() },
                            enabled = state.canGoForward,
                            modifier = Modifier.testTag("browser_forward_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = "Maju"
                            )
                        }

                        OutlinedTextField(
                            value = state.addressInput,
                            onValueChange = viewModel::onAddressInputChanged,
                            singleLine = true,
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.browser_url_hint),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Language,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            trailingIcon = {
                                if (state.addressInput.isNotEmpty()) {
                                    IconButton(
                                        onClick = { viewModel.onAddressInputChanged("") },
                                        modifier = Modifier.testTag("browser_clear_url_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Clear,
                                            contentDescription = "Bersihkan URL",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = { navigateTo(state.addressInput) }
                            ),
                            shape = RoundedCornerShape(24.dp),
                            textStyle = MaterialTheme.typography.labelMedium,
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("browser_url_input")
                        )

                        IconButton(
                            onClick = { webViewRef?.reload() },
                            modifier = Modifier.testTag("browser_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Muat Ulang"
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        items(state.bookmarks) { bookmark ->
                            FilterChip(
                                selected = state.currentUrl.contains(
                                    bookmark.url.removePrefix("https://").substringBefore("/"),
                                    ignoreCase = true
                                ),
                                onClick = { navigateTo(bookmark.url) },
                                label = {
                                    Text(
                                        text = bookmark.label,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            )
                        }
                    }
                }
            }

            if (state.isPageLoading) {
                LinearProgressIndicator(
                    progress = { (state.pageProgress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Embedded WebView with JS, DOM Media Sniffing & Crash-Safe Renderer Recovery
            key(state.webViewInstanceKey) {
                AndroidView(
                    factory = { context ->
                        WebView(context).apply {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
                            }
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                loadsImagesAutomatically = true
                                mediaPlaybackRequiresUserGesture = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                cacheMode = WebSettings.LOAD_DEFAULT
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                            }
                            setDownloadListener { downloadUrl, _, _, _, _ ->
                                if (!downloadUrl.isNullOrBlank()) {
                                    viewModel.scanAndOpenSheet(overrideUrl = downloadUrl)
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean = false

                                override fun onLoadResource(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) {
                                        viewModel.onNetworkMediaSniffed(url)
                                    }
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    if (!url.isNullOrBlank()) {
                                        viewModel.onPageStarted(url)
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) {
                                        viewModel.onPageFinished(
                                            url = url,
                                            title = view?.title,
                                            canBack = view?.canGoBack() == true,
                                            canForward = view?.canGoForward() == true
                                        )
                                        if (url != BrowserViewModel.START_PAGE_URL) {
                                            view?.evaluateJavascript(BrowserViewModel.DOM_MEDIA_SCANNER_JS) { result ->
                                                if (!result.isNullOrBlank()) {
                                                    viewModel.onDomMediaJsonReceived(result)
                                                }
                                            }
                                        }
                                    }
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?
                                ): Boolean {
                                    (view?.parent as? ViewGroup)?.removeView(view)
                                    runCatching { view?.destroy() }
                                    webViewRef = null
                                    viewModel.onRenderProcessCrashRecovered()
                                    return true
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    viewModel.onProgressChanged(
                                        progress = newProgress,
                                        canBack = view?.canGoBack() == true,
                                        canForward = view?.canGoForward() == true
                                    )
                                }
                            }
                            if (state.currentUrl == BrowserViewModel.START_PAGE_URL) {
                                loadDataWithBaseURL(
                                    BrowserViewModel.START_PAGE_URL,
                                    BrowserViewModel.START_PAGE_HTML,
                                    "text/html",
                                    "UTF-8",
                                    null
                                )
                            } else {
                                loadUrl(state.currentUrl)
                            }
                            webViewRef = this
                        }
                    },
                    update = { webView ->
                        webViewRef = webView
                    },
                    onRelease = { webView ->
                        webView.stopLoading()
                        webView.onPause()
                        webView.removeAllViews()
                        webView.destroy()
                        if (webViewRef == webView) {
                            webViewRef = null
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("browser_webview")
                )
            }
        }

        // Floating Action Button to scan DOM & open download quality BottomSheet
        ExtendedFloatingActionButton(
            onClick = {
                val wv = webViewRef
                if (wv != null) {
                    wv.evaluateJavascript(BrowserViewModel.DOM_MEDIA_SCANNER_JS) { result ->
                        if (!result.isNullOrBlank()) {
                            viewModel.onDomMediaJsonReceived(result)
                        }
                        viewModel.scanAndOpenSheet()
                    }
                } else {
                    viewModel.scanAndOpenSheet()
                }
            },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("browser_scan_fab")
        ) {
            BadgedBox(
                badge = {
                    if (state.detectedDomMedia.isNotEmpty()) {
                        Badge {
                            Text("${state.detectedDomMedia.size}")
                        }
                    }
                }
            ) {
                Icon(
                    imageVector = if (state.detectedDomMedia.isNotEmpty()) {
                        Icons.Rounded.Download
                    } else {
                        Icons.Rounded.TravelExplore
                    },
                    contentDescription = stringResource(R.string.browser_scan_fab)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(text = stringResource(R.string.browser_scan_fab))
        }
    }

    if (state.showQualitySheet) {
        MediaQualityBottomSheet(
            extractionResult = state.extractionResult,
            onDismiss = viewModel::dismissSheet,
            onRetry = { url -> viewModel.scanAndOpenSheet(overrideUrl = url) },
            onDownloadSelected = { media, option ->
                viewModel.startDownload(media, option)
                onDownloadStarted(media.title)
            }
        )
    }
}
