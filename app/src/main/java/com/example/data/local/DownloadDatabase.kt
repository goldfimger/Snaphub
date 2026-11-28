package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.MediaType
import kotlinx.coroutines.flow.Flow

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @androidx.room.PrimaryKey val id: String,
    val title: String,
    val sourceUrl: String,
    val streamUrl: String,
    val platform: String,
    val mediaType: MediaType,
    val qualityLabel: String,
    val formatExtension: String,
    val mimeType: String,
    val thumbnailUrl: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val status: DownloadStatus,
    val localUri: String? = null,
    val displayPath: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val engineType: DownloadEngineType = DownloadEngineType.DIRECT_HTTP,
    val formatId: String? = null,
    val formatSelector: String? = null,
    val audioStreamUrl: String? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val requiresMerge: Boolean = false,
    val requiresAudioExtraction: Boolean = false,
    val targetAudioFormat: String? = null,
    val requestHeadersJson: String? = null,
    val retryCount: Int = 0
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)
}

class SnaphubTypeConverters {
    @TypeConverter
    fun fromMediaType(value: MediaType): String = value.name

    @TypeConverter
    fun toMediaType(value: String): MediaType =
        runCatching { MediaType.valueOf(value) }.getOrDefault(MediaType.VIDEO)

    @TypeConverter
    fun fromDownloadStatus(value: DownloadStatus): String = value.name

    @TypeConverter
    fun toDownloadStatus(value: String): DownloadStatus =
        runCatching { DownloadStatus.valueOf(value) }.getOrDefault(DownloadStatus.QUEUED)

    @TypeConverter
    fun fromDownloadEngineType(value: DownloadEngineType): String = value.name

    @TypeConverter
    fun toDownloadEngineType(value: String): DownloadEngineType =
        runCatching { DownloadEngineType.valueOf(value) }.getOrDefault(DownloadEngineType.DIRECT_HTTP)
}

@Dao
interface DownloadDao {
    @Query(
        "SELECT * FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING', 'PAUSED', 'FAILED') ORDER BY createdAt DESC"
    )
    fun observeActiveDownloads(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status = 'COMPLETED' ORDER BY completedAt DESC, createdAt DESC")
    fun observeCompletedDownloads(): Flow<List<DownloadEntity>>

    @Query("SELECT COUNT(*) FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING')")
    fun observeRunningCount(): Flow<Int>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadEntity?

    @Query(
        """
        SELECT * FROM downloads
        WHERE sourceUrl = :sourceUrl
          AND mediaType = :mediaType
          AND qualityLabel = :qualityLabel
          AND status IN ('QUEUED', 'DOWNLOADING', 'PAUSED')
        LIMIT 1
        """
    )
    suspend fun findActiveDuplicate(
        sourceUrl: String,
        mediaType: MediaType,
        qualityLabel: String
    ): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: DownloadEntity)

    @Query(
        "UPDATE downloads SET downloadedBytes = :downloaded, totalBytes = :total, speedBytesPerSec = :speed, status = :status WHERE id = :id"
    )
    suspend fun updateProgress(
        id: String,
        downloaded: Long,
        total: Long,
        speed: Long,
        status: DownloadStatus
    )

    @Query("UPDATE downloads SET status = :status, speedBytesPerSec = 0, errorMessage = :error WHERE id = :id")
    suspend fun updateStatus(id: String, status: DownloadStatus, error: String? = null)

    @Query("UPDATE downloads SET streamUrl = :streamUrl, audioStreamUrl = :audioStreamUrl WHERE id = :id")
    suspend fun updateStreamUrls(id: String, streamUrl: String, audioStreamUrl: String?)

    @Query(
        "UPDATE downloads SET status = 'COMPLETED', downloadedBytes = :finalSize, totalBytes = :finalSize, speedBytesPerSec = 0, localUri = :localUri, displayPath = :displayPath, completedAt = :completedAt, errorMessage = NULL WHERE id = :id"
    )
    suspend fun markCompleted(
        id: String,
        finalSize: Long,
        localUri: String,
        displayPath: String,
        completedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Entity(tableName = "browser_history")
data class BrowserHistoryEntity(
    @androidx.room.PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String,
    val domain: String,
    val visitedAt: Long = System.currentTimeMillis()
)

@Dao
interface BrowserHistoryDao {
    @Query("SELECT * FROM browser_history ORDER BY visitedAt DESC LIMIT 200")
    fun observeHistory(): Flow<List<BrowserHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: BrowserHistoryEntity)

    @Query("DELETE FROM browser_history WHERE url = :url")
    suspend fun deleteByUrl(url: String)

    @Query("DELETE FROM browser_history WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM browser_history")
    suspend fun clearAll()
}

class BrowserHistoryRepository(private val dao: BrowserHistoryDao) {
    val history: Flow<List<BrowserHistoryEntity>> = dao.observeHistory()

    suspend fun recordVisit(url: String, title: String, domain: String) {
        dao.deleteByUrl(url)
        dao.insert(
            BrowserHistoryEntity(
                url = url,
                title = title,
                domain = domain,
                visitedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteById(id: Long) = dao.deleteById(id)

    suspend fun clearAll() = dao.clearAll()
}

@Database(
    entities = [DownloadEntity::class, BrowserHistoryEntity::class],
    version = 3,
    exportSchema = false
)
@TypeConverters(SnaphubTypeConverters::class)
abstract class SnaphubDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun browserHistoryDao(): BrowserHistoryDao

    companion object {
        @Volatile
        private var INSTANCE: SnaphubDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `browser_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `url` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `domain` TEXT NOT NULL,
                        `visitedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `engineType` TEXT NOT NULL DEFAULT 'DIRECT_HTTP'")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `formatId` TEXT")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `formatSelector` TEXT")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `audioStreamUrl` TEXT")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `videoCodec` TEXT")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `audioCodec` TEXT")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `requiresMerge` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `requiresAudioExtraction` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `targetAudioFormat` TEXT")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `requestHeadersJson` TEXT")
                db.execSQL("ALTER TABLE `downloads` ADD COLUMN `retryCount` INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun getInstance(context: Context): SnaphubDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SnaphubDatabase::class.java,
                    "snaphub_downloads.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
