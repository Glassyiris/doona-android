package dev.doona.android.feature.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class RvLicenseTextTest {
    private val assets = ApplicationProvider.getApplicationContext<Application>().assets
    private val component = JSONObject("""{"name":"fixture","license":"outer","attribution":[],"notice":"","bodies":["inner","outer","inner"],"extras":[]}""")

    @Test
    fun nestedByteRangesRenderInOffsetOrderWithoutRepeatingBodies() {
        val bytes = assets.open("licenses/notices.txt").use { it.readBytes() }
        val ranges = JSONObject("""{"inner":[2,4],"outer":[0,12]}""")
        val text = RvLicense("fixture", "outer", listOf(component), ranges).text(assets)
        assertEquals(listOf("fixture: outer", "outer", String(bytes, 0, 12, Charsets.UTF_8), "inner", String(bytes, 2, 4, Charsets.UTF_8)).joinToString("\n\n"), text)
    }

    @Test
    fun outOfBoundsRangesIncludingOverflowAreRejected() {
        for (span in listOf("[-1,1]", "[0,-1]", "[2147483647,2]")) {
            val ranges = JSONObject("""{"inner":$span,"outer":[0,1]}""")
            assertThrows(IllegalArgumentException::class.java) { RvLicense("fixture", "outer", listOf(component), ranges).text(assets) }
        }
    }

    @Test
    fun everyIndexedComponentRendersInACuratedOrRemainingRow() {
        val entries = assets.open("licenses/index.json").bufferedReader().use { JSONObject(it.readText()).getJSONArray("components") }
        val missing = (0 until entries.length()).mapTo(mutableSetOf()) { index ->
            val entry = entries.getJSONObject(index)
            "${entry.getString("name")}: ${entry.getString("license")}"
        }
        val (curated, rest) = RvLicenses.rows(assets)
        for (row in curated + rest) {
            val text = row.text(assets)
            assertTrue(row.name, text.isNotBlank())
            text.lineSequence().forEach(missing::remove)
        }
        assertEquals(emptySet<String>(), missing)
    }
}
