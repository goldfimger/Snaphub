package com.example.data.download

import android.content.Context
import android.util.Base64
import android.webkit.CookieManager
import com.example.data.extractor.MediaExtractorRepository
import com.example.data.extractor.YtDlpEngineManager
import com.example.data.local.DownloadDao
import com.example.data.local.DownloadEntity
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.ExtractionErrorCode
import com.example.domain.model.ExtractionResult
import com.example.domain.model.MediaType
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

typealias DownloadProgressCallback = suspend (downloadedBytes: Long, totalBytes: Long, speedBytesPerSec: Long) -> Unit

sealed interface DownloadEngineResult {
    data class Success(
        val tempFile: File,
        val finalSizeBytes: Long,
        val finalExtension: String,
        val finalMimeType: String
    ) : DownloadEngineResult

    data class Failure(
        val errorCode: ExtractionErrorCode,
        val message: String,
        val isTransient: Boolean,
        val httpStatusCode: Int? = null
    ) : DownloadEngineResult

    data object Cancelled : DownloadEngineResult
}

interface DownloadEngine {
    val engineType: DownloadEngineType

    suspend fun download(
        entity: DownloadEntity,
        workDir: File,
        isCancelled: () -> Boolean,
        onProgress: DownloadProgressCallback
    ): DownloadEngineResult

    fun cancel(downloadId: String)
}

class DownloadEngineRegistry(
    engines: List<DownloadEngine>,
    private val ytDlpEngineManager: YtDlpEngineManager,
    private val ffmpegProcessor: FfmpegMediaProcessor
) {
    private val engineMap: Map<DownloadEngineType, DownloadEngine> = engines.associateBy { it.engineType }

    fun getEngine(type: DownloadEngineType): DownloadEngine {
        return engineMap[type] ?: engineMap.getValue(DownloadEngineType.DIRECT_HTTP)
    }

    fun cancel(downloadId: String) {
        engineMap.values.forEach { runCatching { it.cancel(downloadId) } }
        ytDlpEngineManager.destroyProcess(downloadId)
        ffmpegProcessor.cancel(downloadId)
    }
}

class DirectHttpDownloadEngine(
    private val okHttpClient: OkHttpClient,
    private val ffmpegProcessor: FfmpegMediaProcessor
) : DownloadEngine {

    override val engineType: DownloadEngineType = DownloadEngineType.DIRECT_HTTP
    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()

    override fun cancel(downloadId: String) {
        activeCalls.remove(downloadId)?.cancel()
    }

    override suspend fun download(
        entity: DownloadEntity,
        workDir: File,
        isCancelled: () -> Boolean,
        onProgress: DownloadProgressCallback
    ): DownloadEngineResult {
        if (!workDir.exists()) workDir.mkdirs()

        // 1. Embedded data: URI support
        if (entity.streamUrl.startsWith("data:")) {
            val base64Part = entity.streamUrl.substringAfter("base64,", "")
            if (base64Part.isBlank()) {
                return DownloadEngineResult.Failure(
                    errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                    message = "Format data URI tidak valid.",
                    isTransient = false
                )
            }
            val bytes = runCatching { Base64.decode(base64Part, Base64.DEFAULT) }.getOrNull()
                ?: return DownloadEngineResult.Failure(
                    errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                    message = "Gagal mendekode media tersemat.",
                    isTransient = false
                )
            val outFile = File(workDir, "data.${entity.formatExtension}")
            FileOutputStream(outFile).use { it.write(bytes) }
            if (!ffmpegProcessor.validatePlayableMediaFile(outFile, entity.mediaType)) {
                return DownloadEngineResult.Failure(
                    errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                    message = "Berkas hasil dekode tidak valid atau rusak.",
                    isTransient = false
                )
            }
            onProgress(bytes.size.toLong(), bytes.size.toLong(), 0L)
            return DownloadEngineResult.Success(
                tempFile = outFile,
                finalSizeBytes = outFile.length(),
                finalExtension = entity.formatExtension,
                finalMimeType = entity.mimeType
            )
        }

        val customHeaders = parseHeadersJson(entity.requestHeadersJson)

        // 2. Separate Video + Audio HTTP streams requiring FFmpeg muxing
        if (entity.requiresMerge && !entity.audioStreamUrl.isNullOrBlank()) {
            val videoPart = File(workDir, "video_stream.part")
            val audioPart = File(workDir, "audio_stream.part")

            val videoRes = downloadSingleHttpStream(
                downloadId = entity.id,
                url = entity.streamUrl,
                refererUrl = entity.sourceUrl,
                customHeaders = customHeaders,
                destFile = videoPart,
                fallbackTotal = (entity.totalBytes * 0.8f).toLong().coerceAtLeast(1L),
                isCancelled = isCancelled
            ) { dl, total, spd ->
                val scaledTotal = maxOf(entity.totalBytes, total)
                onProgress((dl * 0.78f).toLong(), scaledTotal, spd)
            }
            if (videoRes !is SingleHttpResult.Ok) {
                return mapHttpFailure(videoRes)
            }

            val audioRes = downloadSingleHttpStream(
                downloadId = entity.id,
                url = entity.audioStreamUrl,
                refererUrl = entity.sourceUrl,
                customHeaders = customHeaders,
                destFile = audioPart,
                fallbackTotal = (entity.totalBytes * 0.2f).toLong().coerceAtLeast(1L),
                isCancelled = isCancelled
            ) { dl, total, spd ->
                val base = videoPart.length()
                val grandTotal = maxOf(entity.totalBytes, base + total)
                onProgress(base + (dl * 0.85f).toLong(), grandTotal, spd)
            }
            if (audioRes !is SingleHttpResult.Ok) {
                return mapHttpFailure(audioRes)
            }

            val mergeTarget = File(workDir, "merged.${entity.formatExtension}")
            return when (val merged = ffmpegProcessor.mergeVideoAndAudio(entity.id, videoPart, audioPart, mergeTarget)) {
                is FfmpegProcessResult.Success -> {
                    videoPart.delete()
                    audioPart.delete()
                    if (!ffmpegProcessor.validatePlayableMediaFile(merged.outputFile, MediaType.VIDEO)) {
                        DownloadEngineResult.Failure(
                            errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                            message = "Hasil penggabungan video dan audio tidak dapat diputar.",
                            isTransient = false
                        )
                    } else {
                        val finalExt = merged.outputFile.extension.ifBlank { entity.formatExtension }
                        val finalMime = if (finalExt == "webm") "video/webm" else if (finalExt == "mkv") "video/x-matroska" else "video/mp4"
                        DownloadEngineResult.Success(
                            tempFile = merged.outputFile,
                            finalSizeBytes = merged.outputFile.length(),
                            finalExtension = finalExt,
                            finalMimeType = finalMime
                        )
                    }
                }
                is FfmpegProcessResult.Cancelled -> DownloadEngineResult.Cancelled
                is FfmpegProcessResult.Failure -> DownloadEngineResult.Failure(
                    errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                    message = merged.reason,
                    isTransient = false
                )
            }
        }

        // 3. Single direct HTTP stream (plus optional FFmpeg audio conversion)
        val rawPart = File(workDir, "raw_download.part")
        val singleRes = downloadSingleHttpStream(
            downloadId = entity.id,
            url = entity.streamUrl,
            refererUrl = entity.sourceUrl,
            customHeaders = customHeaders,
            destFile = rawPart,
            fallbackTotal = entity.totalBytes,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
        if (singleRes !is SingleHttpResult.Ok) {
            return mapHttpFailure(singleRes)
        }

        val targetExt = entity.targetAudioFormat?.lowercase(Locale.US) ?: entity.formatExtension
        val finalFile: File
        val finalMime: String

        if (entity.requiresAudioExtraction && targetExt in setOf("mp3", "m4a")) {
            val converted = File(workDir, "converted.$targetExt")
            when (val convRes = ffmpegProcessor.convertAudio(entity.id, rawPart, converted, targetExt)) {
                is FfmpegProcessResult.Success -> {
                    rawPart.delete()
                    finalFile = convRes.outputFile
                    finalMime = if (targetExt == "mp3") "audio/mpeg" else "audio/mp4"
                }
                is FfmpegProcessResult.Cancelled -> return DownloadEngineResult.Cancelled
                is FfmpegProcessResult.Failure -> {
                    return DownloadEngineResult.Failure(
                        errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                        message = convRes.reason,
                        isTransient = false
                    )
                }
            }
        } else {
            val finalized = File(workDir, "output.${entity.formatExtension}")
            if (finalized.exists()) finalized.delete()
            if (!rawPart.renameTo(finalized)) {
                rawPart.copyTo(finalized, overwrite = true)
                rawPart.delete()
            }
            finalFile = finalized
            finalMime = entity.mimeType
        }

        if (!ffmpegProcessor.validatePlayableMediaFile(finalFile, entity.mediaType)) {
            return DownloadEngineResult.Failure(
                errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                message = "Berkas hasil unduhan bukan media ${entity.mediaType.displayLabel} yang valid.",
                isTransient = false
            )
        }

        return DownloadEngineResult.Success(
            tempFile = finalFile,
            finalSizeBytes = finalFile.length(),
            finalExtension = finalFile.extension.ifBlank { targetExt },
            finalMimeType = finalMime
        )
    }

    private sealed interface SingleHttpResult {
        data object Ok : SingleHttpResult
        data object Cancelled : SingleHttpResult
        data class Error(
            val errorCode: ExtractionErrorCode,
            val message: String,
            val isTransient: Boolean,
            val httpCode: Int? = null
        ) : SingleHttpResult
    }

    private suspend fun downloadSingleHttpStream(
        downloadId: String,
        url: String,
        refererUrl: String,
        customHeaders: Map<String, String>,
        destFile: File,
        fallbackTotal: Long,
        isCancelled: () -> Boolean,
        onProgress: DownloadProgressCallback
    ): SingleHttpResult {
        val existingBytes = if (destFile.exists()) destFile.length() else 0L
        return try {
            var call = buildHttpCall(url, refererUrl, customHeaders, existingBytes)
            activeCalls[downloadId] = call
            var response = call.execute()

            if (response.code == 416) {
                response.close()
                destFile.delete()
                call = buildHttpCall(url, refererUrl, customHeaders, 0L)
                activeCalls[downloadId] = call
                response = call.execute()
            }

            response.use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    val code = resp.code
                    val errCode = when (code) {
                        401 -> ExtractionErrorCode.LOGIN_REQUIRED
                        403, 410, 451 -> ExtractionErrorCode.ACCESS_RESTRICTED
                        404 -> ExtractionErrorCode.FORMAT_NOT_FOUND
                        else -> ExtractionErrorCode.NETWORK_ERROR
                    }
                    val transient = code in setOf(408, 429, 500, 502, 503, 504)
                    return SingleHttpResult.Error(
                        errorCode = errCode,
                        message = "Server menolak permintaan (HTTP $code).",
                        isTransient = transient,
                        httpCode = code
                    )
                }

                val respContentType = resp.header("Content-Type")?.lowercase(Locale.US).orEmpty()
                if (respContentType.startsWith("text/html") || respContentType.contains("application/xhtml")) {
                    return SingleHttpResult.Error(
                        errorCode = ExtractionErrorCode.FORMAT_NOT_FOUND,
                        message = "Tautan mengembalikan halaman HTML, bukan stream media langsung.",
                        isTransient = false
                    )
                }

                val isResumed = resp.code == 206 && destFile.exists() && destFile.length() > 0L
                if (!isResumed && destFile.exists()) {
                    destFile.delete()
                }

                val body = resp.body ?: return SingleHttpResult.Error(
                    errorCode = ExtractionErrorCode.NETWORK_ERROR,
                    message = "Respons server kosong.",
                    isTransient = true
                )

                val contentLength = body.contentLength().takeIf { it > 0L } ?: 0L
                val resumeOffset = if (isResumed) destFile.length() else 0L
                val totalBytes = when {
                    isResumed && contentLength > 0L -> resumeOffset + contentLength
                    contentLength > 0L -> contentLength
                    else -> fallbackTotal
                }

                var downloaded = resumeOffset
                var lastTickTime = System.currentTimeMillis()
                var bytesSinceTick = 0L

                FileOutputStream(destFile, isResumed).use { fos ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            if (isCancelled()) {
                                return SingleHttpResult.Cancelled
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            fos.write(buffer, 0, read)
                            downloaded += read
                            bytesSinceTick += read

                            val now = System.currentTimeMillis()
                            val elapsed = now - lastTickTime
                            if (elapsed >= 300L) {
                                val speed = (bytesSinceTick * 1000L) / elapsed.coerceAtLeast(1L)
                                val effectiveTotal = maxOf(totalBytes, downloaded)
                                onProgress(downloaded, effectiveTotal, speed)
                                lastTickTime = now
                                bytesSinceTick = 0L
                            }
                        }
                        fos.flush()
                    }
                }
                onProgress(downloaded, maxOf(totalBytes, downloaded), 0L)
                SingleHttpResult.Ok
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SocketTimeoutException) {
            if (isCancelled()) SingleHttpResult.Cancelled
            else SingleHttpResult.Error(
                errorCode = ExtractionErrorCode.NETWORK_ERROR,
                message = "Koneksi timeout saat mengunduh: ${e.localizedMessage ?: "timeout"}",
                isTransient = true
            )
        } catch (e: UnknownHostException) {
            SingleHttpResult.Error(
                errorCode = ExtractionErrorCode.NETWORK_ERROR,
                message = "Host server tidak dapat dijangkau. Periksa koneksi internet Anda.",
                isTransient = true
            )
        } catch (e: IOException) {
            if (isCancelled()) SingleHttpResult.Cancelled
            else SingleHttpResult.Error(
                errorCode = ExtractionErrorCode.NETWORK_ERROR,
                message = e.localizedMessage ?: "Koneksi terputus saat mengunduh.",
                isTransient = true
            )
        } catch (e: Exception) {
            if (isCancelled()) SingleHttpResult.Cancelled
            else SingleHttpResult.Error(
                errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                message = e.localizedMessage ?: "Terjadi kesalahan saat mengunduh stream.",
                isTransient = false
            )
        } finally {
            activeCalls.remove(downloadId)
        }
    }

    private fun buildHttpCall(
        url: String,
        refererUrl: String,
        customHeaders: Map<String, String>,
        resumeFromBytes: Long
    ): okhttp3.Call {
        val origin = runCatching {
            val uri = URI(refererUrl)
            "${uri.scheme}://${uri.host}"
        }.getOrNull()

        val cookieHeader = runCatching {
            CookieManager.getInstance().getCookie(url)
                ?: CookieManager.getInstance().getCookie(refererUrl)
        }.getOrNull()

        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", CHROME_UA)
            .header("Accept", "*/*")
            .header("Referer", refererUrl)

        if (!origin.isNullOrBlank()) {
            builder.header("Origin", origin)
        }
        if (!cookieHeader.isNullOrBlank()) {
            builder.header("Cookie", cookieHeader)
        }
        customHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) {
                builder.header(k, v)
            }
        }
        if (resumeFromBytes > 0L) {
            builder.header("Range", "bytes=$resumeFromBytes-")
        }

        return okHttpClient.newCall(builder.build())
    }

    private fun mapHttpFailure(res: SingleHttpResult): DownloadEngineResult = when (res) {
        is SingleHttpResult.Cancelled -> DownloadEngineResult.Cancelled
        is SingleHttpResult.Error -> DownloadEngineResult.Failure(
            errorCode = res.errorCode,
            message = res.message,
            isTransient = res.isTransient,
            httpStatusCode = res.httpCode
        )
        is SingleHttpResult.Ok -> DownloadEngineResult.Cancelled
    }

    companion object {
        private const val CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        fun parseHeadersJson(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                val map = linkedMapOf<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (k.isNotBlank() && v.isNotBlank()) map[k] = v
                }
                map
            }.getOrDefault(emptyMap())
        }
    }
}

class CustomExtractorDownloadEngine(
    private val directEngine: DirectHttpDownloadEngine,
    private val extractorRepository: MediaExtractorRepository,
    private val dao: DownloadDao
) : DownloadEngine {

    override val engineType: DownloadEngineType = DownloadEngineType.CUSTOM_EXTRACTOR

    override fun cancel(downloadId: String) {
        directEngine.cancel(downloadId)
    }

    override suspend fun download(
        entity: DownloadEntity,
        workDir: File,
        isCancelled: () -> Boolean,
        onProgress: DownloadProgressCallback
    ): DownloadEngineResult {
        val firstTry = directEngine.download(entity, workDir, isCancelled, onProgress)
        if (firstTry !is DownloadEngineResult.Failure) return firstTry

        // Expired signed stream URL recovery (HTTP 403/410): re-extract once
        val shouldReExtract = firstTry.httpStatusCode in setOf(403, 410) ||
            firstTry.errorCode == ExtractionErrorCode.ACCESS_RESTRICTED
        if (!shouldReExtract || isCancelled()) return firstTry

        val reExtracted = runCatching {
            extractorRepository.extractMedia(entity.sourceUrl)
        }.getOrNull() as? ExtractionResult.Success ?: return firstTry

        val replacement = reExtracted.media.options.firstOrNull { opt ->
            opt.mediaType == entity.mediaType && opt.qualityTag == entity.qualityLabel.substringBefore(" •")
        } ?: reExtracted.media.options.firstOrNull { opt ->
            opt.mediaType == entity.mediaType
        } ?: return firstTry

        dao.updateStreamUrls(entity.id, replacement.streamUrl, replacement.audioStreamUrl)
        val updatedEntity = entity.copy(
            streamUrl = replacement.streamUrl,
            audioStreamUrl = replacement.audioStreamUrl
        )
        return directEngine.download(updatedEntity, workDir, isCancelled, onProgress)
    }
}

class YtDlpDownloadEngine(
    private val context: Context,
    private val ytDlpEngineManager: YtDlpEngineManager,
    private val ffmpegProcessor: FfmpegMediaProcessor
) : DownloadEngine {

    override val engineType: DownloadEngineType = DownloadEngineType.YT_DLP

    override fun cancel(downloadId: String) {
        ytDlpEngineManager.destroyProcess(downloadId)
        ffmpegProcessor.cancel(downloadId)
    }

    override suspend fun download(
        entity: DownloadEntity,
        workDir: File,
        isCancelled: () -> Boolean,
        onProgress: DownloadProgressCallback
    ): DownloadEngineResult {
        if (!workDir.exists()) workDir.mkdirs()

        val ready = ytDlpEngineManager.ensureInitialized(context)
        if (!ready) {
            return DownloadEngineResult.Failure(
                errorCode = ExtractionErrorCode.UNSUPPORTED_PLATFORM,
                message = "Mesin yt-dlp tidak dapat diinisialisasi: ${ytDlpEngineManager.lastInitError ?: "error native"}",
                isTransient = false
            )
        }

        val targetUrl = entity.sourceUrl.ifBlank { entity.streamUrl }
        val outputTemplate = File(workDir, "media.%(ext)s").absolutePath
        val processId = "snaphub_${entity.id}"

        val request = YoutubeDLRequest(targetUrl).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--continue")
            addOption("--socket-timeout", 20)
            addOption("--retries", 2)
            addOption("-o", outputTemplate)

            DirectHttpDownloadEngine.parseHeadersJson(entity.requestHeadersJson).forEach { (k, v) ->
                if (!k.equals("User-Agent", ignoreCase = true)) {
                    addOption("--add-header", "$k:$v")
                }
            }

            when {
                entity.requiresAudioExtraction -> {
                    addOption("-f", entity.formatSelector ?: entity.formatId ?: "ba/b")
                    addOption("-x")
                    addOption("--audio-format", (entity.targetAudioFormat ?: entity.formatExtension).lowercase(Locale.US))
                    addOption("--audio-quality", "0")
                }
                entity.requiresMerge -> {
                    addOption("-f", entity.formatSelector ?: entity.formatId ?: "bv*+ba/b")
                    val mergeContainer = entity.formatExtension.lowercase(Locale.US)
                        .takeIf { it in setOf("mp4", "webm", "mkv") } ?: "mp4"
                    addOption("--merge-output-format", mergeContainer)
                }
                !entity.formatSelector.isNullOrBlank() || !entity.formatId.isNullOrBlank() -> {
                    addOption("-f", entity.formatSelector ?: entity.formatId!!)
                }
            }
        }

        ytDlpEngineManager.registerActiveProcess(entity.id, processId)
        var lastTickMs = System.currentTimeMillis()
        val estTotal = entity.totalBytes.coerceAtLeast(1_000_000L)

        return try {
            YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
                if (isCancelled()) {
                    ytDlpEngineManager.destroyProcess(entity.id)
                    return@execute
                }
                val now = System.currentTimeMillis()
                if (now - lastTickMs >= 300L || progress >= 99f) {
                    lastTickMs = now
                    val pct = progress.coerceIn(0f, 100f)
                    val parsedTotal = parseTotalBytesFromLine(line) ?: estTotal
                    val dlBytes = ((pct / 100f) * parsedTotal.toFloat()).toLong()
                    val speedBytes = parseSpeedBytesFromLine(line)
                        ?: if (etaInSeconds > 0L && parsedTotal > dlBytes) (parsedTotal - dlBytes) / etaInSeconds else 0L

                    kotlinx.coroutines.runBlocking {
                        onProgress(dlBytes, maxOf(parsedTotal, dlBytes), speedBytes)
                    }
                }
            }

            if (isCancelled()) {
                return DownloadEngineResult.Cancelled
            }

            val producedFile = workDir.listFiles()
                ?.filter {
                    it.isFile &&
                        !it.name.endsWith(".part") &&
                        !it.name.endsWith(".ytdl") &&
                        it.length() > 0L
                }
                ?.maxByOrNull { it.length() }

            if (producedFile == null) {
                return DownloadEngineResult.Failure(
                    errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                    message = "yt-dlp selesai tanpa menghasilkan berkas media.",
                    isTransient = false
                )
            }

            if (!ffmpegProcessor.validatePlayableMediaFile(producedFile, entity.mediaType)) {
                return DownloadEngineResult.Failure(
                    errorCode = ExtractionErrorCode.DOWNLOAD_FAILED,
                    message = "Berkas hasil yt-dlp tidak valid atau tidak dapat diputar.",
                    isTransient = false
                )
            }

            val ext = producedFile.extension.lowercase(Locale.US).ifBlank { entity.formatExtension }
            val mime = mimeForExtAndType(ext, entity.mediaType, entity.mimeType)
            DownloadEngineResult.Success(
                tempFile = producedFile,
                finalSizeBytes = producedFile.length(),
                finalExtension = ext,
                finalMimeType = mime
            )
        } catch (ce: CancellationException) {
            ytDlpEngineManager.destroyProcess(entity.id)
            throw ce
        } catch (t: Throwable) {
            if (isCancelled()) {
                DownloadEngineResult.Cancelled
            } else {
                val (code, msg) = YtDlpEngineManager.classifyYtDlpError(t)
                DownloadEngineResult.Failure(
                    errorCode = code,
                    message = msg,
                    isTransient = code == ExtractionErrorCode.NETWORK_ERROR
                )
            }
        } finally {
            ytDlpEngineManager.unregisterActiveProcess(entity.id)
        }
    }

    private fun parseSpeedBytesFromLine(line: String): Long? {
        val m = Regex("""([\d.]+)\s*(KiB|MiB|GiB|KB|MB|GB)/s""", RegexOption.IGNORE_CASE).find(line) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].lowercase(Locale.US)) {
            "kib", "kb" -> 1024.0
            "mib", "mb" -> 1024.0 * 1024.0
            "gib", "gb" -> 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        return (value * mult).toLong()
    }

    private fun parseTotalBytesFromLine(line: String): Long? {
        val m = Regex("""of\s+~?([\d.]+)\s*(KiB|MiB|GiB|KB|MB|GB)""", RegexOption.IGNORE_CASE).find(line) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].lowercase(Locale.US)) {
            "kib", "kb" -> 1024.0
            "mib", "mb" -> 1024.0 * 1024.0
            "gib", "gb" -> 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        return (value * mult).toLong()
    }

    private fun mimeForExtAndType(ext: String, mediaType: MediaType, fallback: String): String = when (ext) {
        "mp4" -> if (mediaType == MediaType.AUDIO) "audio/mp4" else "video/mp4"
        "webm" -> if (mediaType == MediaType.AUDIO) "audio/webm" else "video/webm"
        "mkv" -> "video/x-matroska"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "opus" -> "audio/opus"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        else -> fallback
    }
}
