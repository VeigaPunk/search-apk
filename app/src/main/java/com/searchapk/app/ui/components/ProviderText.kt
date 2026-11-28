package com.searchapk.app.ui.components

import com.searchapk.app.core.Provider
import java.net.URI

/** The label with its indefinite article, for "Use an Exa API key" / "Use a Parallel API key". */
internal val Provider.withArticle: String
    get() = (if (label.first().lowercaseChar() in "aeiou") "an " else "a ") + label

/** Host of [Provider.apiKeysUrl] for link copy, e.g. "dashboard.exa.ai". */
internal val Provider.apiKeysHost: String
    get() = URI(apiKeysUrl).host
