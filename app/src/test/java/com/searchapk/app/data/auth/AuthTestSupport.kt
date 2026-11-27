package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider
import java.io.Closeable
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

internal val testJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

internal val testHttp = OkHttpClient()

/** The fake servers are plain http on localhost; tests that are not about endpoint trust accept every URL. */
internal val trustAnyEndpoint: (HttpUrl) -> Boolean = { true }

internal class InMemoryAuthStore(@Volatile var record: AuthRecord = AuthRecord()) : AuthStore {
    override fun load(): AuthRecord = record
    override fun save(record: AuthRecord) {
        this.record = record
    }
}

/** Browser double: records the opened URL and lets the test decide when the user comes back. */
internal class FakeBrowser(private val onOpen: (String) -> Unit = {}) : BrowserSession {
    val opened = CompletableDeferred<String>()
    private val returns = Channel<Unit>(Channel.CONFLATED)

    /** How often the app asked to be brought back in front of the browser. */
    @Volatile var broughtBack = 0

    /** The user is back in the app (tab closed, back pressed, app switched to). */
    fun comeBack() {
        returns.trySend(Unit)
    }

    override suspend fun open(url: String) {
        opened.complete(url)
        onOpen(url)
    }

    override suspend fun awaitReturn() = returns.receive()

    override suspend fun returnToApp() {
        broughtBack++
    }

    override fun close() = Unit
}

internal fun jsonResponse(code: Int, body: String): MockResponse =
    MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()

internal fun tokenJson(access: String, refresh: String?, expiresIn: Long? = 3600): String = buildString {
    append("""{"access_token":"$access","token_type":"Bearer","scope":"mcp:tools"""")
    if (refresh != null) append(""","refresh_token":"$refresh"""")
    if (expiresIn != null) append(""","expires_in":$expiresIn""")
    append("}")
}

/** A JWT-shaped token whose payload is [payloadJson]; the signature is not meaningful. */
internal fun jwt(payloadJson: String): String {
    val enc = Base64.getUrlEncoder().withoutPadding()
    return listOf("""{"alg":"RS256","kid":"prod-1"}""", payloadJson, "sig")
        .joinToString(".") { enc.encodeToString(it.encodeToByteArray()) }
}

internal fun RecordedRequest.form(): Map<String, String> =
    body?.utf8().orEmpty().split('&').filter { it.isNotEmpty() }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

/** A provider's servers on one [MockWebServer] that records every request. */
internal abstract class FakeServer : Closeable {
    val server = MockWebServer()
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return route(request)
            }
        }
        server.start()
    }

    val issuer: String get() = server.url("/").toString().trimEnd('/')

    fun requestsTo(path: String) = requests.filter { it.url.encodedPath == path }

    protected abstract fun route(request: RecordedRequest): MockResponse

    override fun close() = server.close()
}

/**
 * Exa's authorization server and API as seen by the app. Metadata deliberately points at paths
 * that differ from the built-in defaults, so tests prove the metadata is what gets used.
 */
internal class FakeExa : FakeServer() {
    private val registrations = AtomicInteger()

    @Volatile var rejectedClients: Set<String> = emptySet()
    @Volatile var tokenDelayMs = 0L
    @Volatile var token: (RecordedRequest) -> MockResponse = { jsonResponse(200, tokenJson("access-1", "refresh-1")) }
    @Volatile var apiKeyStatus = 200

    override fun route(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
        "/.well-known/oauth-authorization-server" -> jsonResponse(
            200,
            """
            {"issuer":"$issuer","authorization_endpoint":"$issuer/oauth/authorize",
             "token_endpoint":"$issuer/oauth/token","registration_endpoint":"$issuer/oauth/register",
             "revocation_endpoint":"$issuer/oauth/revoke","code_challenge_methods_supported":["S256"],
             "token_endpoint_auth_methods_supported":["none"],"scopes_supported":["mcp:tools"]}
            """.trimIndent(),
        )
        "/oauth/register" -> jsonResponse(
            201,
            """{"client_id":"mcp_test_${registrations.incrementAndGet()}","token_endpoint_auth_method":"none"}""",
        )
        "/oauth/authorize" ->
            if (request.url.queryParameter("client_id") in rejectedClients) {
                MockResponse.Builder().code(200).body("<h1>Invalid authorization request</h1>").build()
            } else {
                MockResponse.Builder().code(307).setHeader("Location", "/?callbackUrl=x").build()
            }
        "/oauth/token" -> {
            if (tokenDelayMs > 0) Thread.sleep(tokenDelayMs)
            token(request)
        }
        "/oauth/revoke" -> MockResponse.Builder().code(200).build()
        "/websets/v0/teams/me" -> jsonResponse(apiKeyStatus, """{"object":"team","id":"t","name":"Team"}""")
        else -> MockResponse.Builder().code(404).build()
    }
}

/**
 * Parallel's OAuth provider (platform.parallel.ai) and API (api.parallel.ai), with the shapes
 * observed live: metadata without a revocation endpoint, registration that demands a non-empty
 * `redirect_uris` and refuses the path-form redirect URI, a device authorization endpoint that
 * takes only form bodies, device token answers per RFC 8628, no refresh grant, and
 * `401 {"code":16,…}` for a bad key on any API path.
 */
internal class FakeParallel : FakeServer() {
    private val registrations = AtomicInteger()
    private val deviceCodes = AtomicInteger()

    /** device_code -> client_id of every device authorization the server knows. */
    val devices = ConcurrentHashMap<String, String>()

    /** Answers every device token request for a known code and its own client. */
    @Volatile var deviceToken: (RecordedRequest) -> MockResponse = { pendingAnswer() }

    /** Clients the device authorization endpoint refuses as unknown. */
    @Volatile var rejectedClients: Set<String> = emptySet()
    @Volatile var deviceExpiresIn = 600
    @Volatile var validKeys: Set<String> = setOf("parallel-key-0123456789")

    /** When set, the API answers every authenticated request with it. */
    @Volatile var apiAnswer: MockResponse? = null

    override fun route(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        if (path.startsWith("/v1/")) return api(request)
        return when (path) {
            "/.well-known/oauth-authorization-server" -> jsonResponse(
                // Like Parallel's: the document at the root describes another server, which the app must not use.
                200,
                """
                {"issuer":"$issuer","authorization_endpoint":"$issuer/getServiceKeys/authorize",
                 "token_endpoint":"$issuer/getServiceKeys/token","registration_endpoint":"$issuer/getServiceKeys/register",
                 "device_authorization_endpoint":"$issuer/getServiceKeys/device/code",
                 "token_endpoint_auth_methods_supported":["none","private_key_jwt"],"response_types_supported":["code"],
                 "grant_types_supported":["authorization_code","urn:ietf:params:oauth:grant-type:device_code"],
                 "scopes_supported":["keys:read","*"],"code_challenge_methods_supported":["S256"],
                 "client_id_metadata_document_supported":true}
                """.trimIndent(),
            )
            "/getKeys/register" -> register(request)
            "/getKeys/device/code" -> deviceCode(request)
            "/getKeys/token" -> {
                val form = request.form()
                val owner = devices[form["device_code"]]
                when {
                    form["grant_type"] != DEVICE_CODE_GRANT -> oauthError("unsupported_grant_type", "Unsupported grant_type")
                    owner == null -> oauthError("invalid_grant", "Device code not found")
                    owner != form["client_id"] -> oauthError("invalid_request", "client_id mismatch")
                    else -> deviceToken(request)
                }
            }
            else -> MockResponse.Builder().code(404).build()
        }
    }

    private fun register(request: RecordedRequest): MockResponse {
        val body = testJson.parseToJsonElement(request.body?.utf8().orEmpty()) as JsonObject
        val redirectUris = body["redirect_uris"] as? JsonArray
            ?: return oauthError("invalid_client_metadata", "redirect_uris is required for authorization_code flows")
        if (redirectUris.isEmpty()) return oauthError("invalid_client_metadata", "redirect_uris must be a non-empty array of strings")
        if (redirectUris.any { it.toString() == "\"com.searchapk.app:/oauth2redirect\"" }) {
            return oauthError("invalid_redirect_uri", "Invalid redirect URI: com.searchapk.app:/oauth2redirect")
        }
        return jsonResponse(
            201,
            """
            {"client_id":"search-for-android-${registrations.incrementAndGet()}","redirect_uris":$redirectUris,
             "token_endpoint_auth_method":"none",
             "grant_types":["authorization_code","urn:ietf:params:oauth:grant-type:device_code"],"response_types":["code"]}
            """.trimIndent(),
        )
    }

    private fun deviceCode(request: RecordedRequest): MockResponse {
        if (request.headers["Content-Type"]?.startsWith("application/x-www-form-urlencoded") != true) {
            return oauthError("invalid_request", "Content-Type must be application/x-www-form-urlencoded")
        }
        val clientId = request.form()["client_id"] ?: return oauthError("invalid_request", "client_id is required")
        if (clientId in rejectedClients) return oauthError("invalid_client", "Unknown client_id", status = 401)
        val code = "dc-${deviceCodes.incrementAndGet()}"
        devices[code] = clientId
        return jsonResponse(
            200,
            """
            {"device_code":"$code","user_code":"$USER_CODE","verification_uri":"$issuer/getKeys/device",
             "verification_uri_complete":"$issuer/getKeys/device?user_code=$USER_CODE",
             "expires_in":$deviceExpiresIn,"interval":2}
            """.trimIndent(),
        )
    }

    private fun api(request: RecordedRequest): MockResponse {
        val key = request.headers["x-api-key"]
            ?: return jsonResponse(401, """{"code":16,"message":"No API key provided (C.0)"}""")
        if (key !in validKeys) return jsonResponse(401, """{"code":16,"message":"Invalid API key (C.1)"}""")
        apiAnswer?.let { return it }
        return when (request.url.encodedPath) {
            "/v1/monitors/stats" -> jsonResponse(200, """{"total":0,"processor_counts":{}}""")
            else -> jsonResponse(404, """{"type":"error","error":{"ref_id":"r","message":"Not Found"}}""")
        }
    }

    companion object {
        const val USER_CODE = "WDJB-MJHT"
    }
}

internal fun oauthError(error: String, description: String, status: Int = 400): MockResponse =
    jsonResponse(status, """{"error":"$error","error_description":"$description"}""")

/** Parallel's answer while the user has not approved yet. */
internal fun pendingAnswer(): MockResponse =
    oauthError("authorization_pending", "The user has not yet completed authorization")

/** Parallel's token response: the access token is the user's API key. */
internal fun approvedAnswer(key: String = "parallel-key-1"): MockResponse =
    jsonResponse(200, """{"access_token":"$key","token_type":"Bearer","scope":"key:read"}""")

/** Answers each request with the next of [answers], then keeps repeating the last one. */
internal fun inTurn(vararg answers: () -> MockResponse): (RecordedRequest) -> MockResponse {
    val queue = ConcurrentLinkedQueue(answers.toList())
    return { (if (queue.size > 1) queue.poll() else queue.peek())!!() }
}

/**
 * Brave Search's API (api.search.brave.com) with the shapes observed live: an invalid key gets
 * `422 SUBSCRIPTION_TOKEN_INVALID` on any path.
 */
internal class FakeBrave : FakeServer() {
    @Volatile var validKeys: Set<String> = setOf("BSA-brave-key-0123456789")

    /** When set, the API answers every request with a valid key with it. */
    @Volatile var apiAnswer: MockResponse? = null

    override fun route(request: RecordedRequest): MockResponse {
        val key = request.headers["X-Subscription-Token"] ?: return braveError(422, "VALIDATION", "Unable to validate request parameter(s)")
        if (key !in validKeys) return braveError(422, "SUBSCRIPTION_TOKEN_INVALID", "The provided subscription token is invalid.")
        apiAnswer?.let { return it }
        return when (request.url.encodedPath) {
            "/res/v1/web/search" -> jsonResponse(200, """{"type":"search","query":{"original":"brave"},"web":{"type":"search","results":[]}}""")
            else -> MockResponse.Builder().code(404).build()
        }
    }
}

/** A Brave `ErrorResponse` body. */
internal fun braveError(status: Int, code: String, detail: String): MockResponse = jsonResponse(
    status,
    """{"error":{"code":"$code","detail":"$detail","meta":{"component":"authentication"},"status":$status},"type":"ErrorResponse"}""",
)

/** Each provider's OAuth configuration pointed at its fake. */
internal fun testOAuthConfigs(exa: FakeExa, parallel: FakeParallel): Map<Provider, OAuthConfig> = mapOf(
    Provider.EXA to OAuthConfig.EXA.copy(issuer = exa.issuer),
    Provider.PARALLEL to OAuthConfig.PARALLEL.copy(issuer = parallel.issuer),
)

/** Each provider's API base URL pointed at its fake. */
internal fun testApiBaseUrls(exa: FakeExa, parallel: FakeParallel, brave: FakeBrave): Map<Provider, String> = mapOf(
    Provider.EXA to exa.issuer,
    Provider.PARALLEL to parallel.issuer,
    Provider.BRAVE to brave.issuer,
)
