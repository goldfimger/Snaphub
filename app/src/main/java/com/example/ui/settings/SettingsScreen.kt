package com.example.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SettingsApplications
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VolunteerActivism
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.ui.theme.SuccessAccent
import com.example.ui.theme.WarningAccent
import com.example.util.FormatUtils

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showQrisDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refreshDiagnostics()
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, flags)
            }
            viewModel.onSafFolderSelected(uri)
            onShowMessage("Folder penyimpanan diperbarui")
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissionsAndStorage()
        onShowMessage(
            if (granted) "Izin notifikasi diaktifkan" else "Izin notifikasi ditolak"
        )
    }

    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissionsAndStorage()
        onShowMessage(
            if (granted) "Izin penyimpanan diaktifkan" else "Izin penyimpanan ditolak"
        )
    }

    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Lokasi Penyimpanan (SAF / MediaStore)
        item {
            SettingsSectionCard(
                icon = Icons.Rounded.FolderOpen,
                title = stringResource(R.string.settings_storage_location)
            ) {
                Text(
                    text = "Folder Aktif",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.storageConfig.displayPath,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .padding(12.dp)
                            .testTag("settings_storage_path_text")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { safFolderLauncher.launch(null) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_change_folder_button")
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_change_folder))
                    }

                    if (state.storageConfig.safTreeUri != null) {
                        OutlinedButton(
                            onClick = {
                                viewModel.resetDefaultFolder()
                                onShowMessage("Lokasi penyimpanan dikembalikan ke default Snaphub")
                            },
                            modifier = Modifier.testTag("settings_reset_folder_button")
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_reset_folder))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Gunakan Android DownloadManager",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Serahkan unduhan standar ke sistem DownloadManager bila folder default aktif",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = state.storageConfig.preferSystemDownloadManager,
                        onCheckedChange = viewModel::toggleSystemDownloadManager,
                        modifier = Modifier.testTag("settings_system_dm_switch")
                    )
                }
            }
        }

        // 2. Manajemen Izin (Permissions)
        item {
            SettingsSectionCard(
                icon = Icons.Rounded.Security,
                title = stringResource(R.string.settings_permissions)
            ) {
                PermissionRow(
                    title = "Notifikasi Unduhan",
                    statusLabel = if (state.permissionStatus.notificationGranted) "Diizinkan" else "Belum Diizinkan",
                    isGranted = state.permissionStatus.notificationGranted,
                    actionLabel = if (state.permissionStatus.notificationGranted) "Pengaturan" else "Minta Izin",
                    onActionClick = {
                        if (!state.permissionStatus.notificationGranted &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            openAppSettings()
                        }
                    },
                    testTag = "settings_notif_permission_btn"
                )

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Spacer(modifier = Modifier.height(10.dp))

                PermissionRow(
                    title = "Akses Penyimpanan & Folder",
                    statusLabel = state.permissionStatus.storageStatusDetail,
                    isGranted = state.permissionStatus.storageReady,
                    actionLabel = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !state.permissionStatus.storageReady) {
                        "Minta Izin"
                    } else {
                        "Pilih SAF"
                    },
                    onActionClick = {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !state.permissionStatus.storageReady) {
                            legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        } else {
                            safFolderLauncher.launch(null)
                        }
                    },
                    testTag = "settings_storage_permission_btn"
                )

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = ::openAppSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_open_app_info_btn")
                ) {
                    Icon(Icons.Rounded.SettingsApplications, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Buka Pengaturan Aplikasi")
                }
            }
        }

        // 3. Manajemen Cache
        item {
            SettingsSectionCard(
                icon = Icons.Rounded.CleaningServices,
                title = stringResource(R.string.settings_cache)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ukuran Cache WebView & Temp",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = FormatUtils.formatBytes(state.cacheSizeBytes),
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.testTag("settings_cache_size_text")
                        )
                    }

                    FilledTonalButton(
                        onClick = {
                            viewModel.clearCache { cleared ->
                                onShowMessage("Cache dibersihkan (${FormatUtils.formatBytes(cleared)})")
                            }
                        },
                        enabled = !state.isClearingCache,
                        modifier = Modifier.testTag("settings_clear_cache_button")
                    ) {
                        if (state.isClearingCache) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_clear_cache))
                    }
                }
            }
        }

        // 4. Informasi Storage Perangkat
        item {
            SettingsSectionCard(
                icon = Icons.Rounded.Storage,
                title = stringResource(R.string.settings_device_storage)
            ) {
                val stats = state.deviceStorageStats
                val usedFraction = stats.usedFraction
                val usedColor = if (usedFraction > 0.85f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                val trackColor = MaterialTheme.colorScheme.surface

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                ) {
                    drawRoundRect(
                        color = trackColor,
                        topLeft = Offset.Zero,
                        size = size,
                        cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                    )
                    if (usedFraction > 0f) {
                        drawRoundRect(
                            color = usedColor,
                            topLeft = Offset.Zero,
                            size = Size(width = size.width * usedFraction, height = size.height),
                            cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    StorageLegendItem(
                        label = "Terpakai",
                        value = FormatUtils.formatBytes(stats.usedBytes),
                        dotColor = usedColor
                    )
                    StorageLegendItem(
                        label = "Tersedia",
                        value = FormatUtils.formatBytes(stats.availableBytes),
                        dotColor = SuccessAccent
                    )
                    StorageLegendItem(
                        label = "Total",
                        value = FormatUtils.formatBytes(stats.totalBytes),
                        dotColor = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }

        // 5. Tentang Aplikasi, Developer Goldfimger & Tombol Donate (QRIS)
        item {
            SettingsSectionCard(
                icon = Icons.Rounded.Info,
                title = stringResource(R.string.settings_about)
            ) {
                Text(
                    text = "${stringResource(R.string.app_name)} v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Pengunduh video, gambar, dan audio media sosial berbasis Material You dengan Browser bawaan, Share Pop-up, dan Download Manager.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Developer",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.settings_developer_name),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.testTag("settings_developer_name")
                        )
                    }

                    Button(
                        onClick = { showQrisDialog = true },
                        modifier = Modifier.testTag("settings_donate_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VolunteerActivism,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_donate))
                    }
                }
            }
        }
    }

    if (showQrisDialog) {
        QrisDonateDialog(
            onCloseClicked = { showQrisDialog = false }
        )
    }
}

@Composable
private fun QrisDonateDialog(
    onCloseClicked: () -> Unit
) {
    val context = LocalContext.current
    val customQrisResId = remember {
        context.resources.getIdentifier("qris_donate", "drawable", context.packageName)
    }

    Dialog(
        onDismissRequest = { /* Hanya dapat ditutup melalui tombol X */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 8.dp,
            color = Color.White,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .testTag("qris_donate_dialog")
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                // Red diagonal QRIS frame accents matching QRIS.jpg
                Canvas(modifier = Modifier.matchParentSize()) {
                    val leftTriangle = Path().apply {
                        moveTo(0f, size.height * 0.28f)
                        lineTo(size.width * 0.16f, size.height * 0.45f)
                        lineTo(0f, size.height * 0.56f)
                        close()
                    }
                    drawPath(path = leftTriangle, color = Color(0xFFDC2626))

                    val bottomRightTriangle = Path().apply {
                        moveTo(size.width, size.height * 0.78f)
                        lineTo(size.width, size.height)
                        lineTo(size.width * 0.56f, size.height)
                        close()
                    }
                    drawPath(path = bottomRightTriangle, color = Color(0xFFDC2626))
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Pembayaran QRIS",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            color = Color(0xFF111827)
                        )
                        IconButton(
                            onClick = onCloseClicked,
                            modifier = Modifier.testTag("qris_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Tutup QRIS",
                                tint = Color(0xFF4B5563)
                            )
                        }
                    }

                    if (customQrisResId != 0) {
                        androidx.compose.foundation.Image(
                            painter = painterResource(id = customQrisResId),
                            contentDescription = "QRIS Pembayaran",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .testTag("qris_qr_code")
                        )
                    } else {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "QRIS",
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 1.sp
                                    ),
                                    color = Color(0xFF111827)
                                )
                                Text(
                                    text = "QR Code Standar\nPembayaran Nasional",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        lineHeight = 13.sp
                                    ),
                                    color = Color(0xFF1F2937)
                                )
                            }
                            Text(
                                text = "GPN",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                                color = Color(0xFF1E3A8A)
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "Developer Aplikasi, Service",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            color = Color(0xFF111827),
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "NMID : ID1026646301782",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF374151)
                        )
                        Spacer(modifier = Modifier.height(14.dp))

                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.padding(4.dp)
                        ) {
                            QrisMatrixCanvas(
                                modifier = Modifier
                                    .size(220.dp)
                                    .padding(8.dp)
                                    .testTag("qris_qr_code")
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Dicetak oleh: 93600915",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF6B7280)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QrisMatrixCanvas(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val grid = 25
        val cell = size.width / grid

        fun isFinder(r: Int, c: Int): Boolean {
            val inTopLeft = r < 7 && c < 7
            val inTopRight = r < 7 && c >= grid - 7
            val inBottomLeft = r >= grid - 7 && c < 7
            if (!inTopLeft && !inTopRight && !inBottomLeft) return false
            val lr = if (r >= grid - 7) r - (grid - 7) else r
            val lc = if (c >= grid - 7) c - (grid - 7) else c
            return lr == 0 || lr == 6 || lc == 0 || lc == 6 || (lr in 2..4 && lc in 2..4)
        }

        fun isFinderArea(r: Int, c: Int): Boolean {
            return (r < 8 && c < 8) || (r < 8 && c >= grid - 8) || (r >= grid - 8 && c < 8)
        }

        drawRect(color = Color.White, size = size)

        for (r in 0 until grid) {
            for (c in 0 until grid) {
                val filled = when {
                    isFinderArea(r, c) -> isFinder(r, c)
                    r == 6 || c == 6 -> (r + c) % 2 == 0
                    r in 10..14 && c in 10..14 -> {
                        val dr = r - 12
                        val dc = c - 12
                        kotlin.math.abs(dr) == 2 || kotlin.math.abs(dc) == 2 || (dr == 0 && dc == 0)
                    }
                    else -> ((r * 31 + c * 17 + r * c) % 5) in setOf(0, 2, 3)
                }
                if (filled) {
                    drawRect(
                        color = Color(0xFF0F172A),
                        topLeft = Offset(c * cell, r * cell),
                        size = Size(cell + 0.5f, cell + 0.5f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    statusLabel: String,
    isGranted: Boolean,
    actionLabel: String,
    onActionClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isGranted) SuccessAccent else WarningAccent)
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        FilledTonalButton(
            onClick = onActionClick,
            modifier = Modifier.testTag(testTag)
        ) {
            Text(actionLabel)
        }
    }
}

@Composable
private fun StorageLegendItem(
    label: String,
    value: String,
    dotColor: androidx.compose.ui.graphics.Color
) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall
        )
    }
}
