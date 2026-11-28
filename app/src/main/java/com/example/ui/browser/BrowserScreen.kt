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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.BrowserHistoryEntity
import com.example.ui.components.MediaQualityBottomSheet
import com.example.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onDownloadStarted: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val historyItems by viewModel.historyItems.collectAsStateWithLifecycle()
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

                        IconButton(
                            onClick = viewModel::openHistorySheet,
                            modifier = Modifier.testTag("browser_history_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = "Riwayat Browser"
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
                                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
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
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    safeBrowsingEnabled = false
                                }
                            }
                            setDownloadListener { downloadUrl, _, _, _, _ ->
                                if (!downloadUrl.isNullOrBlank()) {
                                    viewModel.scanAndOpenSheet(
                                        overrideUrl = downloadUrl,
                                        useLiveDomHints = false
                                    )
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

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    if (!url.isNullOrBlank() && url != BrowserViewModel.START_PAGE_URL) {
                                        viewModel.onSpaUrlChanged(
                                            url = url,
                                            title = view?.title,
                                            canBack = view?.canGoBack() == true,
                                            canForward = view?.canGoForward() == true
                                        )
                                        view?.evaluateJavascript(BrowserViewModel.DOM_MEDIA_SCANNER_JS) { result ->
                                            if (!result.isNullOrBlank()) {
                                                viewModel.onDomMediaJsonReceived(result)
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
                        runCatching {
                            webView.stopLoading()
                            webView.onPause()
                            webView.removeAllViews()
                            webView.destroy()
                        }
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
                    val liveUrl = wv.url?.takeIf { it.startsWith("http") }
                    wv.evaluateJavascript(BrowserViewModel.DOM_MEDIA_SCANNER_JS) { result ->
                        if (!result.isNullOrBlank()) {
                            viewModel.onDomMediaJsonReceived(result)
                        }
                        viewModel.scanAndOpenSheet(
                            overrideUrl = liveUrl,
                            useLiveDomHints = true
                        )
                    }
                } else {
                    viewModel.scanAndOpenSheet(useLiveDomHints = true)
                }
            },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("browser_scan_fab")
        ) {
            val playableCount = state.detectedDomMedia.count { !it.isDrmProtected }
            BadgedBox(
                badge = {
                    if (playableCount > 0) {
                        Badge {
                            Text("$playableCount")
                        }
                    }
                }
            ) {
                Icon(
                    imageVector = if (playableCount > 0) {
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
            onRetry = { url -> viewModel.scanAndOpenSheet(overrideUrl = url, useLiveDomHints = true) },
            onDownloadSelected = { media, option ->
                viewModel.startDownload(media, option)
                onDownloadStarted(media.title)
            }
        )
    }

    if (state.showHistorySheet) {
        BrowserHistoryBottomSheet(
            items = historyItems,
            searchQuery = state.historySearchQuery,
            onSearchQueryChange = viewModel::onHistorySearchChanged,
            onItemClick = { item ->
                viewModel.dismissHistorySheet()
                navigateTo(item.url)
            },
            onDeleteItem = { item -> viewModel.deleteHistoryItem(item.id) },
            onClearAll = viewModel::clearAllHistory,
            onDismiss = viewModel::dismissHistorySheet
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserHistoryBottomSheet(
    items: List<BrowserHistoryEntity>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onItemClick: (BrowserHistoryEntity) -> Unit,
    onDeleteItem: (BrowserHistoryEntity) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val filteredItems = remember(items, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) items
        else items.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.url.contains(q, ignoreCase = true) ||
                it.domain.contains(q, ignoreCase = true)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("browser_history_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Riwayat Browser",
                        style = MaterialTheme.typography.titleLarge
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (items.isNotEmpty()) {
                        TextButton(
                            onClick = onClearAll,
                            modifier = Modifier.testTag("history_clear_all_button")
                        ) {
                            Text(
                                text = "Hapus Semua",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("history_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Tutup Riwayat"
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                placeholder = { Text("Cari riwayat atau URL…") },
                leadingIcon = {
                    Icon(Icons.Rounded.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Bersihkan pencarian")
                        }
                    }
                },
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("history_search_input")
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (filteredItems.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (items.isEmpty()) "Belum ada riwayat penjelajahan" else "Tidak ada hasil yang cocok",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (items.isEmpty()) {
                            "Halaman web atau media sosial yang Anda kunjungi akan tersimpan otomatis di sini."
                        } else {
                            "Coba kata kunci pencarian lain."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filteredItems, key = { it.id }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onItemClick(entry) }
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                                .testTag("history_item_${entry.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = entry.domain.firstOrNull()?.uppercaseChar()?.toString() ?: "W",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = entry.url,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${entry.domain} • ${FormatUtils.formatDate(entry.visitedAt)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            IconButton(
                                onClick = { onDeleteItem(entry) },
                                modifier = Modifier.testTag("history_delete_${entry.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Hapus riwayat",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
                    }
                }
            }
        }
    }
}
