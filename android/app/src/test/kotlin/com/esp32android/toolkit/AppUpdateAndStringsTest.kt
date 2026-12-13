package com.esp32android.toolkit

import com.esp32android.toolkit.data.AppUpdateChecker
import com.esp32android.toolkit.ui.i18n.EnStrings
import com.esp32android.toolkit.ui.i18n.ZhStrings
import com.esp32android.toolkit.ui.i18n.resolveAppStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AppUpdateAndStringsTest {
    @Test
    fun `semver comparison handles alpha and release tags`() {
        assertTrue(AppUpdateChecker.compareSemver("0.3.0-alpha", "0.3.0") < 0)
        assertTrue(AppUpdateChecker.compareSemver("0.3.0-alpha", "0.4.0-alpha") < 0)
        assertEquals(0, AppUpdateChecker.compareSemver("v0.3.0-alpha", "0.3.0-alpha"))
        assertTrue(AppUpdateChecker.compareSemver("0.4.0", "0.3.9") > 0)
    }

    @Test
    fun `parseReleaseResponse finds apk asset and computes hasUpdate`() {
        val payload = """
            {
              "tag_name": "v0.4.0",
              "html_url": "https://github.com/example/releases/v0.4.0",
              "assets": [
                {"name": "espbridge-linux-amd64", "browser_download_url": "https://example.com/cli"},
                {"name": "esp32-toolkit-debug.apk", "browser_download_url": "https://example.com/app.apk"}
              ]
            }
        """.trimIndent()
        val res = AppUpdateChecker.parseReleaseResponse("0.3.0-alpha", payload)
        assertTrue(res.hasUpdate)
        assertEquals("0.4.0", res.latestVersion)
        assertEquals("https://example.com/app.apk", res.apkDownloadUrl)

        val same = AppUpdateChecker.parseReleaseResponse("0.4.0", payload)
        assertFalse(same.hasUpdate)
    }

    @Test
    fun `app strings resolve zh and en cleanly`() {
        assertEquals("连接", resolveAppStrings("zh", Locale.ENGLISH).navConnect)
        assertEquals("Connect", resolveAppStrings("en", Locale.SIMPLIFIED_CHINESE).navConnect)
        assertEquals(ZhStrings.navSettings, resolveAppStrings("system", Locale.SIMPLIFIED_CHINESE).navSettings)
        assertEquals(EnStrings.navSettings, resolveAppStrings("system", Locale.US).navSettings)
    }
}
