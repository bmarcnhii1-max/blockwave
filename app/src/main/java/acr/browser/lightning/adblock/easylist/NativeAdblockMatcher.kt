package acr.browser.lightning.adblock.easylist

import java.io.Closeable
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

/**
 * JNI-backed matcher: the Rust port of the EasyList engine (crate
 * `rust/adblock-matcher`: parser + matcher + cosmetics). This is the
 * only production matcher implementation; see EasyListAdBlocker.
 *
 * Native library: `libadblock_matcher.so`, built from the crate with
 * `cargo build --release --features jni --target <abi>-linux-android`
 * (with -C link-arg=-Wl,-z,max-page-size=16384 for 16 KB page devices) and
 * packaged from app/src/main/jniLibs.
 *
 * Threading: queries (isBlocked, ruleCount, cosmetic chunks) run under a
 * read lock so they can proceed in parallel from WebView worker threads;
 * close() takes the write lock, so the native handle can never be destroyed
 * while a call is in flight.
 */
class NativeAdblockMatcher : Closeable, RuleMatcher {

    private val rwLock = ReentrantReadWriteLock()

    private var handle: Long = nativeCreate()

    /**
     * Parses [text] natively and appends its network rules.
     * @return int array: [rulesAdded, skippedCosmetic, skippedUnsupported]
     */
    fun addRulesFromText(text: String, listId: String): IntArray =
        rwLock.readLock().withLock {
            check(handle != 0L) { "NativeAdblockMatcher is closed" }
            nativeAddRulesFromText(handle, text, listId)
        }

    /**
     * Parses cosmetic rules from [text] and merges them in.
     * @return int array: [skippedUnsafe, totalSelectorsParsed]
     */
    fun addCosmeticsFromText(text: String): IntArray =
        rwLock.readLock().withLock {
            check(handle != 0L) { "NativeAdblockMatcher is closed" }
            nativeAddCosmeticsFromText(handle, text)
        }

    fun clear() {
        rwLock.writeLock().withLock {
            if (handle != 0L) nativeClear(handle)
        }
    }

    override val ruleCount: Int
        get() = rwLock.readLock().withLock {
            if (handle != 0L) nativeRuleCount(handle) else 0
        }

    override fun isBlocked(requestUrl: String, pageUrl: String?, resourceType: String?): Boolean =
        rwLock.readLock().withLock {
            handle != 0L && nativeIsBlocked(handle, requestUrl, pageUrl, resourceType)
        }

    /** True if an exception rule covers this request (vetoes hosts-file blocks too). */
    fun isExcepted(requestUrl: String, pageUrl: String?, resourceType: String?): Boolean =
        rwLock.readLock().withLock {
            handle != 0L && nativeIsExcepted(handle, requestUrl, pageUrl, resourceType)
        }

    fun cosmeticCssChunksFor(pageUrl: String, maxChunkBytes: Int = 128_000): List<String> =
        rwLock.readLock().withLock {
            if (handle != 0L) {
                nativeCosmeticChunks(handle, pageUrl, maxChunkBytes)?.toList() ?: emptyList()
            } else {
                emptyList()
            }
        }

    fun hostOf(url: String): String? = nativeHostOf(url)

    fun baseDomain(host: String): String = nativeBaseDomain(host)

    override fun close() {
        rwLock.writeLock().withLock {
            if (handle != 0L) {
                nativeDestroy(handle)
                handle = 0L
            }
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeAddRulesFromText(handle: Long, text: String, listId: String): IntArray
    private external fun nativeAddCosmeticsFromText(handle: Long, text: String): IntArray
    private external fun nativeClear(handle: Long)
    private external fun nativeRuleCount(handle: Long): Int
    private external fun nativeIsBlocked(
        handle: Long,
        requestUrl: String,
        pageUrl: String?,
        resourceType: String?,
    ): Boolean

    private external fun nativeIsExcepted(
        handle: Long,
        requestUrl: String,
        pageUrl: String?,
        resourceType: String?,
    ): Boolean

    private external fun nativeCosmeticChunks(
        handle: Long,
        pageUrl: String,
        maxChunkChars: Int,
    ): Array<String>?

    private external fun nativeHostOf(url: String): String?
    private external fun nativeBaseDomain(host: String): String

    companion object {
        init {
            System.loadLibrary("adblock_matcher")
        }
    }
}
