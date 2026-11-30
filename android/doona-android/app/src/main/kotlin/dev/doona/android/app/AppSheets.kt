package dev.doona.android.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.doona.android.feature.localnetwork.LocalNetworkHost
import dev.doona.android.feature.localnetwork.LocalNetworkPrompts
import dev.doona.android.feature.permissions.PermissionAsks
import dev.doona.android.feature.permissions.PermissionPrompts
import dev.doona.android.feature.permissions.PermissionStep

/** The sheet [AppSheets] has up. */
private enum class AppSheet { Permission, LocalNetwork }

/**
 * The sheets about Android's permissions over every page, from this one host: the permission explanations of [asks]
 * ([PermissionPrompts], 繼續 handing its step to [onStep]) and [localNetwork]'s prompts ([LocalNetworkPrompts]). One
 * shows at a time, so an answer is never hidden under the other sheet: the one up keeps the screen while it stands and
 * until its sheet has closed all the way, while the other waits, so there is never more than one scrim; when both wait,
 * the permission goes first, since it carries the user's own 連線.
 */
@Composable
fun AppSheets(asks: PermissionAsks, onStep: (PermissionStep) -> Unit, localNetwork: LocalNetworkHost?) {
    val permission by asks.showing.collectAsStateWithLifecycle()
    val lan = localNetwork?.let { it.access.prompt.collectAsStateWithLifecycle().value }
    // The sheet holding the screen: shown, or still on its way out after its question went.
    var up by remember { mutableStateOf<AppSheet?>(null) }
    // A sheet that can no longer be drawn (its host gone) never reports its close, so it gives the screen up now.
    if (up == AppSheet.LocalNetwork && localNetwork == null) up = null
    if (up == null) {
        up = when {
            permission != null -> AppSheet.Permission
            lan != null -> AppSheet.LocalNetwork
            else -> null
        }
    }
    val gone = { up = null }
    PermissionPrompts(asks, visible = up == AppSheet.Permission, onGone = gone, onStep = onStep)
    localNetwork?.let { LocalNetworkPrompts(it, visible = up == AppSheet.LocalNetwork, onGone = gone) }
}
