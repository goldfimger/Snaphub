package com.example.data.download

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.local.DownloadDao
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.preferences.SettingsRepository
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.ExtractedMediaInfo
import com.example.domain.model.MediaQualityOption
import com.example.util.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class DownloadCoordinator(
    private val context: Context,
    private val dao: DownloadDao,
    private val settingsRepository: SettingsRepository,
    private val engineRegistry: DownloadEngineRegistry? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workManager = WorkManager.getInstance(context)

    val activeDownloads: Flow<List<DownloadEntity>> = dao.observeActiveDownloads()
    val completedDownloads: Flow<List<DownloadEntity>> = dao.observeCompletedDownloads()
    val runningCount: Flow<Int> = dao.observeRunningCount()

    fun enqueueDownload(media: ExtractedMediaInfo, option: MediaQualityOption): String {
        val downloadId = UUID.randomUUID().toString()
        val qualityLabel = "${option.qualityTag} • ${option.formatExtension.uppercase()}"
        val headersJson = if (option.headers.isNotEmpty()) {
            JSONObject(option.headers).toString()
        } else {
            null
        }

        val entity = DownloadEntity(
            id = downloadId,
            title = media.title,
            sourceUrl = media.sourceUrl,
            streamUrl = option.streamUrl,
            platform = media.platformName,
            mediaType = option.mediaType,
            qualityLabel = qualityLabel,
            formatExtension = option.formatExtension,
            mimeType = option.mimeType,
            thumbnailUrl = media.thumbnailUrl,
            totalBytes = option.estimatedSizeBytes,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            status = DownloadStatus.QUEUED,
            engineType = option.engineType,
            formatId = option.formatId,
            formatSelector = option.formatSelector,
            audioStreamUrl = option.audioStreamUrl,
            videoCodec = option.videoCodec,
            audioCodec = option.audioCodec,
            requiresMerge = option.requiresMerge,
            requiresAudioExtraction = option.requiresAudioExtraction,
            targetAudioFormat = option.targetAudioFormat,
            requestHeadersJson = headersJson
        )

        scope.launch {
            val duplicate = dao.findActiveDuplicate(media.sourceUrl, option.mediaType, qualityLabel)
            if (duplicate != null) {
                return@launch
            }

            val config = settingsRepository.storageConfig.first()
            val canUseSystemDm = config.preferSystemDownloadManager &&
                config.safTreeUri == null &&
                option.engineType == DownloadEngineType.DIRECT_HTTP &&
                !option.requiresMerge &&
                !option.requiresAudioExtraction &&
                option.headers.isEmpty() &&
                option.streamUrl.startsWith("http")

            if (canUseSystemDm) {
                enqueueViaAndroidDownloadManager(entity)
            } else {
                dao.upsert(entity)
                scheduleWork(downloadId)
            }
        }
        return downloadId
    }

    private fun scheduleWork(downloadId: String) {
        val workRequest = OneTimeWorkRequestBuilder<MediaDownloadWorker>()
            .setInputData(workDataOf(MediaDownloadWorker.KEY_DOWNLOAD_ID to downloadId))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                15L,
                TimeUnit.SECONDS
            )
            .addTag("snaphub_dl_$downloadId")
            .build()

        workManager.enqueueUniqueWork(
            "snaphub_work_$downloadId",
            ExistingWorkPolicy.KEEP,
            workRequest
        )
    }

    private suspend fun enqueueViaAndroidDownloadManager(entity: DownloadEntity) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val fileName = FormatUtils.sanitizeFileName(entity.title, entity.formatExtension)
        val request = DownloadManager.Request(Uri.parse(entity.streamUrl))
            .setTitle(entity.title)
            .setDescription("Snaphub (${entity.platform})")
            .setMimeType(entity.mimeType)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Snaphub/$fileName")

        runCatching { dm.enqueue(request) }.onSuccess {
            dao.upsert(entity.copy(status = DownloadStatus.DOWNLOADING))
        }.onFailure {
            dao.upsert(entity)
            scheduleWork(entity.id)
        }
    }

    fun pauseDownload(downloadId: String) {
        scope.launch {
            dao.updateStatus(downloadId, DownloadStatus.PAUSED, null)
            engineRegistry?.cancel(downloadId)
            workManager.cancelUniqueWork("snaphub_work_$downloadId")
        }
    }

    fun resumeDownload(downloadId: String) {
        scope.launch {
            dao.updateStatus(downloadId, DownloadStatus.QUEUED, null)
            scheduleWork(downloadId)
        }
    }

    fun cancelDownload(downloadId: String) {
        scope.launch {
            dao.updateStatus(downloadId, DownloadStatus.CANCELLED, null)
            engineRegistry?.cancel(downloadId)
            workManager.cancelUniqueWork("snaphub_work_$downloadId")
            val item = dao.getById(downloadId)
            File(context.cacheDir, "work_$downloadId").deleteRecursively()
            if (item != null) {
                File(context.cacheDir, "part_${item.id}.${item.formatExtension}").delete()
                dao.deleteById(downloadId)
            }
        }
    }

    fun deleteCompleted(item: DownloadEntity) {
        scope.launch {
            item.localUri?.let { uriStr ->
                runCatching {
                    val uri = Uri.parse(uriStr)
                    if (uri.scheme == "file") {
                        uri.path?.let { File(it).delete() }
                    } else {
                        context.contentResolver.delete(uri, null, null)
                    }
                }
            }
            dao.deleteById(item.id)
        }
    }

    fun buildOpenIntent(item: DownloadEntity): Intent? {
        val uriStr = item.localUri ?: return null
        val rawUri = Uri.parse(uriStr)
        val shareUri = if (rawUri.scheme == "file" && rawUri.path != null) {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(rawUri.path!!)
            )
        } else {
            rawUri
        }
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(shareUri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildShareIntent(item: DownloadEntity): Intent? {
        val uriStr = item.localUri ?: return null
        val rawUri = Uri.parse(uriStr)
        val shareUri = if (rawUri.scheme == "file" && rawUri.path != null) {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(rawUri.path!!)
            )
        } else {
            rawUri
        }
        return Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
