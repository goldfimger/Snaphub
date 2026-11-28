package com.example.data.download

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import com.example.domain.model.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class MediaStreamInspection(
    val hasVideoTrack: Boolean,
    val hasAudioTrack: Boolean,
    val videoMime: String?,
    val audioMime: String?,
    val durationUs: Long
)

data class MergeExecutionPlan(
    val outputExtension: String,
    val outputMimeType: String,
    val videoCodecArgs: List<String>,
    val audioCodecArgs: List<String>
)

sealed interface FfmpegProcessResult {
    data class Success(val outputFile: File) : FfmpegProcessResult
    data class Failure(val reason: String) : FfmpegProcessResult
    data object Cancelled : FfmpegProcessResult
}

/**
 * Wraps the native FFmpeg binary bundled by `youtubedl-android:ffmpeg:0.18.1`
 * to inspect codecs/timestamps, merge split video+audio streams safely, and convert audio.
 */
class FfmpegMediaProcessor(
    private val context: Context
) {
    private val runningProcesses = ConcurrentHashMap<String, Process>()

    fun cancel(downloadId: String) {
        runningProcesses.remove(downloadId)?.let { proc ->
            runCatching { proc.destroy() }
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    proc.destroyForcibly()
                }
            }
        }
    }

    suspend fun mergeVideoAndAudio(
        downloadId: String,
        videoFile: File,
        audioFile: File,
        targetOutputBase: File
    ): FfmpegProcessResult = withContext(Dispatchers.IO) {
        if (!videoFile.exists() || videoFile.length() <= 0L) {
            return@withContext FfmpegProcessResult.Failure("Berkas video sumber kosong atau tidak ditemukan.")
        }
        if (!audioFile.exists() || audioFile.length() <= 0L) {
            return@withContext FfmpegProcessResult.Failure("Berkas audio sumber kosong atau tidak ditemukan.")
        }

        val videoInspection = inspectMediaFile(videoFile)
        val audioInspection = inspectMediaFile(audioFile)

        if (!videoInspection.hasVideoTrack) {
            return@withContext FfmpegProcessResult.Failure("Track video tidak valid atau korup sebelum penggabungan.")
        }
        if (!audioInspection.hasAudioTrack) {
            return@withContext FfmpegProcessResult.Failure("Track audio tidak valid atau korup sebelum penggabungan.")
        }

        val plan = buildMergePlan(
            videoMime = videoInspection.videoMime,
            audioMime = audioInspection.audioMime
        )
        val finalOutFile = File(targetOutputBase.parentFile, "${targetOutputBase.nameWithoutExtension}.${plan.outputExtension}")
        if (finalOutFile.exists()) finalOutFile.delete()

        val cmd = mutableListOf(
            "-y",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-map", "0:v:0",
            "-map", "1:a:0"
        ).apply {
            addAll(plan.videoCodecArgs)
            addAll(plan.audioCodecArgs)
            if (plan.outputExtension == "mp4") {
                addAll(listOf("-movflags", "+faststart"))
            }
            add("-shortest")
            add(finalOutFile.absolutePath)
        }

        val execResult = runFfmpegCommand(downloadId, cmd)
        when (execResult) {
            is FfmpegProcessResult.Success -> {
                if (!finalOutFile.exists() || finalOutFile.length() <= 0L) {
                    FfmpegProcessResult.Failure("Hasil penggabungan FFmpeg kosong.")
                } else {
                    FfmpegProcessResult.Success(finalOutFile)
                }
            }
            else -> execResult
        }
    }

    suspend fun convertAudio(
        downloadId: String,
        inputFile: File,
        outputFile: File,
        targetAudioExt: String
    ): FfmpegProcessResult = withContext(Dispatchers.IO) {
        if (!inputFile.exists() || inputFile.length() <= 0L) {
            return@withContext FfmpegProcessResult.Failure("Berkas audio sumber tidak valid.")
        }
        if (outputFile.exists()) outputFile.delete()

        val normalizedExt = targetAudioExt.lowercase(Locale.US)
        val codecArgs = when (normalizedExt) {
            "mp3" -> listOf("-vn", "-c:a", "libmp3lame", "-b:a", "192k")
            "m4a" -> listOf("-vn", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart")
            else -> listOf("-vn", "-c:a", "copy")
        }

        val cmd = mutableListOf("-y", "-i", inputFile.absolutePath).apply {
            addAll(codecArgs)
            add(outputFile.absolutePath)
        }
        runFfmpegCommand(downloadId, cmd)
    }

    private fun runFfmpegCommand(downloadId: String, args: List<String>): FfmpegProcessResult {
        val binFile = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!binFile.exists()) {
            return FfmpegProcessResult.Failure("Binary FFmpeg tidak ditemukan di perangkat ini.")
        }

        val noBackupRoot = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val ldPaths = listOf(
            File(noBackupRoot, "ffmpeg/usr/lib").absolutePath,
            File(noBackupRoot, "python/usr/lib").absolutePath,
            context.applicationInfo.nativeLibraryDir
        ).joinToString(":")

        val fullCommand = listOf(binFile.absolutePath) + args
        val pb = ProcessBuilder(fullCommand).apply {
            redirectErrorStream(true)
            environment()["LD_LIBRARY_PATH"] = ldPaths
        }

        return try {
            val process = pb.start()
            runningProcesses[downloadId] = process
            val logTail = StringBuilder()
            process.inputStream.bufferedReader().use { reader ->
                var line: String? = reader.readLine()
                while (line != null) {
                    if (logTail.length > 1200) {
                        logTail.delete(0, logTail.length - 600)
                    }
                    logTail.appendLine(line)
                    line = reader.readLine()
                }
            }
            val exitCode = process.waitFor()
            val wasCancelled = !runningProcesses.containsKey(downloadId)
            runningProcesses.remove(downloadId)

            when {
                wasCancelled -> FfmpegProcessResult.Cancelled
                exitCode == 0 -> FfmpegProcessResult.Success(File(args.last()))
                else -> FfmpegProcessResult.Failure("FFmpeg keluar dengan kode $exitCode: ${logTail.toString().takeLast(240)}")
            }
        } catch (ie: InterruptedException) {
            cancel(downloadId)
            Thread.currentThread().interrupt()
            FfmpegProcessResult.Cancelled
        } catch (e: Exception) {
            runningProcesses.remove(downloadId)
            FfmpegProcessResult.Failure(e.localizedMessage ?: "Gagal menjalankan FFmpeg")
        }
    }

    fun inspectMediaFile(file: File): MediaStreamInspection {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var hasVideo = false
            var hasAudio = false
            var vMime: String? = null
            var aMime: String? = null
            var maxDur = 0L

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                val dur = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    0L
                }
                if (dur > maxDur) maxDur = dur

                if (mime.startsWith("video/") && !hasVideo) {
                    hasVideo = true
                    vMime = mime
                } else if (mime.startsWith("audio/") && !hasAudio) {
                    hasAudio = true
                    aMime = mime
                }
            }
            MediaStreamInspection(
                hasVideoTrack = hasVideo,
                hasAudioTrack = hasAudio,
                videoMime = vMime,
                audioMime = aMime,
                durationUs = maxDur
            )
        } catch (_: Exception) {
            MediaStreamInspection(false, false, null, null, 0L)
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun validatePlayableMediaFile(file: File, expectedType: MediaType): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        return when (expectedType) {
            MediaType.IMAGE -> hasValidImageSignature(file)
            MediaType.VIDEO -> inspectMediaFile(file).hasVideoTrack
            MediaType.AUDIO -> inspectMediaFile(file).hasAudioTrack
        }
    }

    private fun hasValidImageSignature(file: File): Boolean {
        return runCatching {
            val header = ByteArray(12)
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 4L) return false
                raf.read(header)
            }
            val isJpeg = header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte()
            val isPng = header[0] == 0x89.toByte() && header[1] == 0x50.toByte()
            val isGif = header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte()
            val isRiff = header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
                header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte()
            isJpeg || isPng || isGif || isRiff
        }.getOrDefault(false)
    }

    companion object {
        /**
         * Pure codec compatibility planner: prevents muxing incompatible codecs
         * (e.g. Opus audio into MP4) without explicit transcoding or compatible container selection.
         */
        fun buildMergePlan(
            videoMime: String?,
            audioMime: String?
        ): MergeExecutionPlan {
            val v = videoMime?.lowercase(Locale.US).orEmpty()
            val a = audioMime?.lowercase(Locale.US).orEmpty()

            val isWebmVideo = "vp9" in v || "vp8" in v || "vp09" in v || "av01" in v || "av1" in v
            val isWebmAudio = "opus" in a || "vorbis" in a
            val isMp4Audio = "mp4a" in a || "aac" in a || "mpeg" in a || "mp3" in a

            return when {
                isWebmVideo && isWebmAudio -> MergeExecutionPlan(
                    outputExtension = "webm",
                    outputMimeType = "video/webm",
                    videoCodecArgs = listOf("-c:v", "copy"),
                    audioCodecArgs = listOf("-c:a", "copy")
                )
                !isWebmVideo && isMp4Audio -> MergeExecutionPlan(
                    outputExtension = "mp4",
                    outputMimeType = "video/mp4",
                    videoCodecArgs = listOf("-c:v", "copy"),
                    audioCodecArgs = listOf("-c:a", "copy")
                )
                !isWebmVideo && isWebmAudio -> MergeExecutionPlan(
                    // H.264/HEVC + Opus -> transcode audio cleanly to AAC for universal Android MP4 playback
                    outputExtension = "mp4",
                    outputMimeType = "video/mp4",
                    videoCodecArgs = listOf("-c:v", "copy"),
                    audioCodecArgs = listOf("-c:a", "aac", "-b:a", "192k")
                )
                "vp8" in v && !isWebmAudio -> MergeExecutionPlan(
                    // VP8 + AAC is safest in Matroska (MKV) without costly video re-encoding
                    outputExtension = "mkv",
                    outputMimeType = "video/x-matroska",
                    videoCodecArgs = listOf("-c:v", "copy"),
                    audioCodecArgs = listOf("-c:a", "copy")
                )
                else -> MergeExecutionPlan(
                    // VP9/AV1 + AAC fits modern MP4 cleanly; copy compatible streams or transcode audio to AAC
                    outputExtension = "mp4",
                    outputMimeType = "video/mp4",
                    videoCodecArgs = listOf("-c:v", "copy"),
                    audioCodecArgs = if (isMp4Audio) listOf("-c:a", "copy") else listOf("-c:a", "aac", "-b:a", "192k")
                )
            }
        }
    }
}
