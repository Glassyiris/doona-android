package dev.doona.android.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app's copies of what the core is built from agree with the files that pin it. */
class BuildPinsTest {
    // Gradle runs unit tests in the module's directory, android/doona-android/app.
    private val core = File("../../../crates/doona-core")

    @Test
    fun `the About page's honk revision is the one Cargo_toml pins`() {
        val pins = Regex("""^(honk-(?:core|config|outbound)) = \{ git = "https://github.com/Glassyiris/honk", rev = "([0-9a-f]{40})"""", RegexOption.MULTILINE)
            .findAll(core.resolve("Cargo.toml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(setOf("honk-core", "honk-config", "honk-outbound"), pins.keys)
        val revs = pins.values.toSet()
        assertEquals("honk-core, honk-config and honk-outbound share one revision", 1, revs.size)
        assertTrue(revs.single().startsWith(HONK_REVISION))
        assertEquals(7, HONK_REVISION.length)
    }
}
