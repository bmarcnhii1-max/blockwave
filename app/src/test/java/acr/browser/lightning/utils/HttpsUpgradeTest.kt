package acr.browser.lightning.utils

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class HttpsUpgradeTest {

    @Test
    fun `http urls are upgraded to https`() {
        assertThat("http://example.com/x?y=1".upgradeToHttpsIfNeeded()).isEqualTo("https://example.com/x?y=1")
        assertThat("http://sub.example.com:8080/".upgradeToHttpsIfNeeded()).isEqualTo("https://sub.example.com:8080/")
    }

    @Test
    fun `non http urls are left alone`() {
        assertThat("https://example.com/".upgradeToHttpsIfNeeded()).isNull()
        assertThat("about:blank".upgradeToHttpsIfNeeded()).isNull()
        assertThat("file:///tmp/x.html".upgradeToHttpsIfNeeded()).isNull()
    }

    @Test
    fun `local and private hosts are not upgraded`() {
        assertThat("http://localhost:8080/x".upgradeToHttpsIfNeeded()).isNull()
        assertThat("http://192.168.1.1/admin".upgradeToHttpsIfNeeded()).isNull()
        assertThat("http://10.0.0.1/".upgradeToHttpsIfNeeded()).isNull()
        assertThat("http://printer.local/".upgradeToHttpsIfNeeded()).isNull()
        assertThat("http://[::1]:8080/".upgradeToHttpsIfNeeded()).isNull()
    }
}
