package dev.doona.android.feature

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.doona.android.prototype.rv.RvTaps
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** An action's haptic plays once for each answer that comes, never for the state a page opens on. */
@RunWith(RobolectricTestRunner::class)
class ActionHapticTest {
    @get:Rule
    val compose = createComposeRule()

    private val taps = RvTaps()

    @Test
    fun aFailureRejectsEachTimeItComesBackAndNotForOneStandingWhenThePageOpens() {
        var failure by mutableStateOf<String?>("standing")
        compose.setContent { CompositionLocalProvider(LocalHapticFeedback provides taps) { RvRejectHaptic(failure) } }
        compose.waitForIdle()
        assertEquals("a failure standing when the page opens", emptyList<HapticFeedbackType>(), taps.kinds)

        failure = null
        compose.waitForIdle()
        assertEquals("a failure put away", emptyList<HapticFeedbackType>(), taps.kinds)

        failure = "refused"
        compose.waitForIdle()
        failure = "refused again"
        compose.waitForIdle()
        assertEquals(listOf(HapticFeedbackType.Reject, HapticFeedbackType.Reject), taps.kinds)
    }

    @Test
    fun anActionUnderWayConfirmsOrRejectsOnlyWhenItEnds() {
        var phase by mutableStateOf(IDLE)
        compose.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides taps) {
                RvActionHaptic(phase) { before, now -> rvAnswered(before == RUNNING && now != RUNNING, now == FAILED) }
            }
        }
        for (step in listOf(RUNNING, DONE, IDLE, RUNNING, FAILED, IDLE)) {
            phase = step
            compose.waitForIdle()
        }
        assertEquals(listOf(HapticFeedbackType.Confirm, HapticFeedbackType.Reject), taps.kinds)
    }

    @Test
    fun anAnswerConfirmsWhatHonkTookAndRejectsTheRest() {
        lateinit var answer: (Boolean) -> Unit
        compose.setContent { CompositionLocalProvider(LocalHapticFeedback provides taps) { answer = rvAnswerHaptic() } }
        compose.runOnIdle {
            answer(true)
            answer(false)
        }
        assertEquals(listOf(HapticFeedbackType.Confirm, HapticFeedbackType.Reject), taps.kinds)
    }

    private companion object {
        const val IDLE = "idle"
        const val RUNNING = "running"
        const val DONE = "done"
        const val FAILED = "failed"
    }
}
