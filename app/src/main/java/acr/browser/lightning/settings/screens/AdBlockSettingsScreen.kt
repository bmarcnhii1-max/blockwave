package acr.browser.lightning.settings.screens

import acr.browser.lightning.BuildConfig
import acr.browser.lightning.R
import acr.browser.lightning.adblock.BloomFilterAdBlocker
import acr.browser.lightning.adblock.easylist.EasyListAdBlocker
import acr.browser.lightning.adblock.easylist.CustomFilterLists
import acr.browser.lightning.adblock.easylist.FilterListRegistry
import acr.browser.lightning.adblock.source.HostsSourcePreference
import acr.browser.lightning.adblock.source.HostsSourceType
import acr.browser.lightning.adblock.source.selectedHostsSource
import acr.browser.lightning.preference.UserPreferencesDataStore
import acr.browser.lightning.resources.ResourceProvider
import acr.browser.lightning.settings.adblock.HostsFileUpdater
import acr.browser.lightning.settings.framework.ClickableOnClick
import acr.browser.lightning.settings.framework.ClickableState
import acr.browser.lightning.settings.framework.SettingsBottomSheetChooserState
import acr.browser.lightning.settings.framework.SettingsBottomSheetInputState
import acr.browser.lightning.settings.framework.SettingsFrameworkState
import acr.browser.lightning.settings.framework.SettingsSnackBarState
import acr.browser.lightning.settings.framework.ToggleState
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

class AdBlockSettingsScreen @Inject constructor(
    private val resourceProvider: ResourceProvider,
    private val userPreferencesDataStore: UserPreferencesDataStore,
    private val hostsFileUpdater: HostsFileUpdater,
    private val bloomFilterAdBlocker: BloomFilterAdBlocker,
    private val easyListAdBlocker: EasyListAdBlocker,
) {
    fun createSettingsFrameworkState(): SettingsFrameworkState = SettingsFrameworkState(
        resourceProvider.stringResource(R.string.settings_adblock), content = listOf(
            ToggleState(
                title = resourceProvider.stringResource(R.string.block_ads),
                isChecked = { userPreferencesDataStore.adBlockEnabled.get() },
                onToggle = {
                    userPreferencesDataStore.adBlockEnabled.set(it)
                    null
                }),
            ToggleState(
                title = resourceProvider.stringResource(R.string.native_adblock),
                summary = { resourceProvider.stringResource(R.string.native_adblock_summary) },
                isChecked = { userPreferencesDataStore.nativeAdblockEnabled.get() },
                onToggle = {
                    userPreferencesDataStore.nativeAdblockEnabled.set(it)
                    easyListAdBlocker.reload()
                    null
                }),
            *FilterListRegistry.ALL.map { list ->
                ToggleState(
                    title = list.name,
                    summary = {
                        val status = easyListAdBlocker.listStatuses.value[list.id]
                        if (status == null) {
                            list.url
                        } else if (status.errorMessage != null) {
                            list.url + "\n" + resourceProvider.stringResource(
                                R.string.filter_list_status_error, status.errorMessage
                            )
                        } else {
                            val updated = status.updatedAtMillis?.let {
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                    .format(Date(it))
                            } ?: "-"
                            list.url + "\n" + resourceProvider.stringResource(
                                R.string.filter_list_status, status.networkRules, updated
                            )
                        }
                    },
                    isChecked = { userPreferencesDataStore.enabledFilterListIds().contains(list.id) },
                    onToggle = { checked ->
                        val ids = userPreferencesDataStore.enabledFilterListIds().toMutableSet()
                        if (checked) {
                            ids.add(list.id)
                        } else {
                            ids.remove(list.id)
                        }
                        userPreferencesDataStore.filterListsEnabled.set(ids.joinToString(","))
                        easyListAdBlocker.reload()
                        null
                    }
                )
            }.toTypedArray(),
            ClickableState(
                title = resourceProvider.stringResource(R.string.custom_filter_lists),
                summary = {
                    val customs = userPreferencesDataStore.customFilterLists()
                    if (customs.isEmpty()) {
                        resourceProvider.stringResource(R.string.custom_filter_lists_summary_empty)
                    } else {
                        customs.joinToString("\n") { it.url }
                    }
                },
                onClick = ClickableOnClick.ItemSelector(
                    produceState = {
                        val customs = userPreferencesDataStore.customFilterLists()
                        SettingsBottomSheetChooserState(
                            title = resourceProvider.stringResource(R.string.custom_filter_lists),
                            values = listOf(
                                SettingsBottomSheetChooserState.ChooserEntry(
                                    resourceProvider.stringResource(R.string.custom_filter_lists_add)
                                )
                            ) + customs.map {
                                SettingsBottomSheetChooserState.ChooserEntry(it.url)
                            },
                            selected = 0,
                        )
                    },
                    onSelected = { index ->
                        val customs = userPreferencesDataStore.customFilterLists()
                        if (index == 0) {
                            ClickableOnClick.Input(
                                produceState = {
                                    SettingsBottomSheetInputState(
                                        title = resourceProvider.stringResource(
                                            R.string.custom_filter_lists
                                        ),
                                        currentValue = "",
                                        hint = "https://example.com/list.txt",
                                    )
                                },
                                onValueUpdated = { value ->
                                    val newList = CustomFilterLists.fromUrl(value)
                                    if (newList == null) {
                                        ClickableOnClick.Snackbar {
                                            SettingsSnackBarState(
                                                resourceProvider.stringResource(
                                                    R.string.custom_filter_lists_invalid
                                                )
                                            )
                                        }
                                    } else {
                                        ClickableOnClick.Action {
                                            val updated =
                                                (userPreferencesDataStore.customFilterLists() + newList)
                                                    .distinctBy { it.url }
                                            userPreferencesDataStore.customFilterLists.set(
                                                CustomFilterLists.serialize(updated)
                                            )
                                            easyListAdBlocker.reload()
                                        }
                                    }
                                }
                            )
                        } else {
                            ClickableOnClick.Action {
                                val remaining = customs.toMutableList()
                                if (index - 1 in remaining.indices) {
                                    remaining.removeAt(index - 1)
                                }
                                userPreferencesDataStore.customFilterLists.set(
                                    CustomFilterLists.serialize(remaining)
                                )
                                easyListAdBlocker.reload()
                            }
                        }
                    }
                )
            ),
            ClickableState(
                title = resourceProvider.stringResource(R.string.custom_cosmetics),
                summary = {
                    val lines = userPreferencesDataStore.customCosmetics.get()
                        .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    if (lines.isEmpty()) {
                        resourceProvider.stringResource(R.string.custom_cosmetics_empty)
                    } else {
                        lines.joinToString("\n")
                    }
                },
                onClick = ClickableOnClick.ItemSelector(
                    produceState = {
                        val lines = userPreferencesDataStore.customCosmetics.get()
                            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                        SettingsBottomSheetChooserState(
                            title = resourceProvider.stringResource(R.string.custom_cosmetics),
                            values = lines.map {
                                SettingsBottomSheetChooserState.ChooserEntry(it)
                            },
                            selected = 0,
                        )
                    },
                    onSelected = { index ->
                        ClickableOnClick.Action {
                            val lines = userPreferencesDataStore.customCosmetics.get()
                                .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
                                .toMutableList()
                            if (index in lines.indices) {
                                lines.removeAt(index)
                            }
                            userPreferencesDataStore.customCosmetics.set(
                                lines.joinToString("\n")
                            )
                            easyListAdBlocker.reload()
                        }
                    }
                )
            ),
            ClickableState(
                title = resourceProvider.stringResource(R.string.block_filters_refresh),
                summary = { resourceProvider.stringResource(R.string.block_filters_refresh_summary) },
                onClick = ClickableOnClick.Action {
                    easyListAdBlocker.refresh()
                }
            ), if (BuildConfig.FULL_VERSION) {
                ClickableState(
                    title = resourceProvider.stringResource(R.string.block_ad_source),
                    summary = {
                        userPreferencesDataStore.selectedHostsSource().toSummary(resourceProvider)
                    },
                    onClick = ClickableOnClick.ItemSelector(
                        produceState = {
                            SettingsBottomSheetChooserState(
                                title = resourceProvider.stringResource(R.string.block_ad_source),
                                values = HostsSourcePreference.entries.map {
                                    SettingsBottomSheetChooserState.ChooserEntry(
                                        it.displayText(resourceProvider)
                                    )
                                },
                                selected = HostsSourcePreference.entries.indexOf(
                                    userPreferencesDataStore.hostsSource.get()
                                ),
                            )
                        },
                        onSelected = { index ->
                            when (val updatedPreference = HostsSourcePreference.entries[index]) {
                                HostsSourcePreference.DEFAULT -> ClickableOnClick.Action {
                                    userPreferencesDataStore.hostsSource.set(updatedPreference)
                                }

                                HostsSourcePreference.LOCAL -> ClickableOnClick.FileChooser(
                                    mimeType = TEXT_MIME_TYPE,
                                    onSelected = { uri ->
                                        val file = uri?.let { hostsFileUpdater.readTextFromUri(it) }
                                        if (file == null) {
                                            ClickableOnClick.Snackbar {
                                                userPreferencesDataStore.hostsSource.set(
                                                    HostsSourcePreference.DEFAULT
                                                )
                                                SettingsSnackBarState(
                                                    resourceProvider.stringResource(R.string.action_message_canceled)
                                                )
                                            }
                                        } else {
                                            ClickableOnClick.Action {
                                                userPreferencesDataStore.hostsSource.set(
                                                    updatedPreference
                                                )
                                                userPreferencesDataStore.hostsLocalFile.set(file.path)
                                                bloomFilterAdBlocker.populateAdBlockerFromDataSource(
                                                    forceRefresh = true
                                                )
                                            }
                                        }
                                    }
                                )

                                HostsSourcePreference.REMOTE -> ClickableOnClick.Input(
                                    produceState = {
                                        SettingsBottomSheetInputState(
                                            title = resourceProvider.stringResource(R.string.block_source_remote),
                                            currentValue = userPreferencesDataStore.hostsRemoteFile.get()
                                                .orEmpty(),
                                            hint = resourceProvider.stringResource(R.string.hint_url),
                                        )
                                    },
                                    onValueUpdated = { value ->
                                        val url = value.toHttpUrlOrNull()
                                        if (url == null) {
                                            ClickableOnClick.Snackbar {
                                                userPreferencesDataStore.hostsSource.set(
                                                    HostsSourcePreference.DEFAULT
                                                )
                                                SettingsSnackBarState(
                                                    resourceProvider.stringResource(R.string.problem_download)
                                                )
                                            }
                                        } else {
                                            ClickableOnClick.Action {
                                                userPreferencesDataStore.hostsSource.set(
                                                    updatedPreference
                                                )
                                                userPreferencesDataStore.hostsRemoteFile.set(value)
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    )
                )
            } else {
                ClickableState(
                    enabled = { false },
                    title = resourceProvider.stringResource(R.string.block_ad_source),
                    summary = { resourceProvider.stringResource(R.string.block_ads_upsell_source) },
                    onClick = ClickableOnClick.None
                )
            },
            ClickableState(
                enabled = { userPreferencesDataStore.selectedHostsSource() is HostsSourceType.Remote },
                title = resourceProvider.stringResource(R.string.block_ad_refresh_now),
                summary = { resourceProvider.stringResource(R.string.block_ad_remote_refresh_frequency_description) },
                onClick = ClickableOnClick.Action {
                    bloomFilterAdBlocker.populateAdBlockerFromDataSource(forceRefresh = true)
                }
            )
        )
    )
}

private fun HostsSourceType.toSummary(resourceProvider: ResourceProvider): String = when (this) {
    HostsSourceType.Default -> resourceProvider.stringResource(R.string.block_source_default)
    is HostsSourceType.Local -> resourceProvider.stringResource(
        R.string.block_source_local_description, file.path
    )

    is HostsSourceType.Remote -> resourceProvider.stringResource(
        R.string.block_source_remote_description, httpUrl
    )
}

private fun HostsSourcePreference.displayText(resourceProvider: ResourceProvider): String =
    when (this) {
        HostsSourcePreference.DEFAULT -> resourceProvider.stringResource(R.string.block_source_default)
        HostsSourcePreference.LOCAL -> resourceProvider.stringResource(R.string.block_source_local)
        HostsSourcePreference.REMOTE -> resourceProvider.stringResource(R.string.block_source_remote)
    }

private const val TEXT_MIME_TYPE = "text/*"
