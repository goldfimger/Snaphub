package com.example

import android.app.Application
import com.example.data.download.CustomExtractorDownloadEngine
import com.example.data.download.DirectHttpDownloadEngine
import com.example.data.download.DownloadCoordinator
import com.example.data.download.DownloadEngineRegistry
import com.example.data.download.FfmpegMediaProcessor
import com.example.data.download.YtDlpDownloadEngine
import com.example.data.extractor.DailymotionExtractorPlugin
import com.example.data.extractor.DefaultMediaExtractorRepository
import com.example.data.extractor.FacebookExtractorPlugin
import com.example.data.extractor.InstagramExtractorPlugin
import com.example.data.extractor.MediaExtractorRepository
import com.example.data.extractor.PinterestExtractorPlugin
import com.example.data.extractor.RedditExtractorPlugin
import com.example.data.extractor.TikTokExtractorPlugin
import com.example.data.extractor.TwitterXExtractorPlugin
import com.example.data.extractor.VimeoExtractorPlugin
import com.example.data.extractor.YouTubeExtractorPlugin
import com.example.data.extractor.YtDlpEngineManager
import com.example.data.extractor.YtDlpSocialExtractorPlugin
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

    val ytDlpEngineManager: YtDlpEngineManager by lazy {
        YtDlpEngineManager()
    }

    val ffmpegMediaProcessor: FfmpegMediaProcessor by lazy {
        FfmpegMediaProcessor(application)
    }

    val mediaExtractorRepository: MediaExtractorRepository by lazy {
        DefaultMediaExtractorRepository(
            okHttpClient = okHttpClient,
            plugins = listOf(
                YouTubeExtractorPlugin(application, ytDlpEngineManager),
                YtDlpSocialExtractorPlugin(application, ytDlpEngineManager),
                TikTokExtractorPlugin(okHttpClient),
                TwitterXExtractorPlugin(okHttpClient),
                InstagramExtractorPlugin(okHttpClient),
                FacebookExtractorPlugin(okHttpClient),
                PinterestExtractorPlugin(okHttpClient),
                DailymotionExtractorPlugin(okHttpClient),
                RedditExtractorPlugin(okHttpClient),
                VimeoExtractorPlugin(okHttpClient)
            )
        )
    }

    val downloadEngineRegistry: DownloadEngineRegistry by lazy {
        val directEngine = DirectHttpDownloadEngine(
            okHttpClient = okHttpClient,
            ffmpegProcessor = ffmpegMediaProcessor
        )
        val ytDlpEngine = YtDlpDownloadEngine(
            context = application,
            ytDlpEngineManager = ytDlpEngineManager,
            ffmpegProcessor = ffmpegMediaProcessor
        )
        val customEngine = CustomExtractorDownloadEngine(
            directEngine = directEngine,
            extractorRepository = mediaExtractorRepository,
            dao = database.downloadDao()
        )
        DownloadEngineRegistry(
            engines = listOf(directEngine, ytDlpEngine, customEngine),
            ytDlpEngineManager = ytDlpEngineManager,
            ffmpegProcessor = ffmpegMediaProcessor
        )
    }

    val downloadCoordinator: DownloadCoordinator by lazy {
        DownloadCoordinator(
            context = application,
            dao = database.downloadDao(),
            settingsRepository = settingsRepository,
            engineRegistry = downloadEngineRegistry
        )
    }
}

class SnaphubApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Initialize yt-dlp and bundled FFmpeg native engines once in background IO scope
        container.ytDlpEngineManager.initAsync(this)
    }
}
