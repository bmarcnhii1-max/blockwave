package acr.browser.lightning.adblock.easylist

import acr.browser.lightning.adblock.AdBlocker
import acr.browser.lightning.concurrency.AppCoroutineScope
import acr.browser.lightning.concurrency.CoroutineDispatchers
import acr.browser.lightning.log.Logger
import acr.browser.lightning.preference.UserPreferencesDataStore
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An [AdBlocker] backed by EasyList-style network rules downloaded at runtime.
 * Parsing, matching and cosmetic filtering run in the Rust core
 * (crate rust/adblock-matcher) behind [NativeAdblockMatcher]; the Kotlin
 * fallback implementation was removed when the port landed.
 *
 * On startup it loads the enabled lists from the on-disk cache; if a list has never been
 * downloaded (or is older than [STALE_AFTER_MS]) it is fetched first. Failures keep the
 * last good cache, so a network outage never disables blocking entirely.
 */
@Singleton
class EasyListAdBlocker @Inject constructor(
    private val downloader: FilterListDownloader,
    private val userPreferencesDataStore: UserPreferencesDataStore,
    private val logger: Logger,
    private val appCoroutineScope: AppCoroutineScope,
    private val coroutineDispatchers: CoroutineDispatchers,
) : AdBlocker {

    /** Rust (JNI) matcher; null until the first successful load (or when disabled). */
    @Volatile
    private var nativeMatcher: NativeAdblockMatcher? = null

    /** Serializes concurrent refresh()/reload()/init loads into one in-flight rebuild. */
    private val loadMutex = Mutex()

    /**
     * Opened once the initial load (download + parse) has finished — successfully or not.
     * [isAd] waits on it briefly so the first page a user opens is not raced against the
     * download (which previously caused 0% blocking on ad-blocker test pages).
     */
    private val readyLatch = CountDownLatch(1)

    /** Completes with the same semantics as [readyLatch]; UI code can await it. */
    val ready = CompletableDeferred<Unit>()

    private val _ruleCount = MutableStateFlow(0)
    val ruleCount: StateFlow<Int> = _ruleCount

    private val _listStatuses = MutableStateFlow<Map<String, FilterListStatus>>(emptyMap())
    /** Per-list load status for settings UI (counts, update time, errors). */
    val listStatuses: StateFlow<Map<String, FilterListStatus>> = _listStatuses

    /** True once the initial load has finished. */
    val isReady: Boolean get() = readyLatch.count == 0L

    /**
     * Current rule snapshot for callers that cannot block (e.g. Gecko's navigation
     * callback on the main thread). Null until the engine is ready; callers must
     * treat null as "allow".
     */
    fun matcherSnapshot(): RuleMatcher? = if (isReady) nativeMatcher else null

    init {
        appCoroutineScope.launch(coroutineDispatchers.io) {
            try {
                loadEnabledLists(refreshStale = true)
            } catch (e: Exception) {
                logger.log(TAG, "Initial filter list load failed", e)
            } finally {
                readyLatch.countDown()
                ready.complete(Unit)
            }
        }
        // Long-running processes also refresh stale lists daily (launch-time
        // refresh alone never fires if the process stays alive for weeks).
        appCoroutineScope.launch(coroutineDispatchers.io) {
            while (true) {
                delay(STALE_AFTER_MS)
                try {
                    loadEnabledLists(refreshStale = true)
                } catch (e: Exception) {
                    logger.log(TAG, "Daily filter list refresh failed", e)
                }
            }
        }
    }

    /** Blocks briefly until the initial load finishes (max [READY_WAIT_MS]). */
    fun awaitReady() {
        readyLatch.await(READY_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    /** Re-downloads the enabled lists and rebuilds the matcher. Safe to call repeatedly. */
    fun refresh() {
        appCoroutineScope.launch(coroutineDispatchers.io) {
            loadEnabledLists(refreshStale = false, forceDownload = true)
        }
    }

    /** Rebuilds the matcher from the enabled lists after the user changed them in settings. */
    fun reload() {
        appCoroutineScope.launch(coroutineDispatchers.io) {
            loadEnabledLists(refreshStale = false)
        }
    }

    private suspend fun loadEnabledLists(refreshStale: Boolean, forceDownload: Boolean = false) =
        loadMutex.withLock {
        val enabledIds = userPreferencesDataStore.enabledFilterListIds()
        val useNative = try {
            userPreferencesDataStore.nativeAdblockEnabled.get()
        } catch (e: Exception) {
            logger.log(TAG, "Native engine preference read failed", e)
            false
        }
        var newNative: NativeAdblockMatcher? = null
        if (useNative) {
            newNative = try {
                NativeAdblockMatcher()
            } catch (t: Throwable) {
                logger.log(TAG, "Native adblock library unavailable; blocking disabled", t)
                null
            }
        }
        val statuses = LinkedHashMap<String, FilterListStatus>()
        var totalCosmetic = 0

        for (listId in enabledIds) {
            val list = FilterListRegistry.byId(listId)
                ?: userPreferencesDataStore.customFilterListById(listId)
                ?: continue
            val file = downloader.cacheFile(list.id)
            val needsDownload = forceDownload || !file.exists() ||
                (refreshStale && System.currentTimeMillis() - file.lastModified() > STALE_AFTER_MS)
            if (needsDownload) {
                downloader.download(list)
            }
            if (!file.exists()) {
                logger.log(TAG, "No cached file for list ${list.id}, skipping")
                statuses[list.id] = FilterListStatus(
                    listId = list.id,
                    errorMessage = "download failed",
                )
                continue
            }
            try {
                val texts = withContext(coroutineDispatchers.io) {
                    collectListTexts(list, file, refreshStale, forceDownload)
                }
                var networkTotal = 0
                var cosmeticTotal = 0
                var skippedTotal = 0
                var unsafeTotal = 0
                for ((origin, text) in texts) {
                    val native = newNative
                    if (native != null) {
                        try {
                            val counts = native.addRulesFromText(text, origin)
                            val cosm = native.addCosmeticsFromText(text)
                            networkTotal += counts[0]
                            skippedTotal += counts[2]
                            cosmeticTotal += cosm[1]
                            unsafeTotal += cosm[0]
                            totalCosmetic += cosm[1]
                        } catch (t: Throwable) {
                            logger.log(TAG, "Native matcher feed failed for list ${list.id}", t)
                            native.close()
                            newNative = null
                        }
                    }
                }
                logger.log(
                    TAG,
                    "List ${list.id}: $networkTotal network rules, " +
                        "$cosmeticTotal cosmetic selectors " +
                        "(skipped unsupported=$skippedTotal, unsafe cosmetic=$unsafeTotal)"
                )
                statuses[list.id] = if (newNative == null && useNative) {
                    FilterListStatus(
                        listId = list.id,
                        updatedAtMillis = file.lastModified(),
                        errorMessage = "native engine unavailable",
                    )
                } else {
                    FilterListStatus(
                        listId = list.id,
                        updatedAtMillis = file.lastModified(),
                        networkRules = networkTotal,
                        cosmeticSelectors = cosmeticTotal,
                        skippedUnsupported = skippedTotal,
                    )
                }
            } catch (e: Exception) {
                logger.log(TAG, "Failed to parse list ${list.id}", e)
                statuses[list.id] = FilterListStatus(
                    listId = list.id,
                    updatedAtMillis = file.lastModified(),
                    errorMessage = e.message ?: "parse failed",
                )
            }
        }

        // Bundled supplements (first-party creatives upstream lists miss). Always on:
        // small, surgical, versioned with the app — not a downloaded list.
        try {
            val supplementText = withContext(coroutineDispatchers.io) {
                downloader.readBundledSupplements()
            }
            if (supplementText == null) {
                logger.log(TAG, "No supplements asset, skipping")
            } else {
                var added = 0
                val native = newNative
                if (native != null) {
                    try {
                        added = native.addRulesFromText(supplementText, SUPPLEMENTS_ID)[0]
                        native.addCosmeticsFromText(supplementText)
                    } catch (t: Throwable) {
                        logger.log(TAG, "Native supplements feed failed", t)
                        native.close()
                        newNative = null
                    }
                }
                logger.log(TAG, "Supplements: $added network rules")
            }
        } catch (e: Exception) {
            logger.log(TAG, "Failed to load supplements asset", e)
        }

        // User-picked cosmetic rules (Page Tools -> Hide element).
        try {
            val userText = userPreferencesDataStore.customCosmetics.get()
            if (userText.isNotBlank()) {
                val native = newNative
                if (native != null) {
                    try {
                        native.addRulesFromText(userText, "user")
                        native.addCosmeticsFromText(userText)
                    } catch (t: Throwable) {
                        logger.log(TAG, "Native user-cosmetics feed failed", t)
                        native.close()
                        newNative = null
                    }
                }
            }
        } catch (e: Exception) {
            logger.log(TAG, "Failed to load user cosmetic rules", e)
        }

        // Atomic swap: readers always see one fully built matcher, never a half-cleared one.
        _listStatuses.value = statuses
        if (newNative != null) {
            nativeMatcher?.close()
            nativeMatcher = newNative
            logger.log(TAG, "Native (Rust) adblock engine active: ${newNative.ruleCount} rules")
        } else if (!useNative) {
            nativeMatcher?.close()
            nativeMatcher = null
        }
        _ruleCount.value = nativeMatcher?.ruleCount ?: 0
        logger.log(
            TAG,
            "EasyList engine ready: ${nativeMatcher?.ruleCount ?: 0} network rules, " +
                "$totalCosmetic cosmetic selectors from ${enabledIds.size} list(s)"
        )
        }

    /**
     * Reads the list file plus every %include path% it references (RU AdList and
     * similar lists are split into parts this way; without this the RU lists contribute a
     * dozen rules instead of thousands). Parts are downloaded relative to the list URL
     * and cached next to it. Depth is capped at one level with a visited set.
     */
    private suspend fun collectListTexts(
        list: FilterList,
        file: File,
        refreshStale: Boolean,
        forceDownload: Boolean,
    ): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val main = file.readText()
        out.add(list.id to main)
        val base = list.url.substringBeforeLast('/') + "/"
        val seen = LinkedHashSet<String>()
        for (line in main.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("%include ") || !trimmed.endsWith("%")) continue
            val reference = trimmed.removePrefix("%include ").removeSuffix("%").trim()
            if (reference.isEmpty() || reference.contains("..")) continue
            if (!seen.add(reference)) continue
            if (seen.size > MAX_INCLUDES) break
            // Three spellings exist in the wild: relative paths resolved against
            // the list URL, absolute https URLs (raw.githubusercontent.com only),
            // and the ruadlist: shorthand.
            val partUrl = when {
                reference.startsWith("https://") -> {
                    if (!reference.startsWith("https://raw.githubusercontent.com/")) continue
                    reference
                }
                reference.startsWith("ruadlist:") -> {
                    RUADLIST_RAW_BASE + reference.removePrefix("ruadlist:")
                }
                reference.contains(":") || reference.startsWith("/") -> continue
                else -> base + reference
            }
            val partFile = File(file.parentFile, "${list.id}__${reference.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
            val needsDownload = forceDownload || !partFile.exists() ||
                (refreshStale && System.currentTimeMillis() - file.lastModified() > STALE_AFTER_MS)
            if (needsDownload) {
                downloader.downloadUrl(partUrl, partFile, "${list.id}/$reference")
            }
            if (partFile.exists()) {
                out.add("${list.id}/$reference" to partFile.readText())
            }
        }
        return out
    }

    /**
     * CSS hiding ad elements on [pageUrl], or null if nothing applies / engine not ready.
     */
    fun cosmeticCssFor(pageUrl: String): String? {
        if (!isReady) return null
        val chunks = nativeMatcher?.cosmeticCssChunksFor(pageUrl) ?: return null
        return if (chunks.isEmpty()) null else chunks.joinToString("")
    }

    /**
     * Hiding selectors for [pageUrl] as CSS chunks (each under [maxChunkBytes]).
     * Empty if nothing applies / engine not ready. Chunking is required because
     * a single injected CSS blob with tens of thousands of selectors exceeds WebView's
     * evaluateJavascript size limits and is silently dropped.
     */
    fun cosmeticCssChunksFor(pageUrl: String, maxChunkBytes: Int = 128_000): List<String> {
        if (!isReady) return emptyList()
        return nativeMatcher?.cosmeticCssChunksFor(pageUrl, maxChunkBytes) ?: emptyList()
    }

    override fun isAd(uri: Uri): Boolean {
        awaitReady()
        return nativeMatcher?.isBlocked(uri.toString(), pageUrl = null, resourceType = null) ?: false
    }

    override fun isAd(uri: Uri, pageUri: Uri?, isMainFrame: Boolean): Boolean {
        awaitReady()
        return nativeMatcher?.isBlocked(uri.toString(), pageUri?.toString(), resourceTypeFor(uri, isMainFrame)) ?: false
    }

    /**
     * True if an EasyList exception rule covers this request. CompositeAdBlocker
     * uses this to veto hosts-file blocks (exceptions win over both engines).
     */
    fun isExcepted(uri: Uri, pageUri: Uri?, isMainFrame: Boolean): Boolean {
        awaitReady()
        return nativeMatcher?.isExcepted(uri.toString(), pageUri?.toString(), resourceTypeFor(uri, isMainFrame)) ?: false
    }

    private fun resourceTypeFor(uri: Uri, isMainFrame: Boolean): String? = when {
        isMainFrame -> "document"
        else -> inferType(uri.toString())
    }

    private fun inferType(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".css") -> "stylesheet"
            path.endsWith(".js") || path.endsWith(".mjs") -> "script"
            path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".svg") ||
                path.endsWith(".ico") || path.endsWith(".avif") -> "image"
            path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".ttf") ||
                path.endsWith(".otf") || path.endsWith(".eot") -> "font"
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mp3") ||
                path.endsWith(".ogg") || path.endsWith(".wav") -> "media"
            else -> null
        }
    }

    companion object {
        private const val TAG = "EasyListAdBlocker"
        private const val STALE_AFTER_MS = 24L * 60 * 60 * 1000
        private const val READY_WAIT_MS = 2_000L
        private const val MAX_INCLUDES = 32
        private const val RUADLIST_RAW_BASE =
            "https://raw.githubusercontent.com/easylist/ruadlist/master/"
        private const val SUPPLEMENTS_ASSET = "blockwave-supplements.txt"
        private const val SUPPLEMENTS_ID = "blockwave"
    }
}
