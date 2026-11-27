package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OAuthClientTest {

    private val exa = FakeExa()
    private val parallel = FakeParallel()
    private val exaConfig = OAuthConfig.EXA.copy(issuer = exa.issuer)
    private val parallelConfig = OAuthConfig.PARALLEL.copy(issuer = parallel.issuer)
    private val exaFlow = OAuthConfig.EXA.flow as OAuthFlow.AuthorizationCode
    private val client = OAuthClient(testHttp, testJson, trustAnyEndpoint)

    @After
    fun tearDown() {
        exa.close()
        parallel.close()
    }

    @Test
    fun pkceChallengeMatchesRfc7636Vector() {
        // RFC 7636 Appendix B.
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challengeFor("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
        val a = Pkce.generate()
        val b = Pkce.generate()
        assertEquals(43, a.verifier.length) // 32 random bytes, base64url without padding
        assertTrue(a.verifier.matches(Regex("[A-Za-z0-9_-]+")))
        assertEquals(Pkce.challengeFor(a.verifier), a.challenge)
        assertNotEquals(a.verifier, b.verifier)
    }

    @Test
    fun accountSignInIsConfiguredForExactlyTheProvidersThatOfferIt() {
        assertEquals(Provider.entries.filter { it.supportsAccountSignIn }.toSet(), OAuthConfig.DEFAULTS.keys)
        OAuthConfig.DEFAULTS.forEach { (provider, config) -> assertEquals(provider, config.provider) }
    }

    @Test
    fun metadataEndpointsWinOverDefaults() = runTest {
        val metadata = client.metadata(exaConfig)
        assertEquals("${exa.issuer}/oauth/authorize", metadata.authorizationEndpoint)
        assertEquals("${exa.issuer}/oauth/token", metadata.tokenEndpoint)
        assertEquals("${exa.issuer}/oauth/register", metadata.registrationEndpoint)
        assertEquals("${exa.issuer}/oauth/revoke", metadata.revocationEndpoint)
        assertNull(metadata.deviceAuthorizationEndpoint)
    }

    @Test
    fun missingMetadataFallsBackToExaPaths() = runTest {
        val metadata = client.metadata(exaConfig.copy(issuer = "${exa.issuer}/elsewhere"))
        assertEquals("${exa.issuer}/elsewhere/oauth/authorize", metadata.authorizationEndpoint)
        assertEquals("${exa.issuer}/elsewhere/api/oauth/token", metadata.tokenEndpoint)
        assertEquals("${exa.issuer}/elsewhere/api/oauth/register", metadata.registrationEndpoint)
        assertEquals("${exa.issuer}/elsewhere/api/oauth/revoke", metadata.revocationEndpoint)
        assertNull(metadata.deviceAuthorizationEndpoint)
    }

    @Test
    fun parallelIgnoresTheMetadataDocumentAndUsesItsOwnPaths() = runTest {
        // FakeParallel's document names /getServiceKeys/ endpoints, like Parallel's.
        val metadata = client.metadata(parallelConfig)
        assertEquals("${parallel.issuer}/getKeys/device/code", metadata.deviceAuthorizationEndpoint)
        assertNull(metadata.authorizationEndpoint)
        assertEquals("${parallel.issuer}/getKeys/token", metadata.tokenEndpoint)
        assertEquals("${parallel.issuer}/getKeys/register", metadata.registrationEndpoint)
        assertNull(metadata.revocationEndpoint)
        assertTrue(parallel.requests.isEmpty())

        // A provider with discovery on takes the same document's endpoints.
        val discovered = client.metadata(exaConfig.copy(issuer = parallel.issuer))
        assertEquals("${parallel.issuer}/getServiceKeys/token", discovered.tokenEndpoint)
        assertEquals("${parallel.issuer}/getServiceKeys/register", discovered.registrationEndpoint)
        assertEquals(listOf("/.well-known/oauth-authorization-server"), parallel.requests.map { it.url.encodedPath })
    }

    /** Serves [metadata] as the authorization server metadata document. */
    private class MetadataServer(@Volatile var metadata: String = "{}") : FakeServer() {
        override fun route(request: mockwebserver3.RecordedRequest) = jsonResponse(200, metadata)
    }

    private fun metadataNaming(base: String) =
        """{"authorization_endpoint":"$base/authorize","token_endpoint":"$base/token",
           "registration_endpoint":"$base/register","revocation_endpoint":"$base/revoke"}"""

    @Test
    fun metadataEndpointsThatAreNotHttpsAreNotUsed() = runTest {
        MetadataServer(metadataNaming("http://attacker.invalid")).use { server ->
            val strict = OAuthClient(testHttp, testJson) { it.isHttps }
            val metadata = strict.metadata(exaConfig.copy(issuer = server.issuer))
            assertEquals("${server.issuer}/oauth/authorize", metadata.authorizationEndpoint)
            assertEquals("${server.issuer}/api/oauth/token", metadata.tokenEndpoint)
            assertEquals("${server.issuer}/api/oauth/register", metadata.registrationEndpoint)
            assertEquals("${server.issuer}/api/oauth/revoke", metadata.revocationEndpoint)

            server.metadata = """{"token_endpoint":"javascript:alert(1)","revocation_endpoint":"not a url"}"""
            val odd = strict.metadata(exaConfig.copy(issuer = server.issuer))
            assertEquals("${server.issuer}/api/oauth/token", odd.tokenEndpoint)
            assertEquals("${server.issuer}/api/oauth/revoke", odd.revocationEndpoint)
        }
    }

    @Test
    fun httpsMetadataEndpointsAreUsed() = runTest {
        MetadataServer(metadataNaming("https://auth.example")).use { server ->
            val metadata = OAuthClient(testHttp, testJson) { it.isHttps }.metadata(exaConfig.copy(issuer = server.issuer))
            assertEquals("https://auth.example/authorize", metadata.authorizationEndpoint)
            assertEquals("https://auth.example/token", metadata.tokenEndpoint)
            assertEquals("https://auth.example/register", metadata.registrationEndpoint)
            assertEquals("https://auth.example/revoke", metadata.revocationEndpoint)
        }
    }

    @Test
    fun plainHttpEndpointsOnTheServersOwnOriginAreUsedOnlyWhenTrusted() = runTest {
        MetadataServer().use { server ->
            server.metadata = metadataNaming(server.issuer)
            val origin = server.server.url("/")
            val fixtureRule = OAuthClient(testHttp, testJson) {
                it.isHttps || (it.scheme == origin.scheme && it.host == origin.host && it.port == origin.port)
            }
            assertEquals("${server.issuer}/token", fixtureRule.metadata(exaConfig.copy(issuer = server.issuer)).tokenEndpoint)

            val strict = OAuthClient(testHttp, testJson) { it.isHttps }
            assertEquals("${server.issuer}/api/oauth/token", strict.metadata(exaConfig.copy(issuer = server.issuer)).tokenEndpoint)
        }
    }

    @Test
    fun authorizeUrlCarriesEveryRequiredParameter() = runTest {
        val url = client.authorizeUrl(exaConfig, exaFlow, client.metadata(exaConfig), "mcp_abc", "challenge-123", "state-xyz")
        assertEquals("${exa.issuer}/oauth/authorize".toHttpUrl().encodedPath, url.encodedPath)
        val expected = mapOf(
            "response_type" to "code",
            "client_id" to "mcp_abc",
            "redirect_uri" to "com.searchapk.app:/oauth2redirect",
            "scope" to "mcp:tools",
            "state" to "state-xyz",
            "code_challenge" to "challenge-123",
            "code_challenge_method" to "S256",
            "resource" to "https://mcp.exa.ai/mcp",
        )
        expected.forEach { (name, value) -> assertEquals(name, value, url.queryParameter(name)) }
        assertEquals(expected.keys, url.queryParameterNames)
    }

    @Test
    fun registrationSendsNativePublicClientBody() = runTest {
        val clientId = client.register(exaConfig, "${exa.issuer}/oauth/register")

        assertEquals("mcp_test_1", clientId)
        val request = exa.requestsTo("/oauth/register").single()
        assertEquals("POST", request.method)
        assertTrue(request.headers["Content-Type"]!!.startsWith("application/json"))
        val body = testJson.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals(
            buildJsonObject {
                put("client_name", JsonPrimitive("Search for Android"))
                put("redirect_uris", JsonArray(listOf(JsonPrimitive("com.searchapk.app:/oauth2redirect"))))
                put("grant_types", JsonArray(listOf(JsonPrimitive("authorization_code"), JsonPrimitive("refresh_token"))))
                put("response_types", JsonArray(listOf(JsonPrimitive("code"))))
                put("token_endpoint_auth_method", JsonPrimitive("none"))
                put("scope", JsonPrimitive("mcp:tools"))
                put("application_type", JsonPrimitive("native"))
            },
            body,
        )
    }

    @Test
    fun parallelRegistrationAsksForTheDeviceGrantOnly() = runTest {
        val clientId = client.register(parallelConfig, "${parallel.issuer}/getKeys/register")

        assertEquals("search-for-android-1", clientId)
        val body = testJson.parseToJsonElement(parallel.requestsTo("/getKeys/register").single().body!!.utf8()).jsonObject
        // Parallel refuses a client without redirect URIs, so the loopback address stands in; nothing uses it.
        assertEquals(
            buildJsonObject {
                put("client_name", JsonPrimitive("Search for Android"))
                put("redirect_uris", JsonArray(listOf(JsonPrimitive("http://127.0.0.1"))))
                put("grant_types", JsonArray(listOf(JsonPrimitive("urn:ietf:params:oauth:grant-type:device_code"))))
                put("token_endpoint_auth_method", JsonPrimitive("none"))
                put("application_type", JsonPrimitive("native"))
            },
            body,
        )
    }

    @Test
    fun tokenExchangeSendsFormAndParsesResponse() = runTest {
        exa.token = { jsonResponse(200, tokenJson("at-9", "rt-9", expiresIn = 1800)) }

        val tokens = client.exchangeCode(
            exaConfig,
            "${exa.issuer}/oauth/token",
            "mcp_abc",
            "code-1",
            "verifier-1",
            "com.searchapk.app:/oauth2redirect",
        )

        assertEquals("at-9", tokens.accessToken)
        assertEquals("rt-9", tokens.refreshToken)
        assertEquals(1800L, tokens.expiresIn)
        val request = exa.requestsTo("/oauth/token").single()
        assertEquals("POST", request.method)
        assertTrue(request.headers["Content-Type"]!!.startsWith("application/x-www-form-urlencoded"))
        assertEquals(
            mapOf(
                "grant_type" to "authorization_code",
                "code" to "code-1",
                "redirect_uri" to "com.searchapk.app:/oauth2redirect",
                "client_id" to "mcp_abc",
                "code_verifier" to "verifier-1",
                "resource" to "https://mcp.exa.ai/mcp",
            ),
            request.form(),
        )
        assertNull(request.headers["Authorization"]) // public client: no secret, no basic auth
    }

    @Test
    fun deviceCodeRequestAndPollShapes() = runTest {
        val grant = client.requestDeviceCode(parallelConfig, "${parallel.issuer}/getKeys/device/code", "search-for-android-1")

        assertEquals(
            DeviceAuthorization(
                deviceCode = "dc-1",
                userCode = FakeParallel.USER_CODE,
                verificationUri = "${parallel.issuer}/getKeys/device",
                verificationUriComplete = "${parallel.issuer}/getKeys/device?user_code=${FakeParallel.USER_CODE}",
                expiresIn = 600,
                interval = 2,
            ),
            grant,
        )
        val request = parallel.requestsTo("/getKeys/device/code").single()
        assertEquals("POST", request.method)
        assertTrue(request.headers["Content-Type"]!!.startsWith("application/x-www-form-urlencoded"))
        assertEquals(mapOf("client_id" to "search-for-android-1", "scope" to "key:read"), request.form())

        // Not approved yet: the RFC 8628 answer reaches the caller as an OAuth error.
        try {
            client.pollDeviceToken(parallelConfig, "${parallel.issuer}/getKeys/token", "search-for-android-1", "dc-1")
            fail("expected OAuthProtocolException")
        } catch (e: OAuthProtocolException) {
            assertEquals("authorization_pending", e.error)
            assertEquals(400, e.status)
        }

        parallel.deviceToken = { approvedAnswer() }
        val tokens = client.pollDeviceToken(parallelConfig, "${parallel.issuer}/getKeys/token", "search-for-android-1", "dc-1")

        assertEquals("parallel-key-1", tokens.accessToken)
        assertNull(tokens.refreshToken)
        assertNull(tokens.expiresIn)
        parallel.requestsTo("/getKeys/token").forEach {
            assertEquals(
                mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code" to "dc-1",
                    "client_id" to "search-for-android-1",
                ),
                it.form(),
            )
        }
    }

    @Test
    fun aDeviceAuthorizationWithoutIntervalWaitsFiveSecondsAndOneWithoutCodeIsRefused() = runTest {
        val server = object : FakeServer() {
            @Volatile var answer = """{"device_code":"d","user_code":"U","verification_uri":"https://x/device","expires_in":"900"}"""

            override fun route(request: mockwebserver3.RecordedRequest) = jsonResponse(200, answer)
        }
        server.use {
            val endpoint = "${server.issuer}/device"
            assertEquals(
                DeviceAuthorization("d", "U", "https://x/device", null, expiresIn = 900, interval = 5),
                client.requestDeviceCode(parallelConfig, endpoint, "c"),
            )

            server.answer = """{"user_code":"U","verification_uri":"https://x/device","expires_in":900}"""
            try {
                client.requestDeviceCode(parallelConfig, endpoint, "c")
                fail("expected SearchException")
            } catch (e: SearchException) {
                assertEquals(SearchException.Kind.SERVER, e.kind)
                assertEquals("Parallel's sign-in service sent an unexpected response. Try again.", e.message)
            }
        }
    }

    @Test
    fun aVerificationPageThatIsNotHttpsIsRefusedOrDropped() = runTest {
        val server = object : FakeServer() {
            @Volatile var answer = ""

            override fun route(request: mockwebserver3.RecordedRequest) = jsonResponse(200, answer)
        }
        server.use {
            val strict = OAuthClient(testHttp, testJson) { it.isHttps }
            val endpoint = "${server.issuer}/device"
            fun answer(uri: String, complete: String) =
                """{"device_code":"d","user_code":"U","verification_uri":"$uri","verification_uri_complete":"$complete","expires_in":900}"""
            val hostile = listOf("javascript:alert(1)", "intent://x#Intent;scheme=market;end", "file:///sdcard/x", "http://example.com/device")

            hostile.forEach { uri ->
                server.answer = answer(uri, "https://x/device?user_code=U")
                try {
                    strict.requestDeviceCode(parallelConfig, endpoint, "c")
                    fail("expected SearchException for $uri")
                } catch (e: SearchException) {
                    assertEquals(SearchException.Kind.SERVER, e.kind)
                }

                server.answer = answer("https://x/device", uri)
                val device = strict.requestDeviceCode(parallelConfig, endpoint, "c")
                assertEquals("https://x/device", device.verificationUri)
                assertNull(uri, device.verificationUriComplete)
            }

            server.answer = answer("https://x/device", "https://x/device?user_code=U")
            assertEquals("https://x/device?user_code=U", strict.requestDeviceCode(parallelConfig, endpoint, "c").verificationUriComplete)
        }
    }

    @Test
    fun tokenErrorsAreClassified() = runTest {
        exa.token = { jsonResponse(400, """{"error":"invalid_grant","error_description":"Invalid refresh token"}""") }
        try {
            client.refresh(exaConfig, "${exa.issuer}/oauth/token", "mcp_abc", "rt")
            fail("expected OAuthProtocolException")
        } catch (e: OAuthProtocolException) {
            assertEquals("invalid_grant", e.error)
            assertEquals("Invalid refresh token", e.description)
        }

        exa.token = { jsonResponse(503, """{"error":"unavailable"}""") }
        try {
            client.refresh(exaConfig, "${exa.issuer}/oauth/token", "mcp_abc", "rt")
            fail("expected SearchException")
        } catch (e: SearchException) {
            assertEquals(SearchException.Kind.SERVER, e.kind)
            assertEquals("Exa's sign-in service is having trouble. Try again in a moment.", e.message)
        }

        parallel.devices["dc-9"] = "c"
        parallel.deviceToken = { jsonResponse(502, "") }
        try {
            client.pollDeviceToken(parallelConfig, "${parallel.issuer}/getKeys/token", "c", "dc-9")
            fail("expected SearchException")
        } catch (e: SearchException) {
            assertEquals("Parallel's sign-in service is having trouble. Try again in a moment.", e.message)
        }
    }

    @Test
    fun authorizePreflightTellsKnownFromUnknownClients() = runTest {
        val metadata = client.metadata(exaConfig)
        exa.rejectedClients = setOf("mcp_gone")
        assertTrue(client.acceptsAuthorization(exaConfig, client.authorizeUrl(exaConfig, exaFlow, metadata, "mcp_ok", "c", "s")))
        assertFalse(client.acceptsAuthorization(exaConfig, client.authorizeUrl(exaConfig, exaFlow, metadata, "mcp_gone", "c", "s")))
    }

    @Test
    fun profileComesFromJwtClaimsAndToleratesOpaqueTokens() {
        val fromJwt = TokenClaims.profile(
            testJson,
            TokenResponse(
                accessToken = jwt("""{"sub":"u1","name":"Ada Lovelace","email":"ada@example.com","picture":"https://img.example/ada.png"}"""),
                refreshToken = null,
                expiresIn = null,
                raw = JsonObject(emptyMap()),
            ),
        )
        assertEquals(Profile("Ada Lovelace", "ada@example.com", "https://img.example/ada.png"), fromJwt)

        val opaque = TokenClaims.profile(
            testJson,
            TokenResponse("opaque-token-value", null, null, testJson.parseToJsonElement(tokenJson("opaque", null)).jsonObject),
        )
        assertEquals(Profile(), opaque)
        assertNull(TokenClaims.jwtPayload(testJson, "a.b"))
        assertEquals("u1", TokenClaims.jwtPayload(testJson, jwt("""{"sub":"u1"}"""))!!["sub"]!!.jsonPrimitive.content)
    }
}
