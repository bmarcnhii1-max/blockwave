package acr.browser.lightning.browser.compose.sheets

import acr.browser.lightning.BrowserUiEvent
import acr.browser.lightning.R
import acr.browser.lightning.browser.BrowserPresenter
import acr.browser.lightning.dialog.DialogItem
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun PageToolsSheet(
    areAdsAllowed: Boolean,
    shouldShowAdBlockOption: Boolean,
    blockedCount: Int = 0,
    blockedHosts: List<String> = emptyList(),
    presenter: BrowserPresenter,
) {
    val toolsTitle = stringResource(R.string.dialog_tools_title)
    ListItemSheet(
        title = if (blockedCount > 0) {
            toolsTitle + " · " + stringResource(R.string.ads_blocked_count, blockedCount)
        } else {
            toolsTitle
        },
        items = listOf(
            DialogItem(
                icon = R.drawable.ic_action_desktop,
                title = R.string.dialog_toggle_desktop,
                isConditionMet = true,
                onClick = { presenter.onEvent(BrowserUiEvent.ToggleDesktopAgentClick) }
            ),
            DialogItem(
                icon = R.drawable.ic_block,
                colorTint = if (areAdsAllowed) {
                    R.color.error_red
                } else {
                    null
                },
                title = if (areAdsAllowed) {
                    R.string.dialog_adblock_enable_for_site
                } else {
                    R.string.dialog_adblock_disable_for_site
                },
                isConditionMet = shouldShowAdBlockOption,
                onClick = { presenter.onEvent(BrowserUiEvent.ToggleAdBlockingClick) }
            ),
            DialogItem(
                icon = R.drawable.ic_block,
                title = R.string.hide_element,
                isConditionMet = shouldShowAdBlockOption,
                onClick = { presenter.onEvent(BrowserUiEvent.HideElementClick) }
            )
        ),
        presenter = presenter,
        footer = {
            if (blockedHosts.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.blocked_hosts_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    blockedHosts.forEach { host ->
                        Text(
                            text = host,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    )
}
