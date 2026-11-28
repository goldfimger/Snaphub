package com.example

import android.app.Application
import com.example.data.download.DownloadCoordinator
import com.example.data.extractor.DefaultMediaExtractorRepository
import com.example.data.extractor.MediaExtractorRepository
import com.example.data.local.BrowserHistoryRepository
import com.example.data.local.SnaphubDatabase
import com.example.data.preferences.SettingsRepository
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AppContainer(application: Application) {
    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val database: SnaphubDatabase by lazy {
        SnaphubDatabase.getInstance(application)
    }

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(application)
    }

    val browserHistoryRepository: BrowserHistoryRepository by lazy {
        BrowserHistoryRepository(database.browserHistoryDao())
    }

    val mediaExtractorRepository: MediaExtractorRepository by lazy {
        DefaultMediaExtractorRepository(
            okHttpClient = okHttpClient,
            plugins = listOf(
                com.example.data.extractor.YouTubeExtractorPlugin(okHttpClient),
                com.example.data.extractor.TikTokExtractorPlugin(okHttpClient),
                com.example.data.extractor.TwitterXExtractorPlugin(okHttpClient),
                com.example.data.extractor.InstagramExtractorPlugin(okHttpClient),
                com.example.data.extractor.FacebookExtractorPlugin(okHttpClient),
                com.example.data.extractor.PinterestExtractorPlugin(okHttpClient),
                com.example.data.extractor.DailymotionExtractorPlugin(okHttpClient),
                com.example.data.extractor.RedditExtractorPlugin(okHttpClient),
                com.example.data.extractor.VimeoExtractorPlugin(okHttpClient)
            )
        )
    }

    val downloadCoordinator: DownloadCoordinator by lazy {
        DownloadCoordinator(
            context = application,
            dao = database.downloadDao(),
            settingsRepository = settingsRepository
        )
    }
}

class SnaphubApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
