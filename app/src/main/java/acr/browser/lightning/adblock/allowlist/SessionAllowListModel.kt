package acr.browser.lightning.adblock.allowlist

import acr.browser.lightning.adblock.easylist.RegistrableDomain
import acr.browser.lightning.concurrency.AppCoroutineScope
import acr.browser.lightning.concurrency.CoroutineDispatchers
import acr.browser.lightning.database.allowlist.AdBlockAllowListRepository
import acr.browser.lightning.database.allowlist.AllowListEntry
import acr.browser.lightning.di.FullIncognitoMode
import acr.browser.lightning.log.Logger
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An in memory representation of the ad blocking whitelist. Can be queried synchronously.
 *
 * Entries are stored by registrable domain, so allowing ads on `www.example.com`
 * also allows them on `example.com` and `m.example.com`.
 *
 * In incognito mode the model is purely in-memory: it neither loads the persisted
 * allowlist nor writes to it, so a private session leaves no trace in the database.
 */
@Singleton
class SessionAllowListModel @Inject constructor(
    private val adBlockAllowListModel: AdBlockAllowListRepository,
    private val logger: Logger,
    private val appCoroutineScope: AppCoroutineScope,
    private val coroutineDispatchers: CoroutineDispatchers,
    @FullIncognitoMode private val incognitoMode: Boolean,
) : AllowListModel {

    @Volatile
    private var whitelistSet: MutableSet<String> = ConcurrentHashMap.newKeySet()

    init {
        if (!incognitoMode) {
            appCoroutineScope.launch(coroutineDispatchers.default) {
                val loaded: MutableSet<String> = ConcurrentHashMap.newKeySet()
                loaded.addAll(
                    adBlockAllowListModel.allAllowListItems()
                        .map { RegistrableDomain.baseDomain(it.domain) }
                )
                whitelistSet = loaded
            }
        }
    }

    override fun isUrlAllowedAds(url: String): Boolean =
        url.toUri().host?.let { whitelistSet.contains(baseDomainOf(it)) } ?: false

    override fun addUrlToAllowList(url: String) {
        url.toUri().host?.let { host ->
            val domain = baseDomainOf(host)
            if (!incognitoMode) {
                appCoroutineScope.launch(coroutineDispatchers.default) {
                    val item = adBlockAllowListModel.allowListItemForUrl(domain)
                    if (item == null) {
                        adBlockAllowListModel.addAllowListItem(
                            AllowListEntry(domain, System.currentTimeMillis())
                        )
                    }
                    logger.log(TAG, "whitelist item added to database")
                }
            }

            whitelistSet.add(domain)
        }
    }

    override fun removeUrlFromAllowList(url: String) {
        url.toUri().host?.let { host ->
            val domain = baseDomainOf(host)
            if (!incognitoMode) {
                appCoroutineScope.launch(coroutineDispatchers.default) {
                    // Stored entries may predate domain normalization; remove by the
                    // stored row when found, otherwise by the normalized domain.
                    val item = adBlockAllowListModel.allowListItemForUrl(domain)
                        ?: adBlockAllowListModel.allAllowListItems()
                            .firstOrNull { RegistrableDomain.baseDomain(it.domain) == domain }
                        ?: return@launch
                    adBlockAllowListModel.removeAllowListItem(item)
                    logger.log(TAG, "whitelist item removed from database")
                }
            }

            whitelistSet.remove(domain)
        }
    }

    private fun baseDomainOf(host: String): String =
        RegistrableDomain.baseDomain(host.lowercase())

    companion object {
        private const val TAG = "SessionAllowListModel"
    }
}
