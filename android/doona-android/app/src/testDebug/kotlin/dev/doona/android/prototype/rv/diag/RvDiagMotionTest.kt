package dev.doona.android.prototype.rv.diag

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvStrip
import dev.doona.android.testing.drawFully
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The diagnostic pages' answers arriving, on a clock the test drives (motion wave C, mo-diag):
 * `proto-rv-diag-dns-query-frames-light`, DNS 查詢's first answer opening under the fields as one block (RvItems),
 * the fields and 查詢 holding still, as the route trace's answer and a DNS log page loaded later do.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvDiagMotionTest {
    @get:Rule
    val compose = createComposeRule()

    private var answered by mutableStateOf(false)

    @Test
    fun aFirstAnswerOpensAsOneBlock() {
        compose.rvContent(dark = false, gesture = false) { RvDnsQuerySample(if (answered) RvDiagData.query else emptyList()) }
        compose.mainClock.autoAdvance = false
        val clock = compose.mainClock
        val frames = mutableListOf("rest" to capture())
        answered = true
        Snapshot.sendApplyNotifications()
        val start = clock.currentTime
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to capture()
        }
        rvStrip(frames, frames.first().second.height, dark = false).captureRoboImage("$SHOTS/proto-rv-diag-dns-query-frames-light.png")
    }

    private fun capture(): ImageBitmap {
        compose.drawFully()
        return compose.onRoot().captureToImage()
    }

    private companion object {
        val SHOTS = System.getProperty("doona.shots") ?: "src/test/screenshots"

        /** After the answer: the block starting to open, a third, halfway, nearly open, open and its words in. */
        val AT = listOf(48L, 100L, 160L, 300L, 500L)
    }
}
