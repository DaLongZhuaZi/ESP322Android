package com.esp32android.toolkit.core.protocol.stub

import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StubAssetsValidationTest {

    @Test
    fun `all 6 official stub json assets exist and parse cleanly`() {
        val candidates = listOf(
            File("app/src/main/assets"),
            File("../../app/src/main/assets"),
        )
        val assetsRoot = candidates.firstOrNull { it.exists() }
            ?: error("无法定位 app/src/main/assets 目录，当前路径: ${File(".").absolutePath}")

        for (chip in EspChipSpec.entries) {
            val stubFile = File(assetsRoot, chip.stubAssetFile)
            assertTrue("缺少 Stub 资产文件: ${stubFile.absolutePath}", stubFile.exists())
            val parsed = StubParser.parse(stubFile.readText(Charsets.UTF_8))
            assertTrue("${chip.chipName} stub entry 无效", parsed.entry > 0L)
            assertTrue("${chip.chipName} stub text 为空", parsed.text.isNotEmpty())
        }
    }
}
