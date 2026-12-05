package dev.doona.android.data.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileNotFoundException

class GeoAssetsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val bundled = mapOf(
        "geo/pins.json" to """{"release_date":"2026-11-23","files":{"geoip.dat":{"size_bytes":8},"geosite.dat":{"size_bytes":10}}}""",
        "geo/geoip.dat" to "ip bytes",
        "geo/geosite.dat" to "site bytes",
    )
    private val read = mutableListOf<String>()
    private val assets = GeoAssets { path ->
        read += path
        (bundled[path] ?: throw FileNotFoundException(path)).byteInputStream()
    }

    private fun files() = folder.root.listFiles()!!.associate { it.name to it.readText() }

    @Test
    fun missingFilesAreCopiedWholeWithNoTemporaryFileLeft() {
        assets.install(folder.root)
        assertEquals(mapOf("geoip.dat" to "ip bytes", "geosite.dat" to "site bytes"), files())
    }

    @Test
    fun aFileCutShortIsCopiedAgainAndOneOfTheRightSizeIsLeftAlone() {
        folder.root.resolve("geoip.dat").writeText("ip")
        // The right size: honk's own update may have replaced it with other bytes.
        folder.root.resolve("geosite.dat").writeText("site newer")
        assets.install(folder.root)
        assertEquals(mapOf("geoip.dat" to "ip bytes", "geosite.dat" to "site newer"), files())
        assertFalse("geo/geosite.dat" in read)
    }

    @Test
    fun aBuildWithoutGeoAssetsInstallsNothing() {
        GeoAssets { throw FileNotFoundException(it) }.install(folder.root)
        assertEquals(emptyMap<String, String>(), files())
    }
}
