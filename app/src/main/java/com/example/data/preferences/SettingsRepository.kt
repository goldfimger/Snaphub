package com.example.data.preferences

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

private val Context.snaphubDataStore: DataStore<Preferences> by preferencesDataStore(name = "snaphub_settings")

data class StorageFolderConfig(
    val safTreeUri: String? = null,
    val displayPath: String = DEFAULT_DISPLAY_PATH,
    val preferSystemDownloadManager: Boolean = false
) {
    companion object {
        val DEFAULT_DISPLAY_PATH: String =
            "${Environment.getExternalStorageDirectory().absolutePath}/Snaphub"
    }
}

data class DeviceStorageStats(
    val totalBytes: Long,
    val availableBytes: Long,
    val usedBytes: Long
) {
    val usedFraction: Float
        get() = if (totalBytes > 0L) (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SAF_TREE_URI = stringPreferencesKey("saf_tree_uri")
        val DISPLAY_STORAGE_PATH = stringPreferencesKey("display_storage_path")
        val PREFER_SYSTEM_DM = booleanPreferencesKey("prefer_system_dm")
    }

    val storageConfig: Flow<StorageFolderConfig> = context.snaphubDataStore.data.map { prefs ->
        StorageFolderConfig(
            safTreeUri = prefs[Keys.SAF_TREE_URI],
            displayPath = prefs[Keys.DISPLAY_STORAGE_PATH] ?: StorageFolderConfig.DEFAULT_DISPLAY_PATH,
            preferSystemDownloadManager = prefs[Keys.PREFER_SYSTEM_DM] ?: false
        )
    }

    suspend fun setCustomSafFolder(uri: Uri, readablePath: String) {
        context.snaphubDataStore.edit { prefs ->
            prefs[Keys.SAF_TREE_URI] = uri.toString()
            prefs[Keys.DISPLAY_STORAGE_PATH] = readablePath
        }
    }

    suspend fun resetDefaultFolder() {
        context.snaphubDataStore.edit { prefs ->
            prefs.remove(Keys.SAF_TREE_URI)
            prefs[Keys.DISPLAY_STORAGE_PATH] = StorageFolderConfig.DEFAULT_DISPLAY_PATH
        }
    }

    suspend fun setPreferSystemDownloadManager(enabled: Boolean) {
        context.snaphubDataStore.edit { prefs ->
            prefs[Keys.PREFER_SYSTEM_DM] = enabled
        }
    }

    suspend fun calculateCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        val dirs = listOfNotNull(
            context.cacheDir,
            context.externalCacheDir,
            File(context.applicationInfo.dataDir, "app_webview/Cache"),
            File(context.applicationInfo.dataDir, "app_webview/Default/Cache"),
            File(context.applicationInfo.dataDir, "app_webview/Default/Code Cache")
        )
        dirs.distinctBy { it.absolutePath }.sumOf { directorySize(it) }
    }

    suspend fun clearAllCache(): Long {
        withContext(Dispatchers.Main) {
            runCatching {
                WebStorage.getInstance().deleteAllData()
            }
        }
        withContext(Dispatchers.IO) {
            listOfNotNull(
                context.cacheDir,
                context.externalCacheDir,
                File(context.applicationInfo.dataDir, "app_webview/Cache"),
                File(context.applicationInfo.dataDir, "app_webview/Default/Cache"),
                File(context.applicationInfo.dataDir, "app_webview/Default/Code Cache")
            ).distinctBy { it.absolutePath }.forEach { dir ->
                deleteDirContents(dir)
            }
        }
        return calculateCacheSizeBytes()
    }

    fun getDeviceStorageStats(): DeviceStorageStats {
        return runCatching {
            val path = Environment.getDataDirectory().path
            val stat = StatFs(path)
            val total = stat.totalBytes
            val available = stat.availableBytes
            val used = (total - available).coerceAtLeast(0L)
            DeviceStorageStats(totalBytes = total, availableBytes = available, usedBytes = used)
        }.getOrDefault(DeviceStorageStats(0L, 0L, 0L))
    }

    private fun directorySize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { directorySize(it) } ?: 0L
    }

    private fun deleteDirContents(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                deleteDirContents(child)
                child.delete()
            } else {
                child.delete()
            }
        }
    }
}
