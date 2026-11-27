package com.searchapk.app.data.exa.mcp

import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchException.Kind
import java.io.IOException
import kotlinx.serialization.json.JsonObject

/** Turns HTTP statuses, JSON-RPC errors and `isError` tool results into user-presentable [SearchException]s. */
internal object McpErrors {
    const val SESSION_EXPIRED = "Your Exa session expired. Sign in again."
    const val OUT_OF_CREDITS = "Your Exa account is out of credits. Add credits at dashboard.exa.ai to keep searching."
    const val RATE_LIMITED = "Exa's rate limit was reached. Wait a moment, then try again."
    const val SERVER = "Exa is having trouble right now. Try again in a moment."
    const val NETWORK = "Couldn't reach Exa. Check your connection and try again."
    const val AGENT_TIMEOUT = "Exa Agent ran out of time on this question. Try again, or pick a faster mode."

    /** Key the server sets in `_meta` on a result that reports its free-tier rate limit. */
    private const val RATE_LIMITED_META = "ai.exa/rateLimited"
    private val STATUS_IN_TEXT = Regex("""\berror \((\d{3})\)""")
    private val ERROR_PREFIX = Regex("""^\S+ error(?: \(\w+\))?:\s*""")

    fun http(code: Int, detail: String?): SearchException = when {
        code == 401 -> SearchException(Kind.UNAUTHORIZED, SESSION_EXPIRED)
        code == 402 -> SearchException(Kind.OUT_OF_CREDITS, OUT_OF_CREDITS)
        code == 403 -> SearchException(Kind.UNAUTHORIZED, "Exa refused access for this account. Sign in again.")
        code == 429 -> SearchException(Kind.RATE_LIMITED, RATE_LIMITED)
        code >= 500 -> SearchException(Kind.SERVER, SERVER)
        else -> SearchException(Kind.UNKNOWN, rejected(detail) ?: "Exa couldn't handle the request (HTTP $code).")
    }

    fun network(cause: IOException) = SearchException(Kind.NETWORK, NETWORK, cause)

    fun rpc(code: Int?, message: String?): SearchException = when (code) {
        -32603 -> SearchException(Kind.SERVER, SERVER)
        else -> SearchException(Kind.UNKNOWN, rejected(message) ?: "Exa couldn't handle the request.")
    }

    fun unreadable(cause: Throwable? = null) =
        SearchException(Kind.SERVER, "Exa sent a reply the app couldn't read. Try again.", cause)

    fun endedEarly() = SearchException(Kind.NETWORK, "The connection to Exa ended before the reply arrived. Try again.")

    fun tool(name: String, result: ToolResult): SearchException {
        if (result.meta?.get(RATE_LIMITED_META)?.toString() == "true") return SearchException(Kind.RATE_LIMITED, RATE_LIMITED)
        val structured = result.structured
        if (structured != null && (structured["status"].asString == "failed" || structured["error"] != null)) {
            return agentFailed(structured["error"].asObject)
        }
        val text = result.text.trim()
        val apiMessage = text.lineSequence().firstOrNull()?.replace(ERROR_PREFIX, "")?.trim()
        STATUS_IN_TEXT.find(text)?.groupValues?.get(1)?.toInt()?.let { return http(it, apiMessage) }
        if (text.contains("rate limit", ignoreCase = true)) return SearchException(Kind.RATE_LIMITED, RATE_LIMITED)
        val what = if (name == AGENT_RUN) "Exa Agent couldn't finish this answer" else "Exa couldn't complete the search"
        return SearchException(Kind.UNKNOWN, apiMessage?.let(::clip)?.let { "$what: ${it.trimEnd('.')}." } ?: "$what.")
    }

    /** A failed Agent run, from the `error` object of the Agent API run. */
    fun agentFailed(error: JsonObject?): SearchException {
        val message = error?.get("message").asString?.let(::clip)
        return when (error?.get("code").asString) {
            "CONCURRENCY_LIMIT_REACHED" -> SearchException(
                Kind.RATE_LIMITED,
                "Too many Exa Agent runs are active on your account. Wait for one to finish, then try again.",
            )
            "TIMEOUT" -> SearchException(Kind.SERVER, AGENT_TIMEOUT)
            else -> SearchException(
                Kind.SERVER,
                message?.let { "Exa Agent couldn't finish this answer: ${it.trimEnd('.')}." } ?: "Exa Agent couldn't finish this answer.",
            )
        }
    }

    private fun rejected(detail: String?): String? =
        detail?.lineSequence()?.firstOrNull { it.isNotBlank() }?.let(::clip)?.let { "Exa couldn't handle the request: ${it.trimEnd('.')}." }

    private fun clip(text: String): String = text.trim().let { if (it.length <= 200) it else it.take(199).trimEnd() + "…" }
}
