package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider

/** `client_name` this app registers under with every provider. */
internal const val CLIENT_NAME = "Search for Android"

/** RFC 8628 grant type of the device authorization grant. */
internal const val DEVICE_CODE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"

/** How the user grants this app access in the browser; every flow is a public client with dynamic registration. */
internal sealed interface OAuthFlow {
    /**
     * Authorization code + PKCE S256: the provider's page answers through [redirectUri], which
     * [OAuthRedirectActivity] receives. The authorization endpoint falls back to [authorizationPath].
     */
    data class AuthorizationCode(val redirectUri: String, val authorizationPath: String) : OAuthFlow

    /**
     * Device authorization grant (RFC 8628): the user approves a code on the provider's page while
     * the app polls the token endpoint; nothing comes back to the app. The device authorization
     * endpoint falls back to [deviceAuthorizationPath]. [registeredRedirectUri] is only sent in
     * the registration, for servers that refuse to register a client without one; no request of
     * this flow carries it.
     */
    data class DeviceCode(val deviceAuthorizationPath: String, val registeredRedirectUri: String) : OAuthFlow
}

/**
 * How the app uses one provider's OAuth authorization server. With [discovery], endpoints come from
 * `<issuer>/.well-known/oauth-authorization-server` first and the paths here are the fallback;
 * without it, the paths here are the endpoints.
 */
internal data class OAuthConfig(
    val provider: Provider,
    val issuer: String,
    /** Whether the issuer's metadata document describes the server these paths belong to. */
    val discovery: Boolean,
    val scope: String,
    /** RFC 8707 resource indicator for authorization, token and refresh requests; null when the server takes none. */
    val resource: String?,
    val flow: OAuthFlow,
    val tokenPath: String,
    val registrationPath: String,
    /** Null when the provider has no revocation endpoint; one named in the metadata still wins. */
    val revocationPath: String?,
    /** Whether the server issues refresh tokens; decides the grant types the app registers for. */
    val refreshes: Boolean,
) {
    companion object {
        /**
         * Exa: token bound to the Exa MCP server, refreshable and revocable. An unauthenticated GET
         * of its authorization URL tells a client it knows from one it does not
         * (see [OAuthClient.acceptsAuthorization]).
         */
        val EXA = OAuthConfig(
            provider = Provider.EXA,
            issuer = "https://auth.exa.ai",
            discovery = true,
            scope = "mcp:tools",
            resource = "https://mcp.exa.ai/mcp",
            flow = OAuthFlow.AuthorizationCode(
                redirectUri = "com.searchapk.app:/oauth2redirect",
                authorizationPath = "/oauth/authorize",
            ),
            tokenPath = "/api/oauth/token",
            registrationPath = "/api/oauth/register",
            revocationPath = "/api/oauth/revoke",
            refreshes = true,
        )

        /**
         * Parallel: the access token is the user's API key and never expires; there is no refresh
         * grant and no revocation. Its authorization endpoint only redirects to https URIs, so a
         * native app signs in with the device grant. Registration still demands a non-empty
         * `redirect_uris` (it grants every client the code flow too), so the app names the
         * RFC 8252 loopback address, which no remote site can receive.
         *
         * Discovery is off: the metadata document at the issuer root describes a different
         * authorization server (`/getServiceKeys/`, account-management scopes), which refuses the
         * `key:read` scope. The `/getKeys/` server that issues API keys publishes no document of its own.
         */
        val PARALLEL = OAuthConfig(
            provider = Provider.PARALLEL,
            issuer = "https://platform.parallel.ai",
            discovery = false,
            scope = "key:read",
            resource = null,
            flow = OAuthFlow.DeviceCode(
                deviceAuthorizationPath = "/getKeys/device/code",
                registeredRedirectUri = "http://127.0.0.1",
            ),
            tokenPath = "/getKeys/token",
            registrationPath = "/getKeys/register",
            revocationPath = null,
            refreshes = false,
        )

        /** Every provider with account sign-in; exactly those with [Provider.supportsAccountSignIn]. */
        val DEFAULTS: Map<Provider, OAuthConfig> = listOf(EXA, PARALLEL).associateBy { it.provider }
    }
}
