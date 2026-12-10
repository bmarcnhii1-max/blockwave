package acr.browser.lightning.browser.gecko

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class GeckoUrlTest {

    private val template = "https://duckduckgo.com/?q=%s"

    @Test
    fun `absolute urls are kept as entered`() {
        assertThat("https://Example.com/Page".toGeckoUrl(template)).isEqualTo("https://Example.com/Page")
        assertThat("HTTP://example.com".toGeckoUrl(template)).isEqualTo("HTTP://example.com")
        assertThat("about:blank".toGeckoUrl(template)).isEqualTo("about:blank")
    }

    @Test
    fun `bare hosts get an https prefix`() {
        assertThat("example.com/page".toGeckoUrl(template)).isEqualTo("https://example.com/page")
    }

    @Test
    fun `queries go to the configured search template`() {
        assertThat("hello world".toGeckoUrl(template)).isEqualTo("https://duckduckgo.com/?q=hello+world")
        assertThat("localhost".toGeckoUrl(template)).isEqualTo("https://duckduckgo.com/?q=localhost")
    }
}
