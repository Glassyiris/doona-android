package dev.doona.android.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.doona.android.R
import dev.doona.android.app.DoonaApplication
import dev.doona.android.app.MainActivity
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.engine.Engine
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Mode
import dev.doona.android.engine.Status
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.NativeRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shows the current node or VPN status in Quick Settings; a tap connects or disconnects. */
class ToggleTileService : TileService() {
    private val engine: Engine get() = (application as DoonaApplication).container.engine
    private val quickTile: QuickTile get() = (application as DoonaApplication).container.quickTile
    private val scope = MainScope()
    private var listening: Job? = null

    // Called for a tile added through the system dialog or by hand: the settings page offers the tile until it is added.
    override fun onTileAdded() {
        quickTile.record(true)
    }

    override fun onTileRemoved() {
        quickTile.record(false)
    }

    override fun onStartListening() {
        listening?.cancel()
        listening = scope.launch {
            val engine = engine
            LanguageSettings.contexts(this@ToggleTileService).collectLatest { context ->
                engine.status.collectLatest { status ->
                    render(context, status, null)
                    if (status is Status.Running) {
                        val api = (application as DoonaApplication).container.nativeApi
                        val node = withContext(Dispatchers.IO) { runCatching { selectedNodeName(api) }.getOrNull() }
                        render(context, status, node)
                    }
                }
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        when {
            engine.status.value.active -> engine.disconnect()

            // Consent needs an activity; the app asks for it and then connects.
            VpnService.prepare(this) != null -> openApp()

            else -> connect()
        }
    }

    private fun connect() {
        try {
            engine.connect()
        } catch (e: IllegalStateException) {
            // The system may refuse a foreground service started from here; the app is allowed to start one.
            VpnLog.warn("tile connect refused: ${e.javaClass.simpleName}")
            openApp()
        }
    }

    // Below API 34 the Intent overload is the only one; lint flags it regardless of the version check.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        // The non-exported connect entry: the only way into the app that may start a connection.
        val intent = MainActivity.connectIntent(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun selectedNodeName(api: NativeApi): String? {
        val catalog = NativeCatalog(api)
        val mode = NativeRuntime(api).mode()
        val group = when (mode.engineMode) {
            Mode.Direct -> return null

            Mode.Global -> {
                val target = mode.target?.takeIf { it.available } ?: return null
                if (target.kind == "node") return target.name
                if (target.kind != "group") return null
                target.id
            }

            Mode.Rule -> {
                val fallback = NativeRouting(api).rules().fallback.outbound
                catalog.summaries().find { it.name == fallback }?.id ?: return catalog.nodes().find { it.name == fallback }?.name
            }

            null -> return null
        }
        val selected = catalog.group(group).runtime.selection.tcp ?: return null
        val leaf = selected.resolvedLeafNodeId ?: selected.memberId
        return catalog.nodes().find { it.id == leaf }?.name
    }

    private fun render(context: Context, status: Status, nodeName: String?) {
        val tile = qsTile ?: return
        tile.state = if (status.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = nodeName ?: context.getString(
            when (status) {
                Status.Starting -> R.string.vpn_status_starting
                is Status.Running -> R.string.vpn_status_running
                Status.Stopping -> R.string.vpn_status_stopping
                Status.Stopped -> R.string.vpn_status_stopped
                is Status.Failed -> if (status.reason == FailureReason.Revoked) R.string.vpn_drop_revoked else R.string.vpn_status_failed
            },
        )
        tile.updateTile()
    }
}
