package dev.doona.android.data.geo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileNotFoundException
import java.security.MessageDigest

class GeoAssetsTest {
    @get:Rule val folder = TemporaryFolder()
    private val data = mutableMapOf("geoip.dat" to "IP-data", "geosite.dat" to "site-data")
    private fun pins(date: String): String {
        val rows = data.entries.joinToString(",") { (name, bytes) ->
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).toHexString()
            """"$name":{"size_bytes":${bytes.length},"sha256":"$digest"}"""
        }
        return """{"release_date":"$date","files":{$rows}}"""
    }
    private fun assets(manifest: String) = GeoAssets({ folder.root }) { path ->
        (if (path == "geo/pins.json") manifest else data.getValue(path.substringAfter('/'))).byteInputStream()
    }

    @Test
    fun verifiesBothFilesBeforeReplacingEitherAndRecoversInterruptedPublication() = runBlocking {
        val manifest = pins("2026-12-01")
        for (corrupt in listOf("bad", "wrong-dat")) {
            data["geosite.dat"] = corrupt
            assertThrows(IllegalStateException::class.java) { runBlocking { assets(manifest).seed() } }
            assertTrue(folder.root.list().orEmpty().isEmpty())
        }
        data["geosite.dat"] = "site-data"
        folder.root.resolve(".geo-seed-tmp").mkdir()
        folder.root.resolve(".geo-seed-pending").writeText("2026-12-01")
        folder.root.resolve("geoip.dat").writeText("partial")
        assets(manifest).seed()
        for ((name, bytes) in data) assertEquals(bytes, folder.root.resolve(name).readText())
        assertFalse(folder.root.resolve(".geo-seed-pending").exists())
        assertTrue(folder.root.resolve(".geo-seed-marker").readText().contains("2026-12-01"))
    }

    @Test
    fun olderApkAndOnlineReplacementAreNotDowngraded() = runBlocking {
        assets(pins("2026-12-01")).seed()
        val old = folder.root.resolve("geoip.dat").readText()
        data["geoip.dat"] = "older"
        assets(pins("2026-11-01")).seed()
        assertEquals(old, folder.root.resolve("geoip.dat").readText())
        for (name in data.keys) folder.root.resolve(name).apply {
            writeText("online-$name")
            setLastModified(folder.root.resolve(".geo-seed-marker").lastModified() + 1_000)
        }
        assets(pins("2026-12-02")).seed()
        assertEquals("online-geoip.dat", folder.root.resolve("geoip.dat").readText())
    }

    @Test
    fun skipGeoDoesNotCreateAnyFiles() = runBlocking {
        GeoAssets({ folder.root }) { throw FileNotFoundException(it) }.seed()
        assertTrue(folder.root.list().orEmpty().isEmpty())
    }
}
