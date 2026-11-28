package com.example.ui.media

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.download.DownloadCoordinator
import com.example.data.local.DownloadEntity
import com.example.domain.model.MediaType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

enum class MediaSubTab {
    DOWNLOADING,
    COMPLETED
}

sealed interface MediaDialogState {
    data object None : MediaDialogState
    data class Preview(val item: DownloadEntity) : MediaDialogState
    data class FileInfo(val item: DownloadEntity) : MediaDialogState
}

data class MediaUiState(
    val selectedSubTab: MediaSubTab = MediaSubTab.DOWNLOADING,
    val selectedFilter: MediaType? = null,
    val activeDownloads: List<DownloadEntity> = emptyList(),
    val completedDownloads: List<DownloadEntity> = emptyList(),
    val dialogState: MediaDialogState = MediaDialogState.None
)

class MediaViewModel(
    private val downloadCoordinator: DownloadCoordinator
) : ViewModel() {

    private val selectedSubTab = MutableStateFlow(MediaSubTab.DOWNLOADING)
    private val selectedFilter = MutableStateFlow<MediaType?>(null)
    private val dialogState = MutableStateFlow<MediaDialogState>(MediaDialogState.None)

    val uiState: StateFlow<MediaUiState> = combine(
        selectedSubTab,
        selectedFilter,
        downloadCoordinator.activeDownloads,
        downloadCoordinator.completedDownloads,
        dialogState
    ) { tab, filter, active, completed, dialog ->
        val filteredCompleted = if (filter == null) {
            completed
        } else {
            completed.filter { it.mediaType == filter }
        }
        MediaUiState(
            selectedSubTab = tab,
            selectedFilter = filter,
            activeDownloads = active,
            completedDownloads = filteredCompleted,
            dialogState = dialog
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MediaUiState()
    )

    fun selectSubTab(tab: MediaSubTab) {
        selectedSubTab.value = tab
    }

    fun selectFilter(type: MediaType?) {
        selectedFilter.value = if (selectedFilter.value == type) null else type
    }

    fun pauseDownload(id: String) = downloadCoordinator.pauseDownload(id)

    fun resumeDownload(id: String) = downloadCoordinator.resumeDownload(id)

    fun cancelDownload(id: String) = downloadCoordinator.cancelDownload(id)

    fun deleteCompleted(item: DownloadEntity) = downloadCoordinator.deleteCompleted(item)

    fun openPreview(item: DownloadEntity) {
        dialogState.value = MediaDialogState.Preview(item)
    }

    fun openFileInfo(item: DownloadEntity) {
        dialogState.value = MediaDialogState.FileInfo(item)
    }

    fun closeDialog() {
        dialogState.value = MediaDialogState.None
    }

    fun buildOpenExternalIntent(item: DownloadEntity): Intent? =
        downloadCoordinator.buildOpenIntent(item)

    fun buildShareIntent(item: DownloadEntity): Intent? =
        downloadCoordinator.buildShareIntent(item)

    companion object {
        fun factory(downloadCoordinator: DownloadCoordinator): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MediaViewModel(downloadCoordinator) as T
                }
            }
    }
}
