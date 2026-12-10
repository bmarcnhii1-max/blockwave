package acr.browser.lightning.adblock

import acr.browser.lightning.adblock.easylist.EasyListAdBlocker
import acr.browser.lightning.concurrency.AppCoroutineScope
import acr.browser.lightning.preference.UserPreferencesDataStore
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Combines the hosts-file blocker (bundled `hosts.txt`, domain-only, works offline on first
 * launch) with the EasyList engine (downloaded filter lists, path/type/domain aware).
 * A request is blocked if either engine blocks it.
 *
 * The master ad-block switch is observed live: toggling it in settings takes effect
 * immediately for existing tabs, without restarting the process.
 */
@Singleton
class CompositeAdBlocker @Inject constructor(
    private val hostsAdBlocker: BloomFilterAdBlocker,
    private val easyListAdBlocker: EasyListAdBlocker,
    userPreferencesDataStore: UserPreferencesDataStore,
    appCoroutineScope: AppCoroutineScope,
) : AdBlocker {

    private val _enabled = MutableStateFlow(true)

    /** Whether ad blocking is currently enabled (master switch). */
    val enabledFlow: StateFlow<Boolean> = _enabled

    fun isEnabled(): Boolean = _enabled.value

    /** Sets the initial value before the preference flow collector starts. */
    internal fun setEnabled(value: Boolean) {
        _enabled.value = value
    }

    init {
        appCoroutineScope.launch {
            userPreferencesDataStore.adBlockEnabled.values().collect { _enabled.value = it }
        }
    }

    override fun isAd(uri: Uri): Boolean {
        if (!_enabled.value) return false
        val blocked = hostsAdBlocker.isAd(uri) || easyListAdBlocker.isAd(uri)
        // EasyList exceptions veto both engines (e.g. player beacons that a
        // hosts-file domain entry would otherwise stall indefinitely).
        return blocked && !easyListAdBlocker.isExcepted(uri, null, false)
    }

    override fun isAd(uri: Uri, pageUri: Uri?, isMainFrame: Boolean): Boolean {
        if (!_enabled.value) return false
        val blocked = hostsAdBlocker.isAd(uri) || easyListAdBlocker.isAd(uri, pageUri, isMainFrame)
        return blocked && !easyListAdBlocker.isExcepted(uri, pageUri, isMainFrame)
    }

    /**
     * CSS hiding ad elements on [pageUrl] (cosmetic filtering), or null if nothing applies.
     */
    fun cosmeticCssFor(pageUrl: String): String? =
        if (_enabled.value) easyListAdBlocker.cosmeticCssFor(pageUrl) else null

    /**
     * Hiding CSS for [pageUrl] split into chunks small enough for evaluateJavascript.
     */
    fun cosmeticCssChunksFor(pageUrl: String): List<String> =
        if (_enabled.value) easyListAdBlocker.cosmeticCssChunksFor(pageUrl) else emptyList()

    /**
     * Completes once the EasyList engine has loaded its lists (see [EasyListAdBlocker]).
     */
    val easyListReady: kotlinx.coroutines.CompletableDeferred<Unit>
        get() = easyListAdBlocker.ready
}
