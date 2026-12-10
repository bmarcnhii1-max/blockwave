package acr.browser.lightning.browser.gecko

import acr.browser.lightning.BrowserApp
import acr.browser.lightning.R
import acr.browser.lightning.adblock.easylist.RuleMatcher
import acr.browser.lightning.adblock.easylist.EasyListAdBlocker
import acr.browser.lightning.adblock.CompositeAdBlocker
import acr.browser.lightning.adblock.allowlist.SessionAllowListModel
import acr.browser.lightning.utils.QUERY_PLACE_HOLDER
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * Experimental Gecko-engine browser screen (BlockWave phase 2).
 *
 * A multi-tab mini-browser on GeckoView with strict tracking protection, popup/ad-frame
 * blocking driven by the shared EasyList engine ([EasyListAdBlocker]) and cosmetic CSS
 * hiding. It intentionally lives outside the WebView tab system — history, bookmarks,
 * downloads and the per-site allowlist UI stay WebView-side for now.
 *
 * Everything adblock-related here is non-blocking: the navigation callback runs on the
 * main thread, so it only consults [EasyListAdBlocker.matcherSnapshot] (null = allow).
 */
class GeckoBrowserActivity : ComponentActivity() {

    internal lateinit var easyListAdBlocker: EasyListAdBlocker
    internal lateinit var allowListModel: SessionAllowListModel

    /** Set by the Compose screen; returns true when it consumed the back press. */
    internal var geckoBackHandler: (() -> Boolean)? = null

    private val adBlockEnabled = MutableStateFlow(true)
    private val searchTemplate = MutableStateFlow("https://www.google.com/search?q=" + QUERY_PLACE_HOLDER)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val component = (application as BrowserApp).applicationComponent
        easyListAdBlocker = component.easyListAdBlocker()
        allowListModel = component.sessionAllowListModel()

        val startUrl = intent.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() }
            ?: getString(R.string.gecko_start_page)

        // Live master ad-block switch + configured search engine for the address bar.
        lifecycleScope.launch {
            val blocker = component.adBlocker().await()
            if (blocker is CompositeAdBlocker) {
                adBlockEnabled.value = blocker.enabledFlow.value
                blocker.enabledFlow.collect { adBlockEnabled.value = it }
            }
        }
        lifecycleScope.launch {
            searchTemplate.value =
                component.searchEngineProvider().provideSearchEngine().queryUrl + QUERY_PLACE_HOLDER
        }

        val runtime = GeckoEngine.get(this)
        if (runtime == null) {
            Toast.makeText(this, R.string.message_gecko_unavailable, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (geckoBackHandler?.invoke() == true) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                GeckoBrowserScreen(
                    runtime = runtime,
                    startUrl = startUrl,
                    adblock = GeckoAdblock(easyListAdBlocker, allowListModel) {
                        adBlockEnabled.value
                    },
                    searchTemplateFlow = searchTemplate,
                    registerBackHandler = { handler -> geckoBackHandler = handler },
                    onShare = { url -> shareUrl(url) },
                    onClose = { finish() },
                )
            }
        }
    }

    private fun shareUrl(url: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        ContextCompat.startActivity(
            this,
            Intent.createChooser(intent, getString(R.string.action_share)),
            null
        )
    }

    companion object {
        private const val EXTRA_URL = "gecko_url"

        fun launch(context: Context, url: String?) {
            val intent = Intent(context, GeckoBrowserActivity::class.java)
            if (!url.isNullOrBlank()) {
                intent.putExtra(EXTRA_URL, url)
            }
            context.startActivity(intent)
        }
    }
}

/**
 * Non-blocking bridge between Gecko navigation callbacks and the shared EasyList engine.
 * All methods are safe to call on the main thread: when the engine is not ready yet,
 * everything is allowed and no CSS is produced.
 */
internal class GeckoAdblock(
    private val easyListAdBlocker: EasyListAdBlocker,
    private val allowListModel: SessionAllowListModel,
    private val isAdBlockEnabled: () -> Boolean = { true },
) {
    /**
     * @return true if the load of [uri] (triggered from [pageUrl]) must be denied.
     * Top-level user navigations are never denied — only embedded/popup loads.
     */
    fun shouldDeny(uri: String, pageUrl: String?, topLevel: Boolean): Boolean {
        if (!isAdBlockEnabled()) return false
        if (topLevel) return false
        if (pageUrl != null && allowListModel.isUrlAllowedAds(pageUrl)) return false
        val matcher: RuleMatcher = easyListAdBlocker.matcherSnapshot() ?: return false
        return matcher.isBlocked(uri, pageUrl, null)
    }

    /** CSS hiding ad elements on [pageUrl], split for javascript: URL injection. */
    fun cosmeticChunks(pageUrl: String): List<String> {
        if (!isAdBlockEnabled()) return emptyList()
        if (pageUrl.isNotEmpty() && allowListModel.isUrlAllowedAds(pageUrl)) return emptyList()
        // Smaller chunks than WebView: these travel inside javascript: URLs.
        return easyListAdBlocker.cosmeticCssChunksFor(pageUrl, maxChunkBytes = 32_000)
    }
}

private const val MAX_GECKO_TABS = 20

private class GeckoTab(
    val id: Int,
    val session: GeckoSession,
    initialUrl: String = "",
) {
    var title by mutableStateOf("")
    var url by mutableStateOf(initialUrl)
    var progress by mutableStateOf(100)

    /** Own navigation history (oldest first); the last entry is the current page. */
    val history = mutableListOf<String>()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GeckoBrowserScreen(
    runtime: org.mozilla.geckoview.GeckoRuntime,
    startUrl: String,
    adblock: GeckoAdblock,
    searchTemplateFlow: kotlinx.coroutines.flow.StateFlow<String>,
    registerBackHandler: ((() -> Boolean)?) -> Unit,
    onShare: (String) -> Unit,
    onClose: () -> Unit,
) {
    val tabs = remember { mutableStateListOf<GeckoTab>() }
    var selectedId by remember { mutableStateOf(-1) }
    var nextId by remember { mutableStateOf(0) }
    var urlText by remember { mutableStateOf(startUrl) }
    val searchTemplate by searchTemplateFlow.collectAsState()
    var findVisible by remember { mutableStateOf(false) }
    var findText by remember { mutableStateOf("") }
    var findStatus by remember { mutableStateOf("") }

    fun openTab(url: String, select: Boolean = true): GeckoTab {
        val session = GeckoSession()
        val tab = GeckoTab(id = nextId++, session = session, initialUrl = url)
        session.navigationDelegate = GeckoNavDelegate(
            tabs = tabs,
            tabRef = { tabs.firstOrNull { it.id == tab.id } },
            adblock = adblock,
            onOpenPopup = { popupUrl -> openTab(popupUrl, select = false) },
            onPageChanged = { u -> if (tab.id == selectedId) urlText = u },
        )
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progressValue: Int) {
                tab.progress = progressValue
            }

            override fun onPageStart(session: GeckoSession, url: String) {
                tab.url = url
                tab.title = url
                if (tab.id == selectedId) urlText = url
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.progress = 100
                if (success) injectCosmetics(session, adblock, tab.url)
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (title != null) tab.title = title
            }

            override fun onCloseRequest(session: GeckoSession) {
                tabs.remove(tab)
                session.close()
                if (tabs.isEmpty()) onClose() else if (tab.id == selectedId) {
                    selectedId = tabs.last().id
                }
            }
        }
        session.open(runtime)
        tabs.add(tab)
        if (select) selectedId = tab.id
        session.loadUri(url)
        return tab
    }

    DisposableEffect(Unit) {
        openTab(startUrl)
        onDispose {
            registerBackHandler(null)
            for (tab in tabs) {
                try {
                    tab.session.close()
                } catch (_: Exception) {
                }
            }
            tabs.clear()
        }
    }

    fun goBackInHistory(): Boolean {
        val tab = tabs.firstOrNull { it.id == selectedId } ?: return false
        if (tab.history.size <= 1) return false
        tab.history.removeAt(tab.history.lastIndex)
        tab.session.loadUri(tab.history.last())
        return true
    }

    SideEffect {
        registerBackHandler { goBackInHistory() }
    }

    val current = tabs.firstOrNull { it.id == selectedId }

    fun runFind(forward: Boolean) {
        val session = current?.session ?: return
        val finder = session.finder
        if (findText.isBlank()) {
            finder.clear()
            findStatus = ""
            return
        }
        finder.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL
        val flags = if (forward) {
            GeckoSession.FINDER_FIND_FORWARD
        } else {
            GeckoSession.FINDER_FIND_BACKWARDS
        }
        finder.find(findText, flags)
            .accept(object : GeckoResult.Consumer<GeckoSession.FinderResult> {
                override fun accept(result: GeckoSession.FinderResult?) {
                    findStatus = if (result != null && result.total > 0) {
                        result.current.toString() + "/" + result.total
                    } else {
                        "0/0"
                    }
                }
            })
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.gecko_title)) })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            OutlinedTextField(
                value = urlText,
                onValueChange = { urlText = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(
                    onGo = {
                        val target = urlText.toGeckoUrl(searchTemplate)
                        current?.session?.loadUri(target)
                    }
                ),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { goBackInHistory() }) {
                    Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
                IconButton(onClick = { current?.session?.goForward() }) {
                    Icon(Icons.Default.ArrowForward, contentDescription = stringResource(R.string.action_forward))
                }
                IconButton(onClick = { current?.session?.reload() }) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.gecko_reload))
                }
                IconButton(onClick = { current?.let { onShare(it.url) } }) {
                    Icon(Icons.Default.Share, contentDescription = stringResource(R.string.action_share))
                }
                IconButton(
                    onClick = {
                        findVisible = !findVisible
                        if (!findVisible) {
                            current?.session?.finder?.clear()
                            findStatus = ""
                        }
                    }
                ) {
                    Icon(Icons.Default.Search, contentDescription = stringResource(R.string.action_find))
                }
                IconButton(onClick = { openTab(startUrl) }) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.action_new_tab))
                }
            }
            if (findVisible) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = findText,
                        onValueChange = { findText = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { runFind(true) }),
                    )
                    Text(
                        text = findStatus,
                        modifier = Modifier.padding(horizontal = 8.dp),
                        maxLines = 1,
                    )
                    IconButton(onClick = { runFind(false) }) {
                        Icon(
                            Icons.Default.ArrowBack,
                            contentDescription = stringResource(R.string.find_previous)
                        )
                    }
                    IconButton(onClick = { runFind(true) }) {
                        Icon(
                            Icons.Default.ArrowForward,
                            contentDescription = stringResource(R.string.find_next)
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                for (tab in tabs) {
                    Row(
                        modifier = Modifier
                            .clickable { selectedId = tab.id }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = tab.title.ifEmpty { tab.url }.take(24),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (tab.id == selectedId) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        if (tabs.size > 1) {
                            IconButton(onClick = {
                                tabs.remove(tab)
                                try {
                                    tab.session.close()
                                } catch (_: Exception) {
                                }
                                if (tab.id == selectedId && tabs.isNotEmpty()) {
                                    selectedId = tabs.last().id
                                }
                            }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.gecko_close_tab))
                            }
                        }
                    }
                }
            }
            if ((current?.progress ?: 100) in 1..99) {
                LinearProgressIndicator(
                    progress = { (current?.progress ?: 100) / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            key(current?.id) {
                if (current != null) {
                    AndroidView(
                        factory = { context ->
                            GeckoView(context).also { it.setSession(current.session) }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            }
        }
    }
}

private class GeckoNavDelegate(
    private val tabs: List<GeckoTab>,
    private val tabRef: () -> GeckoTab?,
    private val adblock: GeckoAdblock,
    private val onOpenPopup: (String) -> Unit,
    private val onPageChanged: (String) -> Unit,
) : GeckoSession.NavigationDelegate {

    override fun onLoadRequest(
        session: GeckoSession,
        request: GeckoSession.NavigationDelegate.LoadRequest,
    ): GeckoResult<AllowOrDeny>? {
        val uri = request.uri
        val pageUrl = tabRef()?.url?.takeIf { it.isNotEmpty() }
        if (uri == pageUrl) return null
        if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
            // Popup window: hand it to a background tab instead of the system default,
            // unless it is an ad popup or the tab cap is reached (a hostile page can
            // otherwise spawn sessions without bound).
            if (tabs.size >= MAX_GECKO_TABS ||
                adblock.shouldDeny(uri, pageUrl, topLevel = false)
            ) {
                return GeckoResult.deny()
            }
            onOpenPopup(uri)
            return GeckoResult.deny()
        }
        // Block ad/tracker subresource navigations (frames, redirects) that have no
        // user gesture behind them. User-initiated top-level navigations always pass.
        if (!request.hasUserGesture && pageUrl != null &&
            adblock.shouldDeny(uri, pageUrl, topLevel = false)
        ) {
            return GeckoResult.deny()
        }
        return null
    }

    override fun onNewSession(
        session: GeckoSession,
        uri: String,
    ): GeckoResult<GeckoSession>? {
        val pageUrl = tabRef()?.url?.takeIf { it.isNotEmpty() }
        if (adblock.shouldDeny(uri, pageUrl, topLevel = false) ||
            tabs.size >= MAX_GECKO_TABS
        ) {
            return GeckoResult.fromValue(null as GeckoSession?)
        }
        onOpenPopup(uri)
        val created = tabs.lastOrNull()
        return if (created != null) {
            GeckoResult.fromValue(created.session)
        } else {
            null
        }
    }

    override fun onLocationChange(
        session: GeckoSession,
        url: String?,
        perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
        hasUserGesture: Boolean,
    ) {
        if (url != null) {
            tabRef()?.let { tab ->
                tab.url = url
                if (tab.history.lastOrNull() != url) {
                    tab.history.add(url)
                }
            }
            onPageChanged(url)
        }
    }
}

/**
 * Cosmetic hiding for Gecko: the WebView path (evaluateJavascript) does not exist here,
 * so the CSS chunks travel inside javascript: navigations. Gecko executes them in the
 * page context; each chunk appends one <style data-adblock> element.
 */
private fun injectCosmetics(
    session: GeckoSession,
    adblock: GeckoAdblock,
    pageUrl: String,
) {
    val chunks = try {
        adblock.cosmeticChunks(pageUrl)
    } catch (_: Exception) {
        return
    }
    if (chunks.isEmpty()) return
    try {
        // Percent-encode the whole script: a raw javascript: URL would truncate
        // at the first '#' (e.g. an #id selector starts the URL fragment).
        val clearBody = "(function(){document.querySelectorAll('style[data-adblock]')" +
            ".forEach(function(e){e.remove()});})()"
        session.loadUri("javascript:" + Uri.encode(clearBody))
        for (css in chunks) {
            // Quote for a JS single-quoted string going through a javascript: URL.
            val quoted = css
                .replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\n", "")
            val scriptBody = "(function(){var s=document.createElement('style');" +
                "s.setAttribute('data-adblock','1');s.textContent='$quoted';" +
                "(document.head||document.documentElement).appendChild(s);})()"
            session.loadUri("javascript:" + Uri.encode(scriptBody))
        }
    } catch (_: Exception) {
        // javascript: URLs may be restricted on some builds — ETP still applies.
    }
}

