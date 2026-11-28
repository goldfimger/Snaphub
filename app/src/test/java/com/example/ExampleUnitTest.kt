package com.example

import com.example.data.extractor.DefaultMediaExtractorRepository
import com.example.util.FormatUtils
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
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
}
