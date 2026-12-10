package acr.browser.lightning.adblock.easylist

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class FilterListDownloaderTest {

    @Test
    fun `plausible filter list content is accepted`() {
        val bytes = "[Adblock Plus 2.0]\n! Title: Test\n||ads.example.com^\n".toByteArray()

        assertThat(FilterListDownloader.isPlausibleFilterList(bytes)).isTrue()
    }

    @Test
    fun `html error pages are rejected`() {
        val bytes = "<!DOCTYPE html><html><body>503 Service Unavailable</body></html>".toByteArray()

        assertThat(FilterListDownloader.isPlausibleFilterList(bytes)).isFalse()
    }

    @Test
    fun `empty and markerless content is rejected`() {
        assertThat(FilterListDownloader.isPlausibleFilterList(ByteArray(0))).isFalse()
        assertThat(FilterListDownloader.isPlausibleFilterList("just some plain text\nmore text\n".toByteArray())).isFalse()
    }
}
