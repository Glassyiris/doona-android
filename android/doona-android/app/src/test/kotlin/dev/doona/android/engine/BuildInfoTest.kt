package dev.doona.android.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** BuildInfo carries what the repository pins, read here from the same files independently of the generator. */
class BuildInfoTest {
    private val core: File = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .map { it.resolve("crates/doona-core") }
        .first { it.isDirectory }

    @Test
    fun honkRevisionIsTheCoresPin() {
        val pin = Regex("""honk-core = \{ git = "https://github.com/Glassyiris/honk", rev = "([0-9a-f]{40})"""")
            .find(core.resolve("Cargo.toml").readText())
            ?: throw AssertionError("crates/doona-core/Cargo.toml has no inline honk-core pin with a full rev")
        assertEquals(pin.groupValues[1], BuildInfo.HONK_REVISION)
    }

    @Test
    fun geoShippedDateIsThePinsReleaseDate() {
        val released = Regex(""""release_date"\s*:\s*"([0-9-]+)"""")
            .find(core.resolve("tools/geo-pins.json").readText())
            ?: throw AssertionError("crates/doona-core/tools/geo-pins.json has no release_date")
        assertEquals(released.groupValues[1], BuildInfo.GEO_SHIPPED_DATE)
    }
}
