package dev.doona.android.prototype.rv

import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import dev.doona.android.testing.drawFully
import org.junit.Assert.assertEquals
import org.robolectric.RuntimeEnvironment

/** Records every haptic tick the screen asks for. */
internal class RvTaps : HapticFeedback {
    val kinds = mutableListOf<HapticFeedbackType>()

    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
        kinds += hapticFeedbackType
    }
}

/** Sets the system animator duration scale, as Settings › Developer options or Remove animations do. */
internal fun rvAnimatorScale(scale: Float) {
    Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
}

internal fun rvText(@StringRes id: Int): String = RuntimeEnvironment.getApplication().getString(id)

internal fun SemanticsNodeInteractionCollection.assertCountIs(count: Int, why: String) = assertEquals(why, count, fetchSemanticsNodes().size)

/** Applies [write] on the idle UI thread and tells Compose at once, so the next frame of a paused clock sees it. */
internal fun ComposeContentTestRule.rvChange(write: () -> Unit) = runOnIdle {
    write()
    Snapshot.sendApplyNotifications()
}

/** The whole window as it is drawn now. */
internal fun ComposeContentTestRule.rvCapture(): ImageBitmap {
    drawFully()
    return onRoot().captureToImage()
}

/** Whether [a] and [b] are the same picture, pixel for pixel. */
internal fun rvSame(a: ImageBitmap, b: ImageBitmap): Boolean {
    val one = a.toPixelMap()
    val two = b.toPixelMap()
    return a.width == b.width && a.height == b.height && (0 until a.height).all { y -> (0 until a.width).all { x -> one[x, y] == two[x, y] } }
}

/** How many parts carry [tag], merged or not: a skeleton's discs ([dev.doona.android.designsystem.rv.RvPart.SKELETON_DISC]), busy bars. */
internal fun ComposeContentTestRule.rvTagged(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

/** How many nodes hold [text]: read out as a node's words, or with [unmerged] drawn anywhere, a fading copy included. */
internal fun ComposeContentTestRule.rvCount(text: String, unmerged: Boolean = false) = onAllNodesWithText(text, substring = true, useUnmergedTree = unmerged).fetchSemanticsNodes().size
