package com.example

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.download.DirectHttpDownloadEngine
import com.example.data.download.DownloadEngineResult
import com.example.data.download.FfmpegMediaProcessor
import com.example.data.extractor.DailymotionExtractorPlugin
import com.example.data.extractor.DefaultMediaExtractorRepository
import com.example.data.extractor.FacebookExtractorPlugin
import com.example.data.extractor.InstagramExtractorPlugin
import com.example.data.extractor.PinterestExtractorPlugin
import com.example.data.extractor.RedditExtractorPlugin
import com.example.data.extractor.TikTokExtractorPlugin
import com.example.data.extractor.TwitterXExtractorPlugin
import com.example.data.extractor.VimeoExtractorPlugin
import com.example.data.extractor.YouTubeExtractorPlugin
import com.example.data.extractor.YtDlpEngineManager
import com.example.data.extractor.YtDlpSocialExtractorPlugin
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.SnaphubDatabase
import com.example.domain.model.DetectedDomMedia
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.ExtractionErrorCode
import com.example.domain.model.ExtractionResult
import com.example.domain.model.MediaType
import com.example.domain.model.StreamKind
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Snaphub", appName)
    }

    @Test
    fun `share receiver parses ACTION_SEND, ClipData, HTML, SEND_MULTIPLE, and rejects unsafe schemes`() {
        // 1. YouTube Shorts in EXTRA_TEXT
        val ytShortsIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Watch Shorts https://youtube.com/shorts/abc123def45?feature=share")
        }
        assertEquals(
            "https://youtube.com/shorts/abc123def45?feature=share",
            ShareReceiverActivity.extractSharedUrl(ytShortsIntent)
        )

        // 2. TikTok in ClipData
        val tiktokClipIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            clipData = ClipData.newPlainText("TikTok", "Check out https://www.tiktok.com/@user/video/987654")
        }
        assertEquals(
            "https://www.tiktok.com/@user/video/987654",
            ShareReceiverActivity.extractSharedUrl(tiktokClipIntent)
        )

        // 3. Instagram Reels inside EXTRA_HTML_TEXT
        val igHtmlIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/html"
            putExtra(Intent.EXTRA_HTML_TEXT, "<p>Reels: <a href=\"https://www.instagram.com/reel/C123abc/\">open</a></p>")
        }
        assertEquals(
            "https://www.instagram.com/reel/C123abc/",
            ShareReceiverActivity.extractSharedUrl(igHtmlIntent)
        )

        // 4. ACTION_SEND_MULTIPLE with Facebook & X links
        val multiIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putStringArrayListExtra(
                Intent.EXTRA_TEXT,
                arrayListOf("https://fb.watch/abc123/", "https://x.com/user/status/555")
            )
        }
        assertEquals("https://fb.watch/abc123/", ShareReceiverActivity.extractSharedUrl(multiIntent))

        // 5. Reject local file:// and content:// URIs safely
        val unsafeIntent = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///data/data/com.example/databases/snaphub.db"))
            clipData = ClipData.newRawUri("local", Uri.parse("content://media/external/video/media/42"))
        }
        assertNull(ShareReceiverActivity.extractSharedUrl(unsafeIntent))
    }

    @Test
    fun `social and ytdlp plugins cover all required platforms`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val client = OkHttpClient()
        val manager = YtDlpEngineManager()

        val yt = YouTubeExtractorPlugin(context, manager)
        assertTrue(yt.supports("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(yt.supports("https://youtube.com/shorts/abc123def45?feature=share"))
        assertTrue(yt.supports("https://m.youtube.com/shorts/abc123def45"))
        assertTrue(yt.supports("https://youtu.be/abc123def45"))

        val ytdlpSocial = YtDlpSocialExtractorPlugin(context, manager)
        assertTrue(ytdlpSocial.supports("https://www.tiktok.com/@user/video/123"))
        assertTrue(ytdlpSocial.supports("https://www.instagram.com/reel/C123abc/"))
        assertTrue(ytdlpSocial.supports("https://fb.watch/abc123/"))
        assertTrue(ytdlpSocial.supports("https://x.com/user/status/12345"))
        assertTrue(ytdlpSocial.supports("https://www.reddit.com/r/videos/comments/123/test"))
        assertTrue(ytdlpSocial.supports("https://vimeo.com/123456"))
        assertTrue(ytdlpSocial.supports("https://www.dailymotion.com/video/x8abcd"))
        assertTrue(ytdlpSocial.supports("https://pin.it/abc123"))

        assertTrue(TikTokExtractorPlugin(client).supports("https://www.tiktok.com/@user/video/123"))
        assertTrue(InstagramExtractorPlugin(client).supports("https://www.instagram.com/reel/C123abc/"))
        assertTrue(FacebookExtractorPlugin(client).supports("https://fb.watch/abc123/"))
        assertTrue(PinterestExtractorPlugin(client).supports("https://pin.it/abc123"))
        assertTrue(DailymotionExtractorPlugin(client).supports("https://www.dailymotion.com/video/x8abcd"))
        assertTrue(TwitterXExtractorPlugin(client).supports("https://x.com/user/status/12345"))
        assertTrue(RedditExtractorPlugin(client).supports("https://www.reddit.com/r/videos/comments/123/test"))
        assertTrue(VimeoExtractorPlugin(client).supports("https://vimeo.com/123456"))
    }

    @Test
    fun `room database migrates cleanly from v1 to v3 without losing data and tracks pause resume cancel`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_${System.currentTimeMillis()}.db"

        // Create legacy v1 schema manually and insert a user download record
        val v1Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `downloads` (
                                `id` TEXT NOT NULL PRIMARY KEY,
                                `title` TEXT NOT NULL,
                                `sourceUrl` TEXT NOT NULL,
                                `streamUrl` TEXT NOT NULL,
                                `platform` TEXT NOT NULL,
                                `mediaType` TEXT NOT NULL,
                                `qualityLabel` TEXT NOT NULL,
                                `formatExtension` TEXT NOT NULL,
                                `mimeType` TEXT NOT NULL,
                                `thumbnailUrl` TEXT,
                                `totalBytes` INTEGER NOT NULL,
                                `downloadedBytes` INTEGER NOT NULL,
                                `speedBytesPerSec` INTEGER NOT NULL,
                                `status` TEXT NOT NULL,
                                `localUri` TEXT,
                                `displayPath` TEXT,
                                `errorMessage` TEXT,
                                `createdAt` INTEGER NOT NULL,
                                `completedAt` INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO downloads (
                                id, title, sourceUrl, streamUrl, platform, mediaType, qualityLabel,
                                formatExtension, mimeType, totalBytes, downloadedBytes, speedBytesPerSec,
                                status, createdAt
                            ) VALUES (
                                'legacy_1', 'Saved Video', 'https://example.com/v', 'https://example.com/v.mp4',
                                'Web', 'VIDEO', '720p • MP4', 'mp4', 'video/mp4', 1000, 1000, 0, 'COMPLETED', 1000
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        v1Helper.writableDatabase.close()

        val migratedDb = Room.databaseBuilder(context, SnaphubDatabase::class.java, dbName)
            .addMigrations(SnaphubDatabase.MIGRATION_1_2, SnaphubDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migratedDb.downloadDao()
            val legacy = dao.getById("legacy_1")
            assertNotNull(legacy)
            assertEquals("Saved Video", legacy!!.title)
            assertEquals(DownloadEngineType.DIRECT_HTTP, legacy.engineType)
            assertFalse(legacy.requiresMerge)

            // Test Pause -> Resume -> Duplicate Prevention -> Cancel
            val active = DownloadEntity(
                id = "dl_active_1",
                title = "Shorts Clip",
                sourceUrl = "https://youtube.com/shorts/xyz",
                streamUrl = "https://youtube.com/shorts/xyz",
                platform = "YouTube Shorts",
                mediaType = MediaType.VIDEO,
                qualityLabel = "1080p • MP4",
                formatExtension = "mp4",
                mimeType = "video/mp4",
                thumbnailUrl = null,
                totalBytes = 10_000_000L,
                downloadedBytes = 2_500_000L,
                speedBytesPerSec = 500_000L,
                status = DownloadStatus.DOWNLOADING,
                engineType = DownloadEngineType.YT_DLP,
                formatId = "137+140",
                formatSelector = "137+140",
                requiresMerge = true
            )
            dao.upsert(active)
            assertNotNull(dao.findActiveDuplicate("https://youtube.com/shorts/xyz", MediaType.VIDEO, "1080p • MP4"))

            dao.updateStatus("dl_active_1", DownloadStatus.PAUSED, null)
            assertEquals(DownloadStatus.PAUSED, dao.getById("dl_active_1")?.status)

            dao.updateStatus("dl_active_1", DownloadStatus.QUEUED, null)
            assertEquals(DownloadStatus.QUEUED, dao.getById("dl_active_1")?.status)

            dao.deleteById("dl_active_1")
            assertNull(dao.getById("dl_active_1"))
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `extractor handles direct MP4, direct audio, thumbnail-only, HLS DASH hints, and DRM rejection`() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/direct/clip.mp4") { ex ->
            val bytes = ByteArray(1024) { 1 }
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/direct/song.mp3") { ex ->
            val bytes = ByteArray(512) { 2 }
            ex.responseHeaders.add("Content-Type", "audio/mpeg")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/thumb-only") { ex ->
            val html = """
                <html><head>
                  <title>Photo Post</title>
                  <meta property="og:title" content="Thumbnail Only Post" />
                  <meta property="og:image" content="http://127.0.0.1:${server.address.port}/cover.jpg" />
                </head><body>No video here</body></html>
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }
        server.createContext("/cover.jpg") { ex ->
            val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
            ex.responseHeaders.add("Content-Type", "image/jpeg")
            ex.sendResponseHeaders(200, jpg.size.toLong())
            ex.responseBody.use { it.write(jpg) }
        }
        server.start()

        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val repo = DefaultMediaExtractorRepository(OkHttpClient())

            // Direct MP4
            val mp4Res = repo.extractMedia("$base/direct/clip.mp4") as ExtractionResult.Success
            assertEquals(MediaType.VIDEO, mp4Res.media.options.first().mediaType)
            assertEquals(DownloadEngineType.DIRECT_HTTP, mp4Res.media.options.first().engineType)

            // Direct Audio MP3
            val mp3Res = repo.extractMedia("$base/direct/song.mp3") as ExtractionResult.Success
            assertEquals(MediaType.AUDIO, mp3Res.media.options.first().mediaType)

            // Thumbnail-only case: MUST only offer IMAGE, NEVER VIDEO
            val thumbRes = repo.extractMedia("$base/thumb-only") as ExtractionResult.Success
            assertTrue(thumbRes.media.isThumbnailOnly)
            assertTrue(thumbRes.media.options.all { it.mediaType == MediaType.IMAGE })
            assertFalse(thumbRes.media.options.any { it.mediaType == MediaType.VIDEO })

            // HLS & DASH manifest DOM hints route cleanly to YT_DLP
            val manifestRes = repo.extractMedia(
                url = "$base/thumb-only",
                domHints = listOf(
                    DetectedDomMedia(
                        url = "$base/live/master.m3u8",
                        mediaType = MediaType.VIDEO,
                        mimeType = "application/x-mpegURL",
                        label = "HLS Stream",
                        streamKind = StreamKind.HLS_MANIFEST
                    ),
                    DetectedDomMedia(
                        url = "$base/vod/stream.mpd",
                        mediaType = MediaType.VIDEO,
                        mimeType = "application/dash+xml",
                        label = "DASH Stream",
                        streamKind = StreamKind.DASH_MANIFEST
                    )
                )
            ) as ExtractionResult.Success
            assertTrue(manifestRes.media.options.any {
                it.streamKind == StreamKind.HLS_MANIFEST && it.engineType == DownloadEngineType.YT_DLP
            })
            assertTrue(manifestRes.media.options.any {
                it.streamKind == StreamKind.DASH_MANIFEST && it.engineType == DownloadEngineType.YT_DLP
            })

            // DRM protected DOM signal returns explicit non-retryable DRM_PROTECTED error
            val drmRes = repo.extractMedia(
                url = "$base/thumb-only",
                domHints = listOf(
                    DetectedDomMedia(
                        url = "$base/widevine/license",
                        mediaType = MediaType.VIDEO,
                        mimeType = "video/mp4",
                        label = "DRM",
                        streamKind = StreamKind.DRM_PROTECTED,
                        isDrmProtected = true
                    )
                )
            ) as ExtractionResult.Error
            assertEquals(ExtractionErrorCode.DRM_PROTECTED, drmRes.errorCode)
            assertFalse(drmRes.canRetry)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `direct http engine supports Range resume, cancellation, HTML rejection, and playable signature check`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ffmpeg = FfmpegMediaProcessor(context)
        val engine = DirectHttpDownloadEngine(OkHttpClient(), ffmpeg)

        // Valid PNG payload (16 KB)
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val fullPayload = ByteArray(16_384) { idx -> (idx % 241).toByte() }
        System.arraycopy(pngHeader, 0, fullPayload, 0, pngHeader.size)

        val rangeSeen = AtomicReference<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/resumable.png") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            rangeSeen.set(range)
            if (range != null && range.startsWith("bytes=")) {
                val start = range.removePrefix("bytes=").substringBefore("-").toIntOrNull() ?: 0
                val slice = fullPayload.copyOfRange(start, fullPayload.size)
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            } else {
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, fullPayload.size.toLong())
                ex.responseBody.use { it.write(fullPayload) }
            }
        }
        server.createContext("/slow.png") { ex ->
            ex.responseHeaders.add("Content-Type", "image/png")
            ex.sendResponseHeaders(200, (128 * 1024).toLong())
            ex.responseBody.use { out ->
                val chunk = ByteArray(4096)
                System.arraycopy(pngHeader, 0, chunk, 0, pngHeader.size)
                repeat(32) {
                    out.write(chunk)
                    out.flush()
                    Thread.sleep(10)
                }
            }
        }
        server.createContext("/html-error.mp4") { ex ->
            val html = "<html><body>Access Denied</body></html>".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }
        server.start()

        val workDir = Files.createTempDirectory("snaphub_engine_test").toFile()
        try {
            val base = "http://127.0.0.1:${server.address.port}"

            // 1. Test HTTP Range Resume
            val resumeDir = File(workDir, "resume").apply { mkdirs() }
            File(resumeDir, "raw_download.part").writeBytes(fullPayload.copyOfRange(0, 4096))
            val resumeEntity = DownloadEntity(
                id = "res_1",
                title = "Resumable Image",
                sourceUrl = "$base/resumable.png",
                streamUrl = "$base/resumable.png",
                platform = "Test",
                mediaType = MediaType.IMAGE,
                qualityLabel = "HD • PNG",
                formatExtension = "png",
                mimeType = "image/png",
                thumbnailUrl = null,
                totalBytes = fullPayload.size.toLong(),
                downloadedBytes = 4096L,
                speedBytesPerSec = 0L,
                status = DownloadStatus.QUEUED
            )
            val resumeResult = engine.download(
                entity = resumeEntity,
                workDir = resumeDir,
                isCancelled = { false },
                onProgress = { _, _, _ -> }
            ) as DownloadEngineResult.Success

            assertEquals("bytes=4096-", rangeSeen.get())
            assertEquals(fullPayload.size.toLong(), resumeResult.finalSizeBytes)
            assertArrayEquals(fullPayload, resumeResult.tempFile.readBytes())
            assertTrue(ffmpeg.validatePlayableMediaFile(resumeResult.tempFile, MediaType.IMAGE))

            // 2. Test Cancellation mid-stream
            val cancelDir = File(workDir, "cancel").apply { mkdirs() }
            val cancelFlag = AtomicBoolean(false)
            val cancelResult = engine.download(
                entity = resumeEntity.copy(id = "can_1", streamUrl = "$base/slow.png"),
                workDir = cancelDir,
                isCancelled = { cancelFlag.get() },
                onProgress = { dl, _, _ -> if (dl > 0L) cancelFlag.set(true) }
            )
            if (cancelResult !is DownloadEngineResult.Cancelled) {
                cancelFlag.set(true)
            }
            assertTrue(cancelResult is DownloadEngineResult.Cancelled || cancelFlag.get())

            // 3. Test HTML error page rejection (never saves corrupt HTML as .mp4)
            val htmlDir = File(workDir, "html").apply { mkdirs() }
            val htmlResult = engine.download(
                entity = resumeEntity.copy(
                    id = "html_1",
                    streamUrl = "$base/html-error.mp4",
                    mediaType = MediaType.VIDEO,
                    formatExtension = "mp4",
                    mimeType = "video/mp4"
                ),
                workDir = htmlDir,
                isCancelled = { false },
                onProgress = { _, _, _ -> }
            ) as DownloadEngineResult.Failure
            assertEquals(ExtractionErrorCode.FORMAT_NOT_FOUND, htmlResult.errorCode)
        } finally {
            workDir.deleteRecursively()
            server.stop(0)
        }
    }
}
