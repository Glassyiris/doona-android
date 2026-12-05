package dev.doona.android.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InitialConfigTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun importSelectsAnUnambiguousQuoteAndAppendsTheBundledTemplate() {
        val dir = folder.newFolder("user's directory")
        val file = InitialConfig.prepare(dir)
        val text = file.readText()
        val template = checkNotNull(javaClass.getResource("/dev/doona/android/templates/cn-direct.dae")).readText()
        for (field in listOf("data_dir: \"${dir.absolutePath}\"", "nfqueue_enable: false", "preconnect_node_count: 0", "udp_warm_node_count: 0", "check_interval: 300s", "record_memory: false", "record_traffic: true")) assertTrue(field, field in text)
        assertTrue(text.substringBefore(template).contains("assets { route: direct }"))
        assertTrue(text.endsWith(template))
        file.writeText("already imported")
        assertEquals("already imported", InitialConfig.prepare(dir).readText())
    }
}
