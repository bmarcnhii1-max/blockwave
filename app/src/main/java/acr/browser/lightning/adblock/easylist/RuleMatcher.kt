package acr.browser.lightning.adblock.easylist

/**
 * matcher abstraction implemented by the native Rust-backed
 * [NativeAdblockMatcher] (crate `rust/adblock-matcher`).
 */
interface RuleMatcher {

    val ruleCount: Int

    fun isBlocked(requestUrl: String, pageUrl: String?, resourceType: String?): Boolean
}
