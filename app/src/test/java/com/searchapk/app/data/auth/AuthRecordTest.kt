package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider
import org.junit.Assert.assertEquals
import org.junit.Test

class AuthRecordTest {

    private val exaClient = RegisteredClient("mcp_test", "https://auth.exa.ai/oauth/register")
    private val parallelClient = RegisteredClient("search-for-android-7", "https://platform.parallel.ai/getKeys/register")

    private fun decode(stored: String): AuthRecord = testJson.decodeFromString(AuthRecordSerializer, stored)

    @Test
    fun anAccountRecordFromVersion040LoadsAsItsOnlySessionAndActive() {
        // Written by 0.4.0: the session at the top level, a sign-in waiting for its redirect.
        val stored = """
            {"tokens":{"provider":"EXA","accessToken":"access-0","refreshToken":"refresh-0","expiresAt":1800003600000,
            "clientId":"mcp_test","tokenEndpoint":"https://auth.exa.ai/oauth/token","revocationEndpoint":"https://auth.exa.ai/oauth/revoke",
            "lifetimeMs":3600000},"profile":{"displayName":"Ada Lovelace","email":"ada@example.com"},
            "clients":{"EXA":{"clientId":"mcp_test","registrationEndpoint":"https://auth.exa.ai/oauth/register"},
            "PARALLEL":{"clientId":"search-for-android-7","registrationEndpoint":"https://platform.parallel.ai/getKeys/register"}},
            "pending":{"provider":"EXA","redirectUri":"com.searchapk.app:/oauth2redirect","state":"state-1","codeVerifier":"verifier-1",
            "clientId":"mcp_test","tokenEndpoint":"https://auth.exa.ai/oauth/token","revocationEndpoint":"https://auth.exa.ai/oauth/revoke",
            "createdAt":1800000000000}}
        """.trimIndent()

        val record = decode(stored)

        val tokens = StoredTokens(
            provider = Provider.EXA,
            accessToken = "access-0",
            refreshToken = "refresh-0",
            expiresAt = 1_800_003_600_000,
            clientId = "mcp_test",
            tokenEndpoint = "https://auth.exa.ai/oauth/token",
            revocationEndpoint = "https://auth.exa.ai/oauth/revoke",
            lifetimeMs = 3_600_000,
        )
        assertEquals(
            AuthRecord(
                sessions = mapOf(Provider.EXA to StoredSession(tokens = tokens, profile = Profile("Ada Lovelace", "ada@example.com", null))),
                active = Provider.EXA,
                clients = mapOf(Provider.EXA to exaClient, Provider.PARALLEL to parallelClient),
                pending = PendingAuthorization(
                    provider = Provider.EXA,
                    redirectUri = "com.searchapk.app:/oauth2redirect",
                    state = "state-1",
                    codeVerifier = "verifier-1",
                    clientId = "mcp_test",
                    tokenEndpoint = "https://auth.exa.ai/oauth/token",
                    revocationEndpoint = "https://auth.exa.ai/oauth/revoke",
                    createdAt = 1_800_000_000_000,
                ),
            ),
            record,
        )
        assertEquals(Provider.EXA, record.activeProvider())
    }

    @Test
    fun anApiKeyRecordFromVersion040LoadsAsItsOnlySessionAndActive() {
        // Written by 0.4.0: a Brave key, and a Parallel device sign-in left waiting.
        val stored = """
            {"apiKey":{"provider":"BRAVE","key":"BSA-brave-key-0123456789"},
            "clients":{"PARALLEL":{"clientId":"search-for-android-7","registrationEndpoint":"https://platform.parallel.ai/getKeys/register"}},
            "device":{"provider":"PARALLEL","deviceCode":"dc-7","userCode":"WDJB-MJHT",
            "pageUrl":"https://platform.parallel.ai/getKeys/device?user_code=WDJB-MJHT","clientId":"search-for-android-7",
            "tokenEndpoint":"https://platform.parallel.ai/getKeys/token","intervalMs":2000,"expiresAt":1800000600000}}
        """.trimIndent()

        val record = decode(stored)

        assertEquals(
            AuthRecord(
                sessions = mapOf(Provider.BRAVE to StoredSession(apiKey = StoredApiKey(Provider.BRAVE, "BSA-brave-key-0123456789"))),
                active = Provider.BRAVE,
                clients = mapOf(Provider.PARALLEL to parallelClient),
                device = PendingDeviceAuthorization(
                    provider = Provider.PARALLEL,
                    deviceCode = "dc-7",
                    userCode = "WDJB-MJHT",
                    pageUrl = "https://platform.parallel.ai/getKeys/device?user_code=WDJB-MJHT",
                    clientId = "search-for-android-7",
                    tokenEndpoint = "https://platform.parallel.ai/getKeys/token",
                    revocationEndpoint = null,
                    intervalMs = 2_000,
                    expiresAt = 1_800_000_600_000,
                ),
            ),
            record,
        )
        assertEquals(Provider.BRAVE, record.activeProvider())
    }

    @Test
    fun aSignedOutRecordFromVersion040KeepsItsClients() {
        val stored = """{"clients":{"EXA":{"clientId":"mcp_test","registrationEndpoint":"https://auth.exa.ai/oauth/register"}}}"""

        assertEquals(AuthRecord(clients = mapOf(Provider.EXA to exaClient)), decode(stored))
    }

    @Test
    fun severalSessionsSurviveTheStoredJson() {
        val record = AuthRecord(
            sessions = mapOf(
                Provider.EXA to StoredSession(apiKey = StoredApiKey(Provider.EXA, "exa-key")),
                Provider.BRAVE to StoredSession(apiKey = StoredApiKey(Provider.BRAVE, "brave-key")),
            ),
            active = Provider.BRAVE,
            clients = mapOf(Provider.EXA to exaClient),
        )

        assertEquals(record, decode(testJson.encodeToString(AuthRecordSerializer, record)))
    }
}
