package dev.doona.android.feature.policies

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.engine.fake.rvSampleEngine
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.PolicyHonkFixtures
import dev.doona.android.prototype.rv.RvTaps
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvContent
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The groups card's drag on 策略 as the app draws it, over honk serving the RV sample with its file's groups named as honk
 * lists them ([PolicyHonkFixtures.namedGroups]): a long press lifts a group (golden `app-rv-policy-group-lifted-light`, held two rows down), each row
 * it passes ticks, and the drop confirms and writes the group after the last one it passed; a group sharing a line with
 * another is refused with the banner, and the card shows honk's order again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h2091dp-notnight-xhdpi")
class GroupReorderTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private val taps = RvTaps()
    private val honk = PolicyHonkFixtures.rvSample().apply {
        on("GET", "/api/v1/config", 200, PolicyHonkFixtures.namedGroups())
        on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
    }

    @Test
    fun aGroupDraggedTwoRowsDownIsWrittenAfterTheSecond() {
        page()
        drag("HK")
        compose.onRoot().captureToImage().asAndroidBitmap().captureRoboImage("$SHOTS/app-rv-policy-group-lifted-light.png")
        drop("HK")
        val written = Json.parseToJsonElement(honk.calls.single { it.method == "PUT" }.body!!).jsonObject.getValue("content").jsonPrimitive.content
        assertEquals(listOf("Proxy", "Auto", "Streaming", "AI", "TW", "JP", "HK", "sg", "US", "kr"), order(written))
        assertEquals(listOf(HapticFeedbackType.LongPress, HapticFeedbackType.SegmentTick, HapticFeedbackType.SegmentTick, HapticFeedbackType.Confirm), taps.kinds)
    }

    @Test
    fun aGroupSharingALineIsRefusedAndTheCardGoesBack() {
        val shared = PolicyHonkFixtures.namedGroups({ it.replace("        policy: score\n    }\n    TW {", "        policy: score\n    } TW {") })
        honk.on("GET", "/api/v1/config", 200, shared)
        page()
        drag("HK")
        drop("HK")
        assertTrue("nothing was written", honk.calls.none { it.method == "PUT" })
        compose.onNode(hasText(text(R.string.rv_group_shared_line)), useUnmergedTree = true).assertExists()
        compose.onNode(hasText(text(R.string.rv_config_open)), useUnmergedTree = true).assertExists()
        assertTrue("HK is back above TW", top("HK") < top("TW"))
    }

    private fun page() {
        compose.rvContent(dark = false) {
            val vm = remember { PoliciesViewModel(rvSampleEngine(), honk, clock = { SAMPLE_NOW }, io = Dispatchers.Unconfined) }
            CompositionLocalProvider(LocalHapticFeedback provides taps) { PoliciesRoute(vm, onOpenGroup = { _, _ -> }, onOpenSubscriptions = {}) }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    /** Long-presses group [name]'s row and drags it [DRAG_ROWS] rows down, slowly, holding it there. */
    private fun drag(name: String) {
        val row = compose.onNodeWithText(name)
        row.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(LIFT_MS)
        val height = row.getUnclippedBoundsInRoot().height
        row.performTouchInput {
            val step = height.toPx() * DRAG_ROWS / STEPS
            repeat(STEPS) { moveBy(Offset(0f, step), delayMillis = FRAME_MS) }
        }
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS * 2L)
    }

    /** Lets group [name]'s row go and waits for it to land and for the page to hear honk. */
    private fun drop(name: String) {
        compose.onNodeWithText(name).performTouchInput { up() }
        compose.mainClock.advanceTimeBy(RvMotion.MOVE_MS * 2L)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun top(name: String) = compose.onNodeWithText(name).getUnclippedBoundsInRoot().top

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    /** The groups [text] writes in its `group { }` block, in its order. */
    private fun order(text: String): List<String> =
        Regex("""^ {4}(\w+) \{""", RegexOption.MULTILINE).findAll(text.substringAfter("group {\n").substringBefore("\n}\n")).map { it.groupValues[1] }.toList()

    private companion object {
        val SHOTS: String = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val SAMPLE_NOW = 1_795_343_040_000L
        const val LIFT_MS = 550L

        /** Past the midpoints of TW and JP, short of US's. */
        const val DRAG_ROWS = 2.2f
        const val STEPS = 20
        const val FRAME_MS = 16L
    }
}
