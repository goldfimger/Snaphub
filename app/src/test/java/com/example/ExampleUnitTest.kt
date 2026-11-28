package com.example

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
import com.example.domain.model.MediaType
import com.example.ui.browser.BrowserViewModel
import com.example.util.FormatUtils
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun extractsUrlFromSharedSocialText() {
        val repo = DefaultMediaExtractorRepository(OkHttpClient())
        val url = repo.extractUrlFromSharedText(
            "Lihat video keren ini! https://youtu.be/dQw4w9WgXcQ?si=123"
        )
        assertEquals("https://youtu.be/dQw4w9WgXcQ?si=123", url)
    }

    @Test
    fun formatsBytesAndSanitizesFilename() {
        assertEquals("0 B", FormatUtils.formatBytes(0L))
        assertEquals("1.0 KB", FormatUtils.formatBytes(1024L))
        assertEquals("Video_Keren.mp4", FormatUtils.sanitizeFileName("Video/Keren", "mp4"))
    }

    @Test
    fun socialPluginsSupportShortsAndMajorPlatforms() {
        val client = OkHttpClient()
        val yt = YouTubeExtractorPlugin(client)
        assertTrue(yt.supports("https://youtube.com/shorts/abc123def45?feature=share"))
        assertTrue(yt.supports("https://m.youtube.com/shorts/abc123def45"))
        assertTrue(yt.supports("https://youtu.be/abc123def45"))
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
    fun sniffsGoogleVideoAndStripsChunkRangeParams() {
        val raw = "https://rr3---sn-ogueln7e.googlevideo.com/videoplayback?itag=18&range=0-131071&rn=5&rbuf=0&mime=video/mp4"
        val detected = BrowserViewModel.sniffNetworkMediaUrl(raw)
        assertNotNull(detected)
        assertEquals(MediaType.VIDEO, detected!!.mediaType)
        assertFalse(detected.url.contains("range="))
        assertFalse(detected.url.contains("rn="))
        assertFalse(detected.url.contains("rbuf="))
        assertTrue(detected.url.contains("itag=18"))
    }
}
