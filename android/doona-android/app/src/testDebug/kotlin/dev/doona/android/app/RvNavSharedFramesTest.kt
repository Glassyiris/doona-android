package dev.doona.android.app

import android.graphics.Bitmap
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.designsystem.rv.RvFloatingNav
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rememberRvGlass
import dev.doona.android.designsystem.rv.rvGlassSource
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.prototype.rv.rvStrip
import dev.doona.android.testing.drawFully
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The floating nav as one element across a tab switch (motion m-10): from 策略 scrolled, its bar folded, to 設定, its bar
 * open, the bar's bounds move in the switch's time. `proto-rv-nav-shared-frames-light` sets fixed clock times of the
 * switch side by side, cropped to the bar, each time under its frame.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class RvNavSharedFramesTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var stack: MutableList<NavKey>
    private var scroll: ScrollState? = null

    @Test
    fun framesLight() {
        compose.setContent {
            RvTheme(rvSystemScheme(false), false) {
                val backStack = rememberNavBackStack(ActivityKey, PoliciesKey)
                stack = backStack
                RvNavHost(backStack, Modifier.fillMaxSize()) {
                    entry<ActivityKey> { Page(null) }
                    entry<PoliciesKey> { Page(rememberScrollState().also { scroll = it }) }
                    entry<SettingsKey> { Page(null) }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { runBlocking { checkNotNull(scroll).scrollTo(SCROLLED) } }
        compose.waitForIdle()
        val clock = compose.mainClock
        clock.autoAdvance = false
        val frames = mutableListOf("策略 folded" to capture())
        compose.runOnIdle { stack.selectTab(Tab.Settings) }
        clock.advanceTimeByFrame()
        val start = clock.currentTime
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to capture()
        }
        rvStrip(frames, frames.first().second.height, dark = false).captureRoboImage("$SHOTS/proto-rv-nav-shared-frames-light.png")
    }

    /** A tab root that scrolls by [scroll], if given, under the nav of the tab the stack is on. */
    @Composable
    private fun Page(scroll: ScrollState?) {
        val glass = rememberRvGlass()
        Box(Modifier.fillMaxSize()) {
            val scrolls = if (scroll != null) Modifier.verticalScroll(scroll) else Modifier
            Column(Modifier.fillMaxSize().rvGlassSource(glass).then(scrolls)) {
                BasicText(currentTab(stack).name)
                Spacer(Modifier.height(3000.dp))
            }
            RvFloatingNav(currentTab(stack).navId, { stack.selectTab(it) }, glass, scroll, WindowInsets(0), Modifier.align(Alignment.BottomCenter))
        }
    }

    /** The window's bottom [BAND_PX], where the bar is. */
    private fun capture(): ImageBitmap {
        compose.drawFully()
        val whole = compose.onRoot().captureToImage().asAndroidBitmap()
        return Bitmap.createBitmap(whole, 0, whole.height - BAND_PX, whole.width, BAND_PX).asImageBitmap()
    }

    private companion object {
        val SHOTS: String = System.getProperty("doona.shots") ?: "src/test/screenshots"
        const val SCROLLED = 600
        const val BAND_PX = 320

        /** From the switch: [dev.doona.android.designsystem.rv.RvMotion.AXIS_MS] is 250. */
        val AT = listOf(64L, 128L, 192L, 272L)
    }
}
