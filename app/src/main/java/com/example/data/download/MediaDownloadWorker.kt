package com.example.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.R
import com.example.SnaphubApplication
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.domain.model.MediaType
import com.example.util.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class MediaDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        const val CHANNEL_ID = "snaphub_downloads"
        private const val MAX_TRANSIENT_RETRIES = 3
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadId = inputData.getString(KEY_DOWNLOAD_ID) ?: return@withContext Result.failure()
        val container = (applicationContext as SnaphubApplication).container
        val dao = container.database.downloadDao()
        val engineRegistry = container.downloadEngineRegistry
        val entity = dao.getById(downloadId) ?: return@withContext Result.failure()

        if (entity.status == DownloadStatus.CANCELLED) {
            cleanupWorkDir(downloadId)
            return@withContext Result.success()
        }

        ensureChannel()
        setForegroundSafe(createForegroundInfo(entity.title, entity.progressPercent, entity.id.hashCode()))
        dao.updateStatus(downloadId, DownloadStatus.DOWNLOADING, null)

        val workDir = File(applicationContext.cacheDir, "work_$downloadId").apply { mkdirs() }
        val engine = engineRegistry.getEngine(entity.engineType)

        try {
            val engineResult = engine.download(
                entity = entity,
                workDir = workDir,
                isCancelled = { isStopped },
                onProgress = { downloaded, total, speed ->
                    val effectiveTotal = maxOf(total, downloaded)
                    dao.updateProgress(
                        id = downloadId,
                        downloaded = downloaded,
                        total = effectiveTotal,
                        speed = speed,
                        status = DownloadStatus.DOWNLOADING
                    )
                    val pct = if (effectiveTotal > 0L) {
                        ((downloaded * 100L) / effectiveTotal).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    setForegroundSafe(
                        createForegroundInfo(
                            title = entity.title,
                            progress = pct,
                            notifId = entity.id.hashCode(),
                            speedBytesPerSec = speed
                        )
                    )
                }
            )

            when (engineResult) {
                is DownloadEngineResult.Success -> {
                    val storageConfig = container.settingsRepository.storageConfig.first()
                    val updatedEntity = entity.copy(
                        formatExtension = engineResult.finalExtension,
                        mimeType = engineResult.finalMimeType
                    )
                    val savedLocation = persistCompletedFile(
                        partFile = engineResult.tempFile,
                        entity = updatedEntity,
                        safTreeUriString = storageConfig.safTreeUri
                    )
                    cleanupWorkDir(downloadId)

                    dao.markCompleted(
                        id = downloadId,
                        finalSize = engineResult.finalSizeBytes,
                        localUri = savedLocation.first.toString(),
                        displayPath = savedLocation.second
                    )
                    showCompletedNotification(entity.title, entity.id.hashCode())
                    Result.success()
                }

                is DownloadEngineResult.Cancelled -> {
                    val latest = dao.getById(downloadId)
                    if (latest?.status == DownloadStatus.CANCELLED || latest == null) {
                        cleanupWorkDir(downloadId)
                    }
                    Result.success()
                }

                is DownloadEngineResult.Failure -> {
                    val latest = dao.getById(downloadId)
                    if (latest?.status == DownloadStatus.PAUSED || latest?.status == DownloadStatus.CANCELLED) {
                        if (latest.status == DownloadStatus.CANCELLED) cleanupWorkDir(downloadId)
                        return@withContext Result.success()
                    }

                    if (engineResult.isTransient && runAttemptCount < MAX_TRANSIENT_RETRIES) {
                        dao.updateStatus(
                            downloadId,
                            DownloadStatus.QUEUED,
                            "Menunggu coba ulang otomatis (${runAttemptCount + 1}/$MAX_TRANSIENT_RETRIES): ${engineResult.message}"
                        )
                        Result.retry()
                    } else {
                        cleanupWorkDir(downloadId)
                        dao.updateStatus(
                            downloadId,
                            DownloadStatus.FAILED,
                            "${engineResult.errorCode.title}: ${engineResult.message}"
                        )
                        Result.failure()
                    }
                }
            }
        } catch (ce: CancellationException) {
            engineRegistry.cancel(downloadId)
            val latest = runCatching { dao.getById(downloadId) }.getOrNull()
            if (latest?.status == DownloadStatus.CANCELLED) {
                cleanupWorkDir(downloadId)
            }
            throw ce
        } catch (e: Exception) {
            engineRegistry.cancel(downloadId)
            val latest = dao.getById(downloadId)
            if (latest?.status != DownloadStatus.PAUSED && latest?.status != DownloadStatus.CANCELLED) {
                cleanupWorkDir(downloadId)
                dao.updateStatus(
                    downloadId,
                    DownloadStatus.FAILED,
                    e.localizedMessage ?: "Kesalahan tidak terduga saat mengunduh"
                )
            }
            Result.failure()
        } finally {
            if (isStopped) {
                engineRegistry.cancel(downloadId)
            }
        }
    }

    private fun cleanupWorkDir(downloadId: String) {
        runCatching {
            File(applicationContext.cacheDir, "work_$downloadId").deleteRecursively()
        }
    }

    private fun persistCompletedFile(
        partFile: File,
        entity: DownloadEntity,
        safTreeUriString: String?
    ): Pair<Uri, String> {
        val fileName = FormatUtils.sanitizeFileName(entity.title, entity.formatExtension)

        // 1. User-selected SAF folder
        if (!safTreeUriString.isNullOrBlank()) {
            val treeUri = Uri.parse(safTreeUriString)
            runCatching {
                val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
                val createdUri = DocumentsContract.createDocument(
                    applicationContext.contentResolver,
                    parentDocUri,
                    entity.mimeType,
                    fileName
                )
                if (createdUri != null) {
                    applicationContext.contentResolver.openOutputStream(createdUri)?.use { out ->
                        FileInputStream(partFile).use { it.copyTo(out) }
                    }
                    val display = "${FormatUtils.readableSafPath(treeUri)}/$fileName"
                    return createdUri to display
                }
            }
        }

        // 2. Android 10+ MediaStore (zero broad storage permissions)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val (collection, relativeDir) = when (entity.mediaType) {
                MediaType.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MOVIES}/Snaphub"
                MediaType.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_PICTURES}/Snaphub"
                MediaType.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MUSIC}/Snaphub"
            }

            writeToMediaStore(collection, relativeDir, fileName, entity.mimeType, partFile)?.let {
                return it
            }

            // Secondary MediaStore fallback to Downloads/Snaphub for uncommon MIME types (e.g. MKV/WebM)
            writeToMediaStore(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${Environment.DIRECTORY_DOWNLOADS}/Snaphub",
                fileName,
                entity.mimeType,
                partFile
            )?.let {
                return it
            }
        }

        // 3. Fallback / Legacy path inside /Snaphub or app external Snaphub directory
        val legacyRoot = File(Environment.getExternalStorageDirectory(), "Snaphub")
        val targetDir = if (legacyRoot.exists() || legacyRoot.mkdirs()) {
            legacyRoot
        } else {
            File(applicationContext.getExternalFilesDir(null) ?: applicationContext.filesDir, "Snaphub").apply {
                mkdirs()
            }
        }
        val destFile = File(targetDir, fileName)
        FileInputStream(partFile).use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        }
        return Uri.fromFile(destFile) to destFile.absolutePath
    }

    private fun writeToMediaStore(
        collection: Uri,
        relativeDir: String,
        fileName: String,
        mimeType: String,
        partFile: File
    ): Pair<Uri, String>? {
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = applicationContext.contentResolver
            val insertedUri = resolver.insert(collection, values) ?: return null
            resolver.openOutputStream(insertedUri)?.use { out ->
                FileInputStream(partFile).use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(insertedUri, values, null, null)
            insertedUri to "/storage/emulated/0/$relativeDir/$fileName"
        }.getOrNull()
    }

    private suspend fun setForegroundSafe(info: ForegroundInfo) {
        runCatching { setForeground(info) }
    }

    private fun createForegroundInfo(
        title: String,
        progress: Int,
        notifId: Int,
        speedBytesPerSec: Long = 0L
    ): ForegroundInfo {
        val statusText = when {
            progress > 0 && speedBytesPerSec > 0L -> "$progress% • ${FormatUtils.formatSpeed(speedBytesPerSec)}"
            progress > 0 -> "$progress% selesai"
            else -> "Menghubungkan & memproses…"
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Mengunduh: $title")
            .setContentText(statusText)
            .setProgress(100, progress, progress <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun showCompletedNotification(title: String, notifId: Int) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Unduhan Selesai")
            .setContentText(title)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(notifId + 10000, notification) }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    applicationContext.getString(R.string.download_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = applicationContext.getString(R.string.download_channel_description)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }
}
