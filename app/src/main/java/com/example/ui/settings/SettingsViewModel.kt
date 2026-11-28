package com.example.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.preferences.DeviceStorageStats
import com.example.data.preferences.SettingsRepository
import com.example.data.preferences.StorageFolderConfig
import com.example.util.FormatUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PermissionStatusState(
    val notificationGranted: Boolean = false,
    val storageReady: Boolean = true,
    val storageStatusDetail: String = "MediaStore / SAF Aktif"
)

data class SettingsUiState(
    val storageConfig: StorageFolderConfig = StorageFolderConfig(),
    val permissionStatus: PermissionStatusState = PermissionStatusState(),
    val cacheSizeBytes: Long = 0L,
    val isClearingCache: Boolean = false,
    val deviceStorageStats: DeviceStorageStats = DeviceStorageStats(0L, 0L, 0L)
)

class SettingsViewModel(
    private val context: Context,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.storageConfig.collect { config ->
                _uiState.update { it.copy(storageConfig = config) }
                refreshPermissionsAndStorage()
            }
        }
        refreshDiagnostics()
    }

    fun refreshDiagnostics() {
        refreshPermissionsAndStorage()
        viewModelScope.launch {
            val cacheBytes = settingsRepository.calculateCacheSizeBytes()
            val stats = settingsRepository.getDeviceStorageStats()
            _uiState.update {
                it.copy(
                    cacheSizeBytes = cacheBytes,
                    deviceStorageStats = stats
                )
            }
        }
    }

    fun refreshPermissionsAndStorage() {
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val hasSaf = !_uiState.value.storageConfig.safTreeUri.isNullOrBlank()
        val legacyGranted = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val detail = when {
            hasSaf -> "Akses Folder SAF Diberikan"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> "MediaStore Siap (Tanpa Izin Luas)"
            legacyGranted -> "Izin Penyimpanan Diberikan"
            else -> "Izin Penyimpanan Belum Diberikan"
        }

        _uiState.update {
            it.copy(
                permissionStatus = PermissionStatusState(
                    notificationGranted = notifGranted,
                    storageReady = hasSaf || legacyGranted,
                    storageStatusDetail = detail
                )
            )
        }
    }

    fun onSafFolderSelected(uri: Uri) {
        viewModelScope.launch {
            val readable = FormatUtils.readableSafPath(uri)
            settingsRepository.setCustomSafFolder(uri, readable)
        }
    }

    fun resetDefaultFolder() {
        viewModelScope.launch {
            settingsRepository.resetDefaultFolder()
        }
    }

    fun toggleSystemDownloadManager(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPreferSystemDownloadManager(enabled)
        }
    }

    fun clearCache(onDone: (Long) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            val before = _uiState.value.cacheSizeBytes
            val after = settingsRepository.clearAllCache()
            val stats = settingsRepository.getDeviceStorageStats()
            _uiState.update {
                it.copy(
                    cacheSizeBytes = after,
                    isClearingCache = false,
                    deviceStorageStats = stats
                )
            }
            onDone((before - after).coerceAtLeast(0L))
        }
    }

    companion object {
        fun factory(context: Context, settingsRepository: SettingsRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(context.applicationContext, settingsRepository) as T
                }
            }
    }
}
