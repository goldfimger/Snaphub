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
import android.util.Base64
import android.webkit.CookieManager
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
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI

class MediaDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        const val CHANNEL_ID = "snaphub_downloads"
        private const val CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadId = inputData.getString(KEY_DOWNLOAD_ID) ?: return@withContext Result.failure()
        val container = (applicationContext as SnaphubApplication).container
        val dao = container.database.downloadDao()
        val entity = dao.getById(downloadId) ?: return@withContext Result.failure()

        ensureChannel()
        setForegroundSafe(createForegroundInfo(entity.title, entity.progressPercent, entity.id.hashCode()))

        val partFile = File(applicationContext.cacheDir, "part_${entity.id}.${entity.formatExtension}")
        dao.updateStatus(downloadId, DownloadStatus.DOWNLOADING, null)

        try {
            // Support embedded data:base64 media seamlessly
            if (entity.streamUrl.startsWith("data:")) {
                val base64Part = entity.streamUrl.substringAfter("base64,", "")
                if (base64Part.isBlank()) {
                    dao.updateStatus(downloadId, DownloadStatus.FAILED, "Format data URI tidak valid")
                    return@withContext Result.failure()
                }
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                FileOutputStream(partFile).use { it.write(bytes) }
                val storageConfig = container.settingsRepository.storageConfig.first()
                val savedLocation = persistCompletedFile(partFile, entity, storageConfig.safTreeUri)
                partFile.delete()
                dao.markCompleted(
                    id = downloadId,
                    finalSize = bytes.size.toLong(),
                    localUri = savedLocation.first.toString(),
                    displayPath = savedLocation.second
                )
                showCompletedNotification(entity.title, entity.id.hashCode())
                return@withContext Result.success()
            }

            val existingBytes = if (partFile.exists()) partFile.length() else 0L
            var response = executeDownloadRequest(container.okHttpClient, entity, existingBytes)

            // If server rejects Range header (416), discard stale partial file and download cleanly
            if (response.code == 416) {
                response.close()
                partFile.delete()
                response = executeDownloadRequest(container.okHttpClient, entity, 0L)
            }

            response.use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    dao.updateStatus(
                        downloadId,
                        DownloadStatus.FAILED,
                        "HTTP ${resp.code}: Gagal mengunduh stream"
                    )
                    return@withContext Result.failure()
                }

                val isResumed = resp.code == 206 && partFile.exists() && partFile.length() > 0L
                if (!isResumed && partFile.exists()) {
                    partFile.delete()
                }

                val body = resp.body ?: run {
                    dao.updateStatus(downloadId, DownloadStatus.FAILED, "Respons server kosong")
                    return@withContext Result.failure()
                }

                val contentLength = body.contentLength().takeIf { it > 0L } ?: 0L
                val resumeOffset = if (isResumed) partFile.length() else 0L
                val totalBytes = when {
                    isResumed && contentLength > 0L -> resumeOffset + contentLength
                    contentLength > 0L -> contentLength
                    else -> entity.totalBytes
                }

                var downloaded = resumeOffset
                var lastTickTime = System.currentTimeMillis()
                var bytesSinceTick = 0L
                var currentSpeed: Long

                FileOutputStream(partFile, isResumed).use { fos ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            if (isStopped) {
                                val latest = dao.getById(downloadId)
                                if (latest?.status == DownloadStatus.CANCELLED) {
                                    partFile.delete()
                                }
                                return@withContext Result.success()
                            }

                            val read = input.read(buffer)
                            if (read == -1) break

                            fos.write(buffer, 0, read)
                            downloaded += read
                            bytesSinceTick += read

                            val now = System.currentTimeMillis()
                            val elapsed = now - lastTickTime
                            if (elapsed >= 300L) {
                                currentSpeed = (bytesSinceTick * 1000L) / elapsed.coerceAtLeast(1L)
                                val effectiveTotal = maxOf(totalBytes, downloaded)
                                dao.updateProgress(
                                    id = downloadId,
                                    downloaded = downloaded,
                                    total = effectiveTotal,
                                    speed = currentSpeed,
                                    status = DownloadStatus.DOWNLOADING
                                )
                                val pct = if (effectiveTotal > 0L) ((downloaded * 100) / effectiveTotal).toInt() else 0
                                setForegroundSafe(createForegroundInfo(entity.title, pct, entity.id.hashCode()))
                                lastTickTime = now
                                bytesSinceTick = 0L
                            }
                        }
                        fos.flush()
                    }
                }

                val finalSize = partFile.length()
                val storageConfig = container.settingsRepository.storageConfig.first()
                val savedLocation = persistCompletedFile(
                    partFile = partFile,
                    entity = entity,
                    safTreeUriString = storageConfig.safTreeUri
                )
                partFile.delete()

                dao.markCompleted(
                    id = downloadId,
                    finalSize = finalSize,
                    localUri = savedLocation.first.toString(),
                    displayPath = savedLocation.second
                )
                showCompletedNotification(entity.title, entity.id.hashCode())
                return@withContext Result.success()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val current = dao.getById(downloadId)
            if (current?.status != DownloadStatus.PAUSED && current?.status != DownloadStatus.CANCELLED) {
                dao.updateStatus(
                    downloadId,
                    DownloadStatus.FAILED,
                    e.localizedMessage ?: "Kesalahan jaringan saat mengunduh"
                )
            }
            return@withContext Result.failure()
        }
    }

    private fun executeDownloadRequest(
        client: okhttp3.OkHttpClient,
        entity: DownloadEntity,
        resumeFromBytes: Long
    ): Response {
        val origin = runCatching {
            val uri = URI(entity.sourceUrl)
            "${uri.scheme}://${uri.host}"
        }.getOrNull()

        val cookieHeader = runCatching {
            CookieManager.getInstance().getCookie(entity.streamUrl)
                ?: CookieManager.getInstance().getCookie(entity.sourceUrl)
        }.getOrNull()

        val builder = Request.Builder()
            .url(entity.streamUrl)
            .header("User-Agent", CHROME_UA)
            .header("Accept", "*/*")
            .header("Referer", entity.sourceUrl)

        if (!origin.isNullOrBlank()) {
            builder.header("Origin", origin)
        }
        if (!cookieHeader.isNullOrBlank()) {
            builder.header("Cookie", cookieHeader)
        }
        if (resumeFromBytes > 0L) {
            builder.header("Range", "bytes=$resumeFromBytes-")
        }

        return client.newCall(builder.build()).execute()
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

            // Secondary MediaStore fallback to Downloads/Snaphub for uncommon MIME types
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

    private fun createForegroundInfo(title: String, progress: Int, notifId: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Mengunduh: $title")
            .setContentText(if (progress > 0) "$progress% selesai" else "Menghubungkan…")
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
