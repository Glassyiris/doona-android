package dev.doona.android.feature

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * The haptic for what an action came to (owner, 2026-12-01: 「其他操作要加震動的你都加上」): each time [state] changes,
 * [answer] gets what it was and what it is and names the haptic, or null for none. The state a page first draws plays
 * nothing, so a failure already standing when the page opens is not felt again. An action that finishes as asked
 * confirms ([HapticFeedbackType.Confirm]) and one that was refused or failed rejects ([HapticFeedbackType.Reject]),
 * once, when the answer comes rather than on the tap. A yes on a confirm or input sheet confirmed on the tap already,
 * so what such a yes starts only rejects.
 */
@Composable
internal fun <T> RvActionHaptic(state: T, answer: (before: T, now: T) -> HapticFeedbackType?) {
    val haptic = LocalHapticFeedback.current
    val last = remember { mutableListOf(state) }
    LaunchedEffect(state) {
        val before = last[0]
        last[0] = state
        if (before != state) answer(before, state)?.let(haptic::performHapticFeedback)
    }
}

/**
 * What a ViewModel calls when honk answers an action whose end the page's state does not show apart from others: a
 * confirm when honk [took] it, else a reject.
 */
@Composable
internal fun rvAnswerHaptic(): (took: Boolean) -> Unit {
    val haptic = LocalHapticFeedback.current
    return remember(haptic) { { took -> haptic.performHapticFeedback(if (took) HapticFeedbackType.Confirm else HapticFeedbackType.Reject) } }
}

/** Reject each time [failure], an action's failure, comes back for a new attempt. */
@Composable
internal fun RvRejectHaptic(failure: Any?) = RvActionHaptic(failure) { _, now -> HapticFeedbackType.Reject.takeIf { now != null } }

/** The haptic for the end of an action that [wasRunning]: a reject when it [failed], else a confirm; none for any other change. */
internal fun rvAnswered(wasRunning: Boolean, failed: Boolean): HapticFeedbackType? = when {
    !wasRunning -> null
    failed -> HapticFeedbackType.Reject
    else -> HapticFeedbackType.Confirm
}
