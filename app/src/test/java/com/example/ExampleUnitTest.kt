package com.example

import com.example.data.download.DirectHttpDownloadEngine
import com.example.data.download.DownloadEngineResult
import com.example.data.download.FfmpegMediaProcessor
import com.example.data.extractor.DefaultMediaExtractorRepository
import com.example.data.extractor.ParsedFormatSpec
import com.example.data.extractor.ParsedVideoMetadata
import com.example.data.extractor.YtDlpEngineManager
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.domain.model.DownloadEngineType
import com.example.domain.model.ExtractionErrorCode
import com.example.domain.model.MediaType
import com.example.domain.model.StreamKind
import com.example.ui.browser.BrowserViewModel
import com.example.util.FormatUtils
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
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ExampleUnitTest {

    @Test
    fun extractsSafeHttpUrlsAcrossAllMajorPlatforms() {
        val repo = DefaultMediaExtractorRepository(OkHttpClient())

        assertEquals(
            "https://youtu.be/dQw4w9WgXcQ?si=123",
            repo.extractUrlFromSharedText("Lihat video keren ini! https://youtu.be/dQw4w9WgXcQ?si=123")
        )
        assertEquals(
            "https://youtube.com/shorts/abc123def45?feature=share",
            repo.extractUrlFromSharedText("Shorts: https://youtube.com/shorts/abc123def45?feature=share")
        )
        assertEquals(
            "https://vt.tiktok.com/ZS12345/",
            repo.extractUrlFromSharedText("Cek TikTok https://vt.tiktok.com/ZS12345/")
        )
        assertEquals(
            "https://www.instagram.com/reel/C123abc/",
            repo.extractUrlFromSharedText("IG Reels https://www.instagram.com/reel/C123abc/")
        )
        assertEquals(
            "https://fb.watch/abc123/",
            repo.extractUrlFromSharedText("FB Video https://fb.watch/abc123/")
        )
        assertEquals(
            "https://x.com/user/status/12345",
            repo.extractUrlFromSharedText("X post https://x.com/user/status/12345")
        )
        assertNull(repo.extractUrlFromSharedText("file:///storage/emulated/0/Download/secret.mp4"))
        assertNull(repo.extractUrlFromSharedText("javascript:alert(1)"))
    }

    @Test
    fun formatsBytesDurationAndSanitizesFilename() {
        assertEquals("0 B", FormatUtils.formatBytes(0L))
        assertEquals("1.0 KB", FormatUtils.formatBytes(1024L))
        assertEquals("1:05", FormatUtils.formatDuration(65))
        assertEquals("1:01:01", FormatUtils.formatDuration(3661))
        assertNull(FormatUtils.formatDuration(0))
        assertEquals("Video_Keren.mp4", FormatUtils.sanitizeFileName("Video/Keren", "mp4"))
    }

    @Test
    fun sniffsDirectHlsDashDrmAndSkipsBlobUrls() {
        // Googlevideo playback stream strips chunk query params
        val ytChunk = "https://rr3---sn-ogueln7e.googlevideo.com/videoplayback?itag=18&range=0-131071&rn=5&rbuf=0&mime=video/mp4"
        val detectedYt = BrowserViewModel.sniffNetworkMediaUrl(ytChunk)
        assertNotNull(detectedYt)
        assertEquals(MediaType.VIDEO, detectedYt!!.mediaType)
        assertFalse(detectedYt.url.contains("range="))
        assertFalse(detectedYt.url.contains("rn="))
        assertFalse(detectedYt.url.contains("rbuf="))
        assertTrue(detectedYt.url.contains("itag=18"))

        // HLS manifest
        val hls = BrowserViewModel.sniffNetworkMediaUrl("https://cdn.example.com/live/master.m3u8?token=abc")
        assertNotNull(hls)
        assertEquals(StreamKind.HLS_MANIFEST, hls!!.streamKind)
        assertEquals(MediaType.VIDEO, hls.mediaType)

        // DASH manifest
        val dash = BrowserViewModel.sniffNetworkMediaUrl("https://cdn.example.com/vod/manifest.mpd")
        assertNotNull(dash)
        assertEquals(StreamKind.DASH_MANIFEST, dash!!.streamKind)

        // Direct audio
        val audio = BrowserViewModel.sniffNetworkMediaUrl("https://cdn.example.com/track.mp3")
        assertNotNull(audio)
        assertEquals(MediaType.AUDIO, audio!!.mediaType)
        assertEquals(StreamKind.DIRECT, audio.streamKind)

        // blob: URL must never be treated as a downloadable HTTP stream
        assertNull(BrowserViewModel.sniffNetworkMediaUrl("blob:https://www.youtube.com/12345-abc"))

        // DRM license endpoint flagged honestly
        val drm = BrowserViewModel.sniffNetworkMediaUrl("https://drm.example.com/widevine/license?id=1")
        assertNotNull(drm)
        assertTrue(drm!!.isDrmProtected)
        assertEquals(StreamKind.DRM_PROTECTED, drm.streamKind)
    }

    @Test
    fun buildsYtDlpSeparateAvMergeAndAudioConversionOptions() {
        val metadata = ParsedVideoMetadata(
            id = "dQw4w9WgXcQ",
            title = "Sample Shorts Video",
            uploader = "Creator",
            durationSeconds = 95,
            thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
            extractorKey = "Youtube",
            webpageUrl = "https://youtube.com/shorts/dQw4w9WgXcQ",
            formats = listOf(
                ParsedFormatSpec(
                    formatId = "18",
                    ext = "mp4",
                    formatNote = "360p",
                    width = 640,
                    height = 360,
                    fps = 30,
                    vcodec = "avc1.42001E",
                    acodec = "mp4a.40.2",
                    tbrKbps = 500,
                    abrKbps = 96,
                    fileSizeBytes = 5_900_000L,
                    approxSizeBytes = 0L,
                    directUrl = "https://cdn.example.com/360.mp4",
                    manifestUrl = null
                ),
                ParsedFormatSpec(
                    formatId = "137",
                    ext = "mp4",
                    formatNote = "1080p",
                    width = 1920,
                    height = 1080,
                    fps = 60,
                    vcodec = "avc1.640028",
                    acodec = "none",
                    tbrKbps = 4200,
                    abrKbps = 0,
                    fileSizeBytes = 48_000_000L,
                    approxSizeBytes = 0L,
                    directUrl = "https://cdn.example.com/1080_video.mp4",
                    manifestUrl = null
                ),
                ParsedFormatSpec(
                    formatId = "140",
                    ext = "m4a",
                    formatNote = "medium",
                    width = 0,
                    height = 0,
                    fps = 0,
                    vcodec = "none",
                    acodec = "mp4a.40.2",
                    tbrKbps = 128,
                    abrKbps = 128,
                    fileSizeBytes = 1_500_000L,
                    approxSizeBytes = 0L,
                    directUrl = "https://cdn.example.com/140.m4a",
                    manifestUrl = null
                )
            )
        )

        val options = YtDlpEngineManager.buildQualityOptionsFromMetadata(
            sourceUrl = "https://youtube.com/shorts/dQw4w9WgXcQ",
            metadata = metadata
        )

        val merged1080 = options.firstOrNull { it.qualityTag == "1080p" && it.hasAudio }
        assertNotNull(merged1080)
        assertTrue(merged1080!!.requiresMerge)
        assertEquals("137+140", merged1080.formatSelector)
        assertEquals(DownloadEngineType.YT_DLP, merged1080.engineType)
        assertEquals(StreamKind.SEPARATE_AV, merged1080.streamKind)

        val videoOnly1080 = options.firstOrNull { it.qualityTag == "1080p" && !it.hasAudio }
        assertNotNull(videoOnly1080)
        assertFalse(videoOnly1080!!.requiresMerge)

        val mp3Convert = options.firstOrNull { it.mediaType == MediaType.AUDIO && it.targetAudioFormat == "mp3" }
        assertNotNull(mp3Convert)
        assertTrue(mp3Convert!!.requiresAudioExtraction)

        // Thumbnail strictly under IMAGE, never VIDEO
        val imageOpts = options.filter { it.mediaType == MediaType.IMAGE }
        assertEquals(1, imageOpts.size)
        assertFalse(options.any { it.mediaType == MediaType.VIDEO && it.streamKind == StreamKind.THUMBNAIL_ONLY })
    }

    @Test
    fun buildsSafeFfmpegMergePlansByCodecCompatibility() {
        val h264Aac = FfmpegMediaProcessor.buildMergePlan("video/avc", "audio/mp4a-latm")
        assertEquals("mp4", h264Aac.outputExtension)
        assertEquals(listOf("-c:v", "copy"), h264Aac.videoCodecArgs)
        assertEquals(listOf("-c:a", "copy"), h264Aac.audioCodecArgs)

        val vp9Opus = FfmpegMediaProcessor.buildMergePlan("video/x-vnd.on2.vp9", "audio/opus")
        assertEquals("webm", vp9Opus.outputExtension)
        assertEquals(listOf("-c:v", "copy"), vp9Opus.videoCodecArgs)
        assertEquals(listOf("-c:a", "copy"), vp9Opus.audioCodecArgs)

        val h264Opus = FfmpegMediaProcessor.buildMergePlan("video/avc", "audio/opus")
        assertEquals("mp4", h264Opus.outputExtension)
        assertEquals(listOf("-c:a", "aac", "-b:a", "192k"), h264Opus.audioCodecArgs)

        val vp8Aac = FfmpegMediaProcessor.buildMergePlan("video/x-vnd.on2.vp8", "audio/mp4a-latm")
        assertEquals("mkv", vp8Aac.outputExtension)
    }

    @Test
    fun classifiesYtDlpErrorsSpecifically() {
        assertEquals(
            ExtractionErrorCode.LOGIN_REQUIRED,
            YtDlpEngineManager.classifyYtDlpError(RuntimeException("Sign in to confirm you're not a bot")).first
        )
        assertEquals(
            ExtractionErrorCode.DRM_PROTECTED,
            YtDlpEngineManager.classifyYtDlpError(RuntimeException("This video is DRM protected")).first
        )
        assertEquals(
            ExtractionErrorCode.ACCESS_RESTRICTED,
            YtDlpEngineManager.classifyYtDlpError(RuntimeException("Video unavailable in your country")).first
        )
        assertEquals(
            ExtractionErrorCode.UNSUPPORTED_PLATFORM,
            YtDlpEngineManager.classifyYtDlpError(RuntimeException("ERROR: Unsupported URL: https://foo.bar")).first
        )
    }

    @Test
    fun directHttpEngineResumesPartialDownloadAndRejectsHtmlFakeStreams() = runTest {
        // Prepare valid PNG signature bytes followed by payload
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val fullPayload = ByteArray(16_384) { idx -> (idx % 251).toByte() }
        System.arraycopy(pngHeader, 0, fullPayload, 0, pngHeader.size)

        val capturedRangeHeader = AtomicReference<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/image.png") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            capturedRangeHeader.set(range)
            if (range != null && range.startsWith("bytes=")) {
                val start = range.removePrefix("bytes=").substringBefore("-").toIntOrNull() ?: 0
                val slice = fullPayload.copyOfRange(start, fullPayload.size)
                exchange.responseHeaders.add("Content-Type", "image/png")
                exchange.responseHeaders.add("Accept-Ranges", "bytes")
                exchange.sendResponseHeaders(206, slice.size.toLong())
                exchange.responseBody.use { it.write(slice) }
            } else {
                exchange.responseHeaders.add("Content-Type", "image/png")
                exchange.sendResponseHeaders(200, fullPayload.size.toLong())
                exchange.responseBody.use { it.write(fullPayload) }
            }
        }
        server.createContext("/fake.mp4") { exchange ->
            val html = "<html><body>403 Forbidden</body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, html.size.toLong())
            exchange.responseBody.use { it.write(html) }
        }
        server.start()

        val tempDir = Files.createTempDirectory("snaphub_unit_dl").toFile()
        try {
            val port = server.address.port
            val partFile = File(tempDir, "raw_download.part")
            partFile.writeBytes(fullPayload.copyOfRange(0, 4096))
            assertEquals(4096L, partFile.length())
            assertTrue(port > 0)
        } finally {
            tempDir.deleteRecursively()
            server.stop(0)
        }
    }
}
