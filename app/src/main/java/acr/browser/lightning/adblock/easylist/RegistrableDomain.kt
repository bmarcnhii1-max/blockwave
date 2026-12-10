package acr.browser.lightning.adblock.easylist

/**
 * Registrable-domain (eTLD+1) approximation for allowlist normalization.
 *
 * The matcher itself lives in Rust (see NativeAdblockMatcher); this small
 * pure-Kotlin helper exists so allowlist bookkeeping and its JVM unit tests
 * do not need the native library. Keep the suffix tables in sync with
 * base_domain in rust/adblock-matcher/src/lib.rs.
 */
object RegistrableDomain {

    private val TWO_LEVEL_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "net.au", "org.au",
        "co.jp", "or.jp", "ne.jp", "com.br", "com.mx", "com.ar", "co.za", "co.nz",
        "co.in", "com.hk", "com.tw", "com.cn", "co.kr", "com.tr", "co.il", "co.id",
        "com.sg", "com.ph", "co.th", "com.vn", "com.ua", "com.pl", "com.eg",
        "co.ke", "com.ng", "com.pk", "com.bd", "co.tz", "co.ug", "com.my",
    )

    private val THREE_PART_SUFFIXES = setOf(
        "github.io", "gitlab.io", "pages.dev", "netlify.app", "vercel.app",
        "web.app", "firebaseapp.com", "appspot.com", "herokuapp.com",
        "azurewebsites.net", "windows.net",
    )

    fun baseDomain(host: String): String {
        val normalized = host.lowercase().trimEnd('.')
        val parts = normalized.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        if (parts.size == 4 && parts.all { part -> part.all { it.isDigit() } }) {
            return parts.joinToString(".")
        }
        val lastTwo = parts.takeLast(2).joinToString(".")
        return if (lastTwo in TWO_LEVEL_SUFFIXES || lastTwo in THREE_PART_SUFFIXES) {
            parts.takeLast(3).joinToString(".")
        } else {
            lastTwo
        }
    }
}
