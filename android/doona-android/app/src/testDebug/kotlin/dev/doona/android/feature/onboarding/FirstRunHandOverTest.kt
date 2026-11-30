package dev.doona.android.feature.onboarding

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import dev.doona.android.R
import dev.doona.android.app.WelcomeFrame
import dev.doona.android.designsystem.rv.RV_NAV_ACTIVITY
import dev.doona.android.designsystem.rv.RV_NAV_POLICY
import dev.doona.android.designsystem.rv.RvFloatingNav
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.rememberRvGlass
import dev.doona.android.designsystem.theme.DoonaTheme
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.feature.subscriptions.ImportState
import dev.doona.android.feature.subscriptions.rvSubscription
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.ProviderKind
import dev.doona.android.prototype.rv.RvActivityScreenSample
import dev.doona.android.prototype.rv.Seed
import dev.doona.android.prototype.rv.Utc
import dev.doona.android.prototype.rv.rvCapture
import dev.doona.android.prototype.rv.rvContent
import dev.doona.android.prototype.rv.rvSampleActivity
import dev.doona.android.prototype.rv.rvStrip
import dev.doona.android.prototype.rv.rvText
import dev.doona.android.prototype.rv.seedColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The first run's hand-over between the welcome page and 活動 (motion m-17): the page fades through in place, and while
 * both are drawn one nav bar answers, the incoming page's. `proto-rv-first-run-frames-light` sets fixed clock times of
 * the welcome page handing over to 活動 side by side, each time under its frame.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xhdpi")
class FirstRunHandOverTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val utc = Utc()

    private val engine = FakeEngine(subscriptions = emptyList())
    private val honk = FakeHonk().apply {
        on("GET", "/api/v1/providers", 200, HonkFixtures.body("providers/empty"))
        on("GET", "/api/v1/nodes", 200, HonkFixtures.emptyNodes)
    }
    private val imports = MutableStateFlow(ImportState())

    /** Another page over 活動 (訂閱, where a subscription is deleted): the gate is not drawn and stops collecting. */
    private var covered by mutableStateOf(false)
    private val welcomeTaps = mutableListOf<Int>()
    private val activityTaps = mutableListOf<Int>()
    private val policy = hasContentDescription(rvText(R.string.nav_policies)) and hasClickAction()

    @Test
    fun onlyActivitysNavAnswersAsTheFirstRunEnds() {
        show { Activity() }
        compose.onNodeWithText(rvText(R.string.rv_welcome_line)).assertExists()
        tapMidway { import() }
        assertEquals("活動's bar took the tap", listOf(RV_NAV_POLICY), activityTaps)
        assertEquals("the welcome page's bar took none", emptyList<Int>(), welcomeTaps)
    }

    @Test
    fun onlyTheWelcomePagesNavAnswersAsTheLastSubscriptionGoes() {
        honk.on("GET", "/api/v1/providers", 200, HonkFixtures.body("providers/list"))
        show { Activity() }
        covered = true
        compose.waitForIdle()
        honk.on("GET", "/api/v1/providers", 200, HonkFixtures.body("providers/empty"))
        // 活動 comes back, drawn as last read until its new collection has read honk again.
        tapMidway {
            covered = false
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.onNodeWithText(rvText(R.string.rv_welcome_line)).assertDoesNotExist()
        }
        assertEquals("the welcome page's bar took the tap", listOf(RV_NAV_POLICY), welcomeTaps)
        assertEquals("活動's bar took none", emptyList<Int>(), activityTaps)
    }

    @Test
    fun framesLight() {
        show { RvActivityScreenSample(rvSampleActivity(), {}, onConnect = {}) }
        val clock = compose.mainClock
        clock.autoAdvance = false
        val frames = mutableListOf("welcome" to compose.rvCapture())
        import()
        clock.advanceTimeByFrame()
        val start = clock.currentTime
        AT.forEach { at ->
            clock.advanceTimeBy(start + at - clock.currentTime)
            frames += "+${clock.currentTime - start} ms" to compose.rvCapture()
        }
        rvStrip(frames, frames.first().second.height, dark = false).captureRoboImage("$SHOTS/proto-rv-first-run-frames-light.png")
    }

    /** An import adds honk's first subscription, as the app's imports report it. */
    private fun import() {
        honk.on("GET", "/api/v1/providers", 200, HonkFixtures.body("providers/list"))
        val added = NativeCatalog(honk).providers().single { it.kind == ProviderKind.Subscription }
        imports.value = ImportState(added = rvSubscription(added))
    }

    /** The gate as the app draws it: the welcome page in its frame, whose bar records its taps, and [activity]. */
    private fun show(activity: @Composable () -> Unit) {
        compose.rvContent(dark = false) {
            val model = remember { FirstRunViewModel(engine, honk, imports, Dispatchers.Unconfined) }
            DoonaTheme(false, seedColorScheme(Seed.Cyan.argb, false)) {
                if (!covered) FirstRunGate(model, onAdd = {}, frame = { scroll, page -> WelcomeFrame({ welcomeTaps += it }, { false }, scroll, page) }, content = activity)
            }
        }
        compose.waitForIdle()
    }

    /** A stand-in 活動: a page under its own bar, which records its taps. */
    @Composable
    private fun Activity() = Box(Modifier.fillMaxSize()) {
        RvFloatingNav(RV_NAV_ACTIVITY, { activityTaps += it }, rememberRvGlass(), null, WindowInsets(0), Modifier.align(Alignment.BottomCenter))
    }

    /**
     * While the hand-over [change] starts still draws both pages (the old one is gone after [RvMotion.AXIS_FADE] of
     * [RvMotion.FADE_MS]): one 策略 is there to tap, and it is tapped.
     */
    private fun tapMidway(change: () -> Unit) {
        compose.mainClock.autoAdvance = false
        change()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodes(policy).assertCountEquals(1)
        compose.onNode(policy).performClick()
    }

    private companion object {
        val SHOTS: String = System.getProperty("doona.shots") ?: "src/test/screenshots"

        /** From the change: the welcome page fading away, gone at [RvMotion.AXIS_FADE] of the time, 活動 fading in, in. */
        val AT = listOf(32L, 64L, 112L, 160L)
    }
}
