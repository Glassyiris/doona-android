package dev.doona.android.app

import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.localnetwork.LocalNetworkHost
import dev.doona.android.feature.localnetwork.LocalNetworkPrompt
import dev.doona.android.feature.permissions.Permission
import dev.doona.android.feature.permissions.PermissionAsks
import dev.doona.android.feature.permissions.PermissionStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment

/**
 * The permission explanation and the local network prompt from one host: one sheet at a time, the other after it, once
 * the first has closed all the way, so there is never a second scrim; with animations off the next one follows at once.
 */
@RunWith(AndroidJUnit4::class)
class AppSheetsTest {
    @get:Rule
    val compose = createComposeRule()

    private val asks = PermissionAsks(SavedStateHandle())
    private val access = LocalNetworkAccess { false }
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After
    fun stop() {
        scope.cancel()
        animatorScale(1f)
    }

    private fun animatorScale(scale: Float) = Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)

    private fun dialogs() = compose.onAllNodes(isDialog()).fetchSemanticsNodes().size

    private fun show(onStep: (PermissionStep) -> Unit = {}) = compose.setContent {
        RvTheme(rvSystemScheme(false), dark = false) { AppSheets(asks, onStep, LocalNetworkHost(access, request = {}, openSettings = {})) }
    }

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun askLocalNetwork() {
        scope.launch { access.ask() }
        assertEquals(LocalNetworkPrompt.Ask, access.prompt.value)
    }

    @Test
    fun theLocalNetworkPromptWaitsBehindThePermissionsExplanation() {
        asks.connect(consentNeeded = true)
        askLocalNetwork()
        show()
        compose.onNodeWithText(text(R.string.rv_perm_vpn_body)).assertExists()
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertDoesNotExist()

        compose.onNodeWithText(text(R.string.rv_cancel)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.rv_perm_vpn_body)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertExists()
    }

    @Test
    fun aPermissionsExplanationWaitsBehindTheLocalNetworkPromptOnScreen() {
        askLocalNetwork()
        show()
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertExists()

        asks.connect(consentNeeded = true)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertExists()
        compose.onNodeWithText(text(R.string.rv_perm_vpn_body)).assertDoesNotExist()

        compose.onNodeWithText(text(R.string.rv_lan_ask_not_now)).performClick()
        compose.waitForIdle()
        assertNull(access.prompt.value)
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.rv_perm_vpn_body)).assertExists()
        assertEquals(Permission.Vpn, asks.showing.value)
    }

    @Test
    fun theWaitingPromptRisesOnlyOnceTheFirstSheetHasFallen() {
        asks.connect(consentNeeded = true)
        askLocalNetwork()
        show()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(text(R.string.rv_cancel)).performClick()
        repeat((RvMotion.MENU_OUT_MS / FRAME_MS).toInt()) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("one sheet, one scrim, while the first falls", 1, dialogs())
        }
        compose.mainClock.advanceTimeBy(RvMotion.MENU_MS * 2L)
        compose.onNodeWithText(text(R.string.rv_perm_vpn_body)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertExists()
        assertEquals(1, dialogs())
    }

    @Test
    fun withAnimationsOffTheWaitingPromptFollowsAtOnce() {
        animatorScale(0f)
        asks.connect(consentNeeded = true)
        askLocalNetwork()
        show()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(text(R.string.rv_cancel)).performClick()
        repeat(HANDOVER_FRAMES) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText(text(R.string.rv_perm_vpn_body)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertExists()
    }

    /** c-05: a sheet on its way out still shows its words, but its actions take no tap. */
    @Test
    fun aFallingSheetTakesNoTaps() {
        val steps = mutableListOf<PermissionStep>()
        asks.connect(consentNeeded = true)
        show { steps += it }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(text(R.string.rv_cancel)).performClick()
        repeat(HANDOVER_FRAMES) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText(text(R.string.rv_lan_ask_continue)).performClick()
        assertEquals("繼續 on the falling sheet ran nothing", emptyList<PermissionStep>(), steps)
    }

    /** A prompt whose host goes away while it holds the screen gives it up, so the next explanation still shows. */
    @Test
    fun aPromptWhoseHostGoesAwayLetsTheNextSheetShow() {
        var host by mutableStateOf<LocalNetworkHost?>(LocalNetworkHost(access, request = {}, openSettings = {}))
        askLocalNetwork()
        compose.setContent { RvTheme(rvSystemScheme(false), dark = false) { AppSheets(asks, onStep = {}, host) } }
        compose.onNodeWithText(text(R.string.rv_lan_ask_body)).assertExists()
        host = null
        compose.waitForIdle()
        asks.connect(consentNeeded = true)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.rv_perm_vpn_body)).assertExists()
    }

    private companion object {
        const val FRAME_MS = 16L
        const val HANDOVER_FRAMES = 3
    }
}
