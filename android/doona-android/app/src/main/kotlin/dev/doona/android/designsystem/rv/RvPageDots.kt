package dev.doona.android.designsystem.rv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The pager's dots under the tiles: the current one larger and darker, the others in the control grey (3:1 on the page, S06).
 * They only mark the page: a swipe turns it, and the pager itself offers the other pages to TalkBack and the keyboard.
 * Given [band], each dot is centred in that height.
 */
@Composable
internal fun RvStatsDots(count: Int, current: Int, modifier: Modifier = Modifier, band: Dp? = null) {
    Row(modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.Center) {
        repeat(count) { i ->
            val tall = band?.let { Modifier.height(it) } ?: Modifier
            Box(tall.width(RvPageDotsSize.dotPitch), contentAlignment = Alignment.Center) {
                val size = if (i == current) RvPageDotsSize.dot else RvPageDotsSize.dotIdle
                Box(Modifier.size(size).clip(CircleShape).background(if (i == current) Rv.colors.textSecondary else Rv.colors.control))
            }
        }
    }
}

/** The page dots under 活動's hero views and 統計's cards: the current one larger and darker. */
internal object RvPageDotsSize {
    val dot = 8.dp
    val dotIdle = 5.dp
    val dotPitch = 12.dp
}
