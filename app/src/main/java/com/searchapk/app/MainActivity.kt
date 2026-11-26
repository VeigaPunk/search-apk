package com.searchapk.app

import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.searchapk.app.core.AuthState
import com.searchapk.app.ui.nav.AppNavHost
import com.searchapk.app.ui.nav.LocalAppContainer

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val container = (application as SearchApp).container

        // Hold the system splash while the stored session restores, but never longer than
        // SPLASH_HOLD_MS; after that the in-app splash in AppNavHost takes over.
        val start = SystemClock.uptimeMillis()
        splash.setKeepOnScreenCondition {
            container.auth.state.value is AuthState.Loading &&
                SystemClock.uptimeMillis() - start < SPLASH_HOLD_MS
        }

        // Transparent bars; AppTheme sets light/dark bar icons from the in-app theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )

        setContent {
            CompositionLocalProvider(LocalAppContainer provides container) {
                AppNavHost(container)
            }
        }
    }

    private companion object {
        const val SPLASH_HOLD_MS = 1_200L
    }
}
