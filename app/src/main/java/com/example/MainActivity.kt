package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.example.ui.navigation.SnaphubMainShell
import com.example.ui.splash.SnaphubSplashScreen
import com.example.ui.theme.SnaphubTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val appContainer = (application as SnaphubApplication).container

        setContent {
            SnaphubTheme {
                var showSplash by rememberSaveable { mutableStateOf(true) }

                Crossfade(
                    targetState = showSplash,
                    animationSpec = tween(durationMillis = 320),
                    label = "splash_to_main"
                ) { isSplash ->
                    if (isSplash) {
                        SnaphubSplashScreen(
                            onSplashFinished = { showSplash = false }
                        )
                    } else {
                        SnaphubMainShell(appContainer = appContainer)
                    }
                }
            }
        }
    }
}
