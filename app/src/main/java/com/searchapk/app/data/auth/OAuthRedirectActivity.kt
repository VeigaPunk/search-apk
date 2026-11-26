package com.searchapk.app.data.auth

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.searchapk.app.SearchApp
import com.searchapk.app.MainActivity

/**
 * Receives `com.searchapk.app:/oauth2redirect?code=…&state=…` (declared in AndroidManifest.xml),
 * hands it to the auth repository, brings [MainActivity] back to the front (closing the Custom
 * Tab above it) and finishes without drawing anything. Works after process death: the repository
 * restores the pending request from storage.
 */
class OAuthRedirectActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreated instance (savedInstanceState != null) has already delivered its redirect.
        if (savedInstanceState == null) deliver(intent)
        returnToApp()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        deliver(intent)
        returnToApp()
    }

    private fun deliver(intent: Intent?) {
        val auth = (application as SearchApp).container.auth as? AuthRepositoryImpl ?: return
        auth.handleRedirect(intent?.dataString)
    }

    private fun returnToApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
