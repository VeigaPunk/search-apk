package com.searchapk.app

import android.content.Context
import android.util.Log
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThreadEngine
import com.searchapk.app.core.ThreadRepository
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/** Manual DI: one instance per process, created in [SearchApp.onCreate]. */
class AppContainer(context: Context) {
    /**
     * Outlives every screen. A failure nothing caught is logged instead of ending the process.
     * Only the exception type and frames are logged: messages can quote tokens or keys.
     */
    val appScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            Log.e("Search", "Background task failed: ${e.javaClass.name}\n${e.stackTrace.take(12).joinToString("\n") { "  at $it" }}")
        },
    )

    /** Image requests may follow redirects to a CDN. Provider credentials must not. */
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .also { BuildHooks.configure(it) }
        .build()
    private val providerHttp = http.forProviderRequests()

    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    val settings: SettingsRepository = com.searchapk.app.data.settings.SettingsRepositoryImpl(context, appScope)
    val auth: AuthRepository = com.searchapk.app.data.auth.AuthRepositoryImpl(
        context,
        providerHttp,
        json,
        appScope,
        isTrustedEndpoint = BuildHooks::isTrustedEndpoint,
    )
    val backend: SearchBackend = com.searchapk.app.data.RoutingBackend(
        auth,
        exaApi = com.searchapk.app.data.exa.api.ApiExaBackend(providerHttp, json, auth),
        exaMcp = com.searchapk.app.data.exa.mcp.McpExaBackend(providerHttp, json, auth),
        parallel = com.searchapk.app.data.parallel.ParallelBackend(providerHttp, json, auth),
        brave = com.searchapk.app.data.brave.BraveBackend(providerHttp, json, auth),
    )
    val threads: ThreadRepository = com.searchapk.app.data.threads.ThreadRepositoryImpl(context, json, settings.settings, appScope)
    val engine: ThreadEngine = com.searchapk.app.data.threads.ThreadEngineImpl(threads, backend, appScope) {
        (auth.state.first { it != AuthState.Loading } as? AuthState.SignedIn)?.session?.provider
    }
}

internal fun OkHttpClient.forProviderRequests(): OkHttpClient =
    newBuilder().followRedirects(false).followSslRedirects(false).build()
