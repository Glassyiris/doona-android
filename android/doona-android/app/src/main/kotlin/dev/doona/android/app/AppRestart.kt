package dev.doona.android.app

import android.content.Context
import android.content.Intent
import dev.doona.android.engine.Engine
import dev.doona.android.vpn.VpnNotifications
import dev.doona.android.vpn.active
import dev.doona.android.vpn.launchIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

private val restarting = AtomicBoolean(false)
private const val RESTART_STOP_TIMEOUT_MS = 3_000L

/**
 * 實驗室's 重開 App: cleanly disconnects an active tunnel (flushing usage and cancelling START_STICKY), deletes the
 * session PID mark so the next process does not report a bogus crash drop, then starts the app again and exits.
 */
internal fun restartApp(context: Context) {
    if (!restarting.compareAndSet(false, true)) return
    val app = context.applicationContext as DoonaApplication
    val engine = app.container.engine
    app.container.uiScope.launch {
        try {
            val connected = prepareRestart(engine, { VpnNotifications.clearSessionMark(app) })
            withContext(Dispatchers.Main) {
                app.startActivity(restartIntent(app, connected))
                Runtime.getRuntime().exit(0)
            }
        } finally {
            restarting.set(false)
        }
    }
}

/** Disconnects [engine] if active (bounded by [timeoutMs]), clears the session mark, and returns whether it was active. */
internal suspend fun prepareRestart(engine: Engine, clearMark: suspend () -> Unit, timeoutMs: Long = RESTART_STOP_TIMEOUT_MS): Boolean {
    val connected = engine.status.value.active
    if (connected) {
        engine.disconnect()
        withTimeoutOrNull(timeoutMs) { engine.status.first { it.ended } }
    }
    clearMark()
    return connected
}

/** What [restartApp] starts: the connect entry when the tunnel was up or coming up, else the launcher activity. */
internal fun restartIntent(context: Context, connected: Boolean): Intent {
    val intent = if (connected) MainActivity.connectIntent(context) else launchIntent(context)
    return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
}
