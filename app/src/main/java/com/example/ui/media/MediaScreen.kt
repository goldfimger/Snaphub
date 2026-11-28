package com.example.ui.media

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.domain.model.MediaType
import com.example.ui.theme.AudioAccent
import com.example.ui.theme.ImageAccent
import com.example.ui.theme.SuccessAccent
import com.example.ui.theme.VideoAccent
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaScreen(
    viewModel: MediaViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Column(modifier = modifier.fillMaxSize()) {
        PrimaryTabRow(
            selectedTabIndex = state.selectedSubTab.ordinal
        ) {
            Tab(
                selected = state.selectedSubTab == MediaSubTab.DOWNLOADING,
                onClick = { viewModel.selectSubTab(MediaSubTab.DOWNLOADING) },
                text = {
                    val count = state.activeDownloads.size
                    val label = stringResource(R.string.media_tab_downloading)
                    Text(if (count > 0) "$label ($count)" else label)
                },
                modifier = Modifier.testTag("media_subtab_downloading")
            )
            Tab(
                selected = state.selectedSubTab == MediaSubTab.COMPLETED,
                onClick = { viewModel.selectSubTab(MediaSubTab.COMPLETED) },
                text = {
                    Text(stringResource(R.string.media_tab_completed))
                },
                modifier = Modifier.testTag("media_subtab_completed")
            )
        }

        when (state.selectedSubTab) {
            MediaSubTab.DOWNLOADING -> {
                if (state.activeDownloads.isEmpty()) {
                    EmptyMediaState(
                        icon = Icons.Rounded.Downloading,
                        title = "Tidak ada unduhan aktif",
                        subtitle = "Buka tab Browser atau bagikan tautan media sosial ke Snaphub untuk mulai mengunduh."
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(state.activeDownloads, key = { it.id }) { item ->
                            ActiveDownloadCard(
                                item = item,
                                onPause = { viewModel.pauseDownload(item.id) },
                                onResume = { viewModel.resumeDownload(item.id) },
                                onCancel = { viewModel.cancelDownload(item.id) }
                            )
                        }
                    }
                }
            }

            MediaSubTab.COMPLETED -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            FilterChip(
                                selected = state.selectedFilter == null,
                                onClick = { viewModel.selectFilter(null) },
                                label = { Text("Semua") }
                            )
                        }
                        MediaType.entries.forEach { type ->
                            item {
                                FilterChip(
                                    selected = state.selectedFilter == type,
                                    onClick = { viewModel.selectFilter(type) },
                                    label = { Text(type.displayLabel) }
                                )
                            }
                        }
                    }

                    if (state.completedDownloads.isEmpty()) {
                        EmptyMediaState(
                            icon = Icons.Rounded.DownloadDone,
                            title = "Belum ada media tersimpan",
                            subtitle = "Semua video, gambar, dan audio yang selesai diunduh akan muncul di galeri ini."
                        )
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(state.completedDownloads, key = { it.id }) { item ->
                                CompletedMediaCard(
                                    item = item,
                                    onOpenInApp = { viewModel.openPreview(item) },
                                    onShare = {
                                        val shareIntent = viewModel.buildShareIntent(item)
                                        if (shareIntent != null) {
                                            context.startActivity(
                                                Intent.createChooser(shareIntent, "Bagikan media")
                                            )
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Berkas tidak tersedia untuk dibagikan",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    onShowInfo = { viewModel.openFileInfo(item) },
                                    onDelete = { viewModel.deleteCompleted(item) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    when (val dialog = state.dialogState) {
        is MediaDialogState.None -> Unit
        is MediaDialogState.Preview -> {
            val item = dialog.item
            MediaPreviewDialog(
                item = item,
                onDismiss = viewModel::closeDialog,
                onOpenExternal = {
                    val intent = viewModel.buildOpenExternalIntent(item)
                    if (intent != null) {
                        runCatching { context.startActivity(intent) }.onFailure {
                            Toast.makeText(context, "Gagal membuka pemutar eksternal", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onShare = {
                    val shareIntent = viewModel.buildShareIntent(item)
                    if (shareIntent != null) {
                        context.startActivity(Intent.createChooser(shareIntent, "Bagikan media"))
                    }
                }
            )
        }
        is MediaDialogState.FileInfo -> {
            FileInfoDialog(
                item = dialog.item,
                onDismiss = viewModel::closeDialog
            )
        }
    }
}

@Composable
private fun ActiveDownloadCard(
    item: DownloadEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit
) {
    val isDownloading = item.status == DownloadStatus.DOWNLOADING || item.status == DownloadStatus.QUEUED
    val isFailed = item.status == DownloadStatus.FAILED

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("active_download_card_${item.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MediaTypeThumbnail(item = item)

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${item.platform} • ${item.qualityLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = if (isDownloading) onPause else onResume,
                    modifier = Modifier.testTag("toggle_download_btn_${item.id}")
                ) {
                    Icon(
                        imageVector = when {
                            isFailed -> Icons.Rounded.Refresh
                            isDownloading -> Icons.Rounded.Pause
                            else -> Icons.Rounded.PlayArrow
                        },
                        contentDescription = if (isDownloading) "Jeda" else "Lanjutkan"
                    )
                }

                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("cancel_download_btn_${item.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cancel,
                        contentDescription = "Batalkan",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (item.totalBytes > 0L && item.status != DownloadStatus.QUEUED) {
                LinearProgressIndicator(
                    progress = { item.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val statusText = when (item.status) {
                    DownloadStatus.QUEUED -> "Menunggu antrean…"
                    DownloadStatus.DOWNLOADING -> "${item.progressPercent}% • ${FormatUtils.formatSpeed(item.speedBytesPerSec)}"
                    DownloadStatus.PAUSED -> "Dijeda • ${item.progressPercent}%"
                    DownloadStatus.FAILED -> item.errorMessage ?: "Unduhan gagal"
                    else -> ""
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${FormatUtils.formatBytes(item.downloadedBytes)} / ${FormatUtils.formatBytes(item.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CompletedMediaCard(
    item: DownloadEntity,
    onOpenInApp: () -> Unit,
    onShare: () -> Unit,
    onShowInfo: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onOpenInApp)
            .testTag("completed_media_card_${item.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MediaTypeThumbnail(item = item, loadLocalVideoFrame = true)

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = SuccessAccent.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = item.qualityLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = SuccessAccent,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = FormatUtils.formatBytes(item.totalBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = item.displayPath ?: FormatUtils.formatDate(item.completedAt ?: item.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            FilledTonalButton(
                onClick = onOpenInApp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.testTag("open_media_btn_${item.id}")
            ) {
                Text("Open", style = MaterialTheme.typography.labelLarge)
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("more_options_btn_${item.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Opsi lainnya"
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Share") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Share, contentDescription = null)
                        },
                        onClick = {
                            menuExpanded = false
                            onShare()
                        },
                        modifier = Modifier.testTag("menu_share_${item.id}")
                    )
                    DropdownMenuItem(
                        text = { Text("Informasi File") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Info, contentDescription = null)
                        },
                        onClick = {
                            menuExpanded = false
                            onShowInfo()
                        },
                        modifier = Modifier.testTag("menu_info_${item.id}")
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Hapus",
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("menu_delete_${item.id}")
                    )
                }
            }
        }
    }
}

@Composable
private fun FileInfoDialog(
    item: DownloadEntity,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Rounded.Info, contentDescription = null)
        },
        title = {
            Text(
                text = "Informasi File",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("file_info_dialog")
            ) {
                FileInfoRow("Judul", item.title)
                FileInfoRow("Tipe", item.mediaType.displayLabel)
                FileInfoRow("Kualitas & Format", item.qualityLabel)
                FileInfoRow("Ukuran", FormatUtils.formatBytes(item.totalBytes))
                FileInfoRow("MIME Type", item.mimeType)
                FileInfoRow("Platform", item.platform)
                FileInfoRow("Lokasi", item.displayPath ?: item.localUri ?: "-")
                FileInfoRow("Sumber URL", item.sourceUrl)
                FileInfoRow("Selesai Pada", FormatUtils.formatDate(item.completedAt ?: item.createdAt))
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("close_file_info_btn")
            ) {
                Text("Tutup")
            }
        }
    )
}

@Composable
private fun FileInfoRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MediaTypeThumbnail(
    item: DownloadEntity,
    loadLocalVideoFrame: Boolean = false
) {
    val context = LocalContext.current
    val accent = when (item.mediaType) {
        MediaType.VIDEO -> VideoAccent
        MediaType.IMAGE -> ImageAccent
        MediaType.AUDIO -> AudioAccent
    }
    val fallbackIcon = when (item.mediaType) {
        MediaType.VIDEO -> Icons.Rounded.VideoFile
        MediaType.IMAGE -> Icons.Rounded.Image
        MediaType.AUDIO -> Icons.Rounded.AudioFile
    }

    val videoFrame by produceState<Bitmap?>(initialValue = null, item.localUri, loadLocalVideoFrame) {
        if (loadLocalVideoFrame && item.mediaType == MediaType.VIDEO && !item.localUri.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) {
                FormatUtils.extractVideoThumbnail(context, Uri.parse(item.localUri))
            }
        }
    }

    Box(
        modifier = Modifier
            .size(62.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) {
        when {
            videoFrame != null -> {
                Image(
                    bitmap = videoFrame!!.asImageBitmap(),
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            item.mediaType == MediaType.IMAGE && !item.localUri.isNullOrBlank() -> {
                AsyncImage(
                    model = Uri.parse(item.localUri),
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            }

            !item.thumbnailUrl.isNullOrBlank() -> {
                AsyncImage(
                    model = item.thumbnailUrl,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            }

            else -> {
                Icon(
                    imageVector = fallbackIcon,
                    contentDescription = item.mediaType.displayLabel,
                    tint = accent,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyMediaState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
            modifier = Modifier.size(80.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(38.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
