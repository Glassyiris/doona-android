package dev.doona.android.feature.localnetwork

import dev.doona.android.engine.Engine
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Asks for the local network permission when the running tunnel reports a failed connection through a node on the
 * local network, and withdraws the question when the report clears before the user answered (ARCH D26). Call once;
 * it runs in [scope], which outlives the screens.
 */
fun watchLocalNetwork(engine: Engine, access: LocalNetworkAccess, scope: CoroutineScope): Job = scope.launch {
    engine.warning.collectLatest { if (it == ErrorCode.LocalNetwork) access.noticed() }
}
