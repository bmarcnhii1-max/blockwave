package acr.browser.lightning.browser.gecko

import java.net.URLEncoder

/**
 * Turns user input from the Gecko address bar into a loadable URL.
 *
 * Absolute URLs (any scheme: https, about, data, ...) are kept as entered.
 * Bare hosts get an `https://` prefix. Anything else is treated as a search
 * query and substituted into [searchTemplate] at its `%s` placeholder
 * (the configured search engine, not a hardcoded one).
 */
internal fun String.toGeckoUrl(searchTemplate: String): String {
    val trimmed = trim()
    if (trimmed.isEmpty()) return trimmed
    val lower = trimmed.lowercase()
    if (lower.startsWith("http://") || lower.startsWith("https://") ||
        trimmed.contains("://") || lower.startsWith("about:") || lower.startsWith("data:")
    ) {
        return trimmed
    }
    if (trimmed.contains(' ') || !trimmed.contains('.')) {
        return searchTemplate.replace("%s", URLEncoder.encode(trimmed, "UTF-8"))
    }
    return "https://$trimmed"
}
