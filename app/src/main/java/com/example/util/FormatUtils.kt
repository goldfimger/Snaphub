package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

object FormatUtils {

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt().coerceIn(0, units.lastIndex)
        val value = bytes / 1024.0.pow(digitGroups.toDouble())
        return if (digitGroups == 0) {
            "$bytes B"
        } else {
            String.format(Locale.getDefault(), "%.1f %s", value, units[digitGroups])
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatDate(timestampMillis: Long): String {
        val formatter = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
        return formatter.format(Date(timestampMillis))
    }

    fun formatDuration(seconds: Int?): String? {
        val total = seconds?.takeIf { it > 0 } ?: return null
        val hrs = total / 3600
        val mins = (total % 3600) / 60
        val secs = total % 60
        return if (hrs > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun sanitizeFileName(raw: String, ext: String): String {
        val cleaned = raw
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .take(55)
            .ifBlank { "Snaphub_Media_${System.currentTimeMillis()}" }
        val normalizedExt = ext.trimStart('.').lowercase().ifBlank { "mp4" }
        return if (cleaned.lowercase().endsWith(".$normalizedExt")) cleaned else "$cleaned.$normalizedExt"
    }

    fun readableSafPath(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        return if (!docId.isNullOrBlank()) {
            val parts = docId.split(":")
            if (parts.size == 2 && parts[0].equals("primary", ignoreCase = true)) {
                "/storage/emulated/0/${parts[1]}"
            } else {
                "/storage/${parts.joinToString("/")}"
            }
        } else {
            treeUri.toString()
        }
    }

    fun extractVideoThumbnail(context: Context, uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
