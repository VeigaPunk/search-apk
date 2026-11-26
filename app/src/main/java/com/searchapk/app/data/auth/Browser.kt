package com.searchapk.app.data.auth

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import com.searchapk.app.core.SearchException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

/** The browser side of one sign-in attempt. */
internal interface BrowserSession {
    /** Shows [url]. Throws [SearchException] when no browser can show it. */
    suspend fun open(url: String)

    /**
     * Returns the next time the user is back in the app after [open] (by any route, redirect or
     * not). A return that happened before the call counts.
     */
    suspend fun awaitReturn()

    /** Brings the app back in front of the browser if the user is still there. Best effort. */
    suspend fun returnToApp()

    /** Releases listeners; safe to call more than once. */
    fun close()
}

/**
 * Opens the sign-in page in a Custom Tab (or the default browser when no Custom Tabs provider is
 * installed) and notices each time the launching activity is resumed again, including after a
 * page reopened through [openInBrowser] while this session is open.
 */
internal class CustomTabsBrowserSession(private val activity: Activity) : BrowserSession {

    private val returns = Channel<Unit>(Channel.CONFLATED)

    /** Set while the launching activity is paused; touched on the main thread only. */
    private var away = false

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        // Matched by class: the activity may be recreated (rotation, theme change) while the tab is open.
        override fun onActivityPaused(a: Activity) {
            if (a.javaClass == activity.javaClass) away = true
        }

        override fun onActivityResumed(a: Activity) {
            if (away && a.javaClass == activity.javaClass) {
                away = false
                returns.trySend(Unit)
            }
        }

        override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(a: Activity) = Unit
        override fun onActivityStopped(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit
    }

    override suspend fun open(url: String) = withContext(Dispatchers.Main.immediate) {
        activity.application.registerActivityLifecycleCallbacks(callbacks)
        if (!openInBrowser(activity, url)) {
            close()
            throw SearchException(SearchException.Kind.UNKNOWN, "No browser is available to sign in.")
        }
    }

    override suspend fun awaitReturn() = returns.receive()

    override suspend fun returnToApp() = withContext(Dispatchers.Main.immediate) {
        if (!away) return@withContext
        // As OAuthRedirectActivity does: the activity is below the Custom Tab in its task, so
        // CLEAR_TOP closes the tab. Android may refuse a start from the background; then the
        // user comes back on their own.
        try {
            activity.startActivity(
                Intent(activity, activity.javaClass)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        } catch (_: RuntimeException) {
            // Best effort only.
        }
    }

    override fun close() {
        activity.application.unregisterActivityLifecycleCallbacks(callbacks)
    }
}

/**
 * Opens [url] in a Custom Tab from the user's preferred browser that supports them, else in any
 * browser through `ACTION_VIEW`. Returns false when nothing on the device can open it.
 */
internal fun openInBrowser(context: Context, url: String): Boolean {
    val uri = Uri.parse(url)
    val newTask = context !is Activity
    val provider = customTabsProvider(context)
    if (provider != null) {
        val tab = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM)
            .build()
        tab.intent.setPackage(provider)
        if (newTask) tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            tab.launchUrl(context, uri)
            return true
        } catch (_: ActivityNotFoundException) {
            // Provider vanished between the query and the launch; fall through to a plain browser.
        }
    }
    val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    if (newTask) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(view)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/** The default browser if it supports Custom Tabs, else the first installed browser that does. */
private fun customTabsProvider(context: Context): String? {
    val pm = context.packageManager
    val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://exa.ai")).addCategory(Intent.CATEGORY_BROWSABLE)
    val default = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val browsers = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }
    val candidates = (listOfNotNull(default) + browsers).distinct()
    return CustomTabsClient.getPackageName(context, candidates, true)
}
