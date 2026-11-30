package dev.doona.android.feature.nodes

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvNodesSize
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRoundButton

/**
 * Revolut's floating 'Get started' with the round companion beside it ('Buy' and more): the library's [RvPrimaryButton]
 * and a 56 dp container disc with no shadow, both on one centre line (N06).
 */
@Composable
internal fun RvFloatingActions(label: String, onClick: () -> Unit, @DrawableRes icon: Int, iconLabel: String, onIcon: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(RvNodesSize.ctaGap), verticalAlignment = Alignment.CenterVertically) {
        RvPrimaryButton(label, onClick, Modifier.weight(1f), enabled = enabled)
        RvRoundButton(icon, iconLabel, onIcon)
    }
}

/**
 * A tile or a chip keyed in a parent that moves the others ([rvMoves][dev.doona.android.designsystem.rv.rvMoves]): one
 * composed [later] than the parent's first composition fades in where it lands, after a leaving one's words are gone, as
 * RvItems' rows do; one there from the first stands at rest. [later] counts only where the element is first composed.
 */
@Composable
internal fun Modifier.rvArrives(later: Boolean): Modifier {
    val motion = Rv.motion
    val alpha = remember { Animatable(if (later) 0f else 1f) }
    LaunchedEffect(Unit) { alpha.animateTo(1f, motion.tween(RvMotion.FADE_MS, RvMotion.Standard, RvMotion.ITEM_OUT_MS)) }
    return graphicsLayer { this.alpha = alpha.value }
}
