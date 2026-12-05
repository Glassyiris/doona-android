package dev.doona.android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import dev.doona.android.R
import dev.doona.android.data.settings.DropNoticeSettings
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import java.io.IOException

/** doona's launcher activity; the app lane owns its class. */
internal fun launchIntent(context: Context): Intent =
    checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))

/** The VPN notification: status and live rates while a session lasts, and the reason when one fails. */
internal class VpnNotifications(private val base: Context, private val restore: ConfigRestore) {
    private var context = LanguageSettings.localized(base)
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** What the ongoing notification says; an update that would not change it is skipped. */
    data class Text(val title: String, val body: String?, val disconnect: String)

    fun createChannel() {
        val name = context.getString(R.string.vpn_channel_name)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW))
        val dropName = context.getString(R.string.vpn_drop_channel_name)
        manager.createNotificationChannel(NotificationChannel(DROP_CHANNEL, dropName, NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Null once the session has ended. Rates show while running, if [traffic] is given. */
    fun text(status: Status, traffic: Traffic?): Text? {
        val title = when (status) {
            Status.Starting -> R.string.vpn_status_starting
            is Status.Running -> R.string.vpn_status_running
            Status.Stopping -> R.string.vpn_status_stopping
            Status.Stopped, is Status.Failed -> return null
        }
        val rates = traffic?.takeIf { status is Status.Running }?.let {
            context.getString(R.string.vpn_rates, Formatter.formatShortFileSize(context, it.upRate), Formatter.formatShortFileSize(context, it.downRate))
        }
        return Text(context.getString(title), rates, context.getString(R.string.vpn_action_disconnect))
    }

    /** The ongoing notification for an active [status], before any rates are known. */
    fun ongoing(status: Status): Notification = ongoing(checkNotNull(text(status, traffic = null)))

    fun ongoing(text: Text): Notification {
        val stop = PendingIntent.getService(context, 0, DoonaVpnService.stopIntent(context), PendingIntent.FLAG_IMMUTABLE)
        return builder()
            .setContentTitle(text.title)
            .setContentText(text.body)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, text.disconnect, stop).build())
            .build()
    }

    suspend fun showDrop(session: Session, settings: DropNoticeSettings, isCurrent: () -> Boolean) {
        val reason = (session.status as? Status.Failed)?.reason ?: return
        if (!isCurrent()) return
        val problem = session.startErrorJson?.let(StartProblem::from)
        val config = problem?.configuration == true
        val blocked = session.startBlock != null || reason == FailureReason.LockdownEnabled || reason == FailureReason.VpnNotEstablished
        if (!config && !blocked && !dropEnabled(settings)) return
        val target = if (config) restore.offer(problem.revision) else null
        if (!isCurrent()) return // Disk reads or the history lookup may have outlived this failure.
        val body = problem?.text(context, target != null) ?: context.getString(
            if (session.startBlock == VpnStartBlock.ForegroundStartNotAllowed) R.string.vpn_failure_foreground_refused else reasonText(reason),
        )
        val title = when {
            config -> R.string.vpn_config_unusable_title
            blocked -> R.string.vpn_start_blocked_title
            else -> R.string.vpn_failed_title
        }
        val notification = builder(DROP_CHANNEL)
            .setContentTitle(context.getString(title))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setOnlyAlertOnce(false)
            .setAutoCancel(target == null)
        if (target != null) {
            val action = PendingIntent.getService(context, 0, DoonaVpnService.restoreIntent(context, session.generation, target), PendingIntent.FLAG_IMMUTABLE)
            notification.setContentIntent(action).addAction(Notification.Action.Builder(null, context.getString(R.string.rv_config_restore), action).build())
        }
        manager.notify(DROP_ID, notification.build())
    }

    private suspend fun dropEnabled(settings: DropNoticeSettings): Boolean = try {
        settings.notifyOnDrop.first()
    } catch (e: IOException) {
        VpnLog.warn("drop notification: settings read failed (${e.javaClass.simpleName})")
        false
    }

    fun cancelDrop() = manager.cancel(DROP_ID)

    fun cancel() = manager.cancel(ID)

    /** Whether the ongoing notification can be read now; see [isNotificationSeen]. */
    fun seen(): Flow<Boolean> = notificationSeen(context, CHANNEL)

    /** Keeps the ongoing notification current, at most every 2 s and only when its text changes. */
    suspend fun keepCurrent(status: StateFlow<Status>, traffic: Flow<Traffic?>) {
        val language = LanguageSettings.contexts(base).onEach { localized ->
            val changed = context.resources.configuration.locales != localized.resources.configuration.locales
            context = localized
            if (changed) createChannel()
        }
        combine(status, traffic, language) { current, rates, _ -> text(current, rates) }
            .distinctUntilChanged()
            .conflate()
            .collect { text ->
                // Checked on the main thread, where the service ends a session: a late update must not repost it.
                if (text != null && !status.value.ended) {
                    manager.notify(ID, ongoing(text))
                    delay(MIN_UPDATE_MS)
                }
            }
    }

    private fun builder(channel: String = CHANNEL): Notification.Builder = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_duck)
        .setContentIntent(PendingIntent.getActivity(context, 0, launchIntent(context), PendingIntent.FLAG_IMMUTABLE))
        .setOnlyAlertOnce(true)
        .setShowWhen(false)

    private fun reasonText(reason: FailureReason) = when (reason) {
        FailureReason.NoAllowedApps -> R.string.vpn_failure_no_allowed_apps
        FailureReason.StartFailed -> R.string.vpn_failure_start_failed
        FailureReason.CoreStopped -> R.string.vpn_failure_core_stopped
        FailureReason.IncompatibleCore -> R.string.vpn_failure_incompatible_core
        FailureReason.Revoked -> R.string.vpn_drop_revoked
        FailureReason.LockdownEnabled -> R.string.vpn_failure_lockdown_enabled
        FailureReason.VpnNotEstablished -> R.string.vpn_failure_not_established
    }

    companion object {
        const val ID = 1
        private const val CHANNEL = "vpn"
        private const val DROP_CHANNEL = "vpn-drop"
        private const val DROP_ID = 2
        private const val MIN_UPDATE_MS = 2_000L
    }
}
