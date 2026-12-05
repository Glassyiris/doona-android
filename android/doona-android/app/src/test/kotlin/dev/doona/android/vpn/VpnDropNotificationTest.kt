package dev.doona.android.vpn

import android.Manifest
import android.app.Application
import android.app.Notification
import android.content.Intent
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.honk.RestoreOffer
import dev.doona.android.honk.startFailureText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class VpnDropNotificationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings by lazy { AppSettings(AppSettings.store(scope) { folder.root.resolve("settings.preferences_pb") }) }
    private val notifications = VpnNotifications(context)

    @Before
    fun allowNotifications() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifications.createChannel()
    }

    @After
    fun closeSettings() = scope.cancel()

    @Test
    @Config(sdk = [31], qualifiers = "en")
    @OptIn(ExperimentalCoroutinesApi::class)
    fun languageChangesReplaceTheSameOngoingNotification() = runTest {
        var subscriptions = 0
        backgroundScope.launch { notifications.keepCurrent(MutableStateFlow(Status.Starting), flowOf(null).onStart { subscriptions++ }) }
        for ((tags, title, action) in listOf(Triple("", "Connecting…", "Disconnect"), Triple("zh-TW", "連線中…", "中斷連線"), Triple("", "Connecting…", "Disconnect"))) {
            LanguageSettings.setLanguageTags(context, tags)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            testScheduler.advanceTimeBy(2_000)
            testScheduler.runCurrent()
            val posted = manager.activeNotifications.single()
            assertEquals(VpnNotifications.ID, posted.id)
            assertEquals(title, posted.notification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals(action, posted.notification.actions.single().title)
            assertEquals(LanguageSettings.localized(context).getString(R.string.vpn_channel_name), manager.getNotificationChannel(posted.notification.channelId).name)
            assertEquals(LanguageSettings.localized(context).getString(R.string.vpn_drop_channel_name), manager.getNotificationChannel("vpn-drop").name)
        }
        assertEquals(1, subscriptions)
    }

    @Test
    fun unexpectedFailureIsDismissibleAndKeepsTheFailureReason() = runBlocking {
        notifications.showDrop(Session(1, Status.Failed(FailureReason.CoreStopped)), settings, { null }) { true }
        val posted = manager.activeNotifications.single()
        assertNotEquals(VpnNotifications.ID, posted.id)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel(posted.notification.channelId).importance)
        assertEquals(context.getString(R.string.vpn_failure_core_stopped), posted.notification.extras.getString(Notification.EXTRA_TEXT))
        assertTrue(posted.notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
    }

    @Test
    fun explicitStopAndSupersededDropAreSilentButRevocationAlerts() = runBlocking {
        notifications.showDrop(Session(1, Status.Stopped), settings, { null }) { true }
        val revoked = Session(2, Status.Failed(FailureReason.Revoked))
        notifications.showDrop(revoked, settings, { null }) { false }
        assertTrue(manager.activeNotifications.isEmpty())
        notifications.showDrop(revoked, settings, { null }) { true }
        assertEquals(
            context.getString(R.string.vpn_drop_revoked),
            manager.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TEXT),
        )
    }

    @Test
    fun turningOffThePreferenceSuppressesUnexpectedDrops() = runBlocking {
        settings.setNotifyOnDrop(false)
        val failure = Session(1, Status.Failed(FailureReason.CoreStopped))
        notifications.showDrop(failure, settings, { null }) { true }
        assertTrue(manager.activeNotifications.isEmpty())

        settings.setNotifyOnDrop(true)
        notifications.showDrop(failure, settings, { null }) { true }
        assertEquals(context.getString(R.string.vpn_failed_title), manager.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun anUnreadablePreferenceDoesNotOptTheUserIn() = runBlocking {
        folder.root.resolve("settings.preferences_pb").writeBytes(ByteArray(8) { -1 })
        notifications.showDrop(Session(1, Status.Failed(FailureReason.CoreStopped)), settings, { null }) { true }
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    @Config(qualifiers = "en")
    fun aStartHonkRefusedSaysWhyWhateverTheDropSettingAndOffersTheRestoreOnlyWithAnEarlierRevision() = runBlocking {
        settings.setNotifyOnDrop(false)
        val refused = Session(5, Status.Failed(FailureReason.StartFailed), startError = """{"kind":"resource_budget","message":"/data/x"}""", request = 4)
        notifications.showDrop(refused, settings, { null }) { true }
        val plain = manager.activeNotifications.single().notification
        assertEquals(context.getString(R.string.vpn_config_unusable_title), plain.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(context.getString(R.string.vpn_config_over_memory), plain.extras.getString(Notification.EXTRA_TEXT))
        assertNull(plain.actions)

        notifications.showDrop(refused, settings, { RestoreOffer(head = 3, target = 2) }) { true }
        val action = manager.activeNotifications.single().notification.actions.single()
        assertEquals(context.getString(R.string.vpn_action_restore), action.title)
        val sent = shadowOf(action.actionIntent).savedIntent
        assertTrue(sent.filterEquals(DoonaVpnService.restoreIntent(context, RestoreOffer(3, 2), 4)))
        assertEquals(mapOf("head" to 3L, "target" to 2L, "request" to 4L), sent.extras!!.keySet().associateWith { sent.extras!!.getLong(it) })
    }

    @Test
    @Config(qualifiers = "en")
    fun eachKindOfRefusalHasItsOwnWordsAndNoneQuotesHonksMessage() {
        val cases = mapOf(
            """{"kind":"config_invalid","diagnostics":[{"file":"config.dae","line":12}]}""" to context.getString(R.string.vpn_config_unusable_at, "config.dae", 12L),
            """{"kind":"unsupported_feature","setting":"global.tproxy_port"}""" to context.getString(R.string.vpn_config_unsupported_at, "global.tproxy_port"),
            """{"kind":"unsupported_feature"}""" to context.getString(R.string.vpn_config_unsupported),
            """{"kind":"resource_budget"}""" to context.getString(R.string.vpn_config_over_memory),
            """{"kind":"tunnel_io","message":"secret"}""" to context.getString(R.string.vpn_failure_tunnel_io),
            """{"kind":"internal"}""" to context.getString(R.string.vpn_failure_internal),
            """{"kind":"from_a_newer_honk"}""" to context.getString(R.string.vpn_config_unusable_generic),
            "not json" to context.getString(R.string.vpn_config_unusable_generic),
        )
        for ((error, text) in cases) assertEquals(error, text, context.startFailureText(error))
    }

    @Test
    fun recoveryAtOpenOffersTheRestoreForNoStartOfTheUsers() {
        notifications.showRecovery(RestoreOffer(head = 3, target = 2))
        val sent = shadowOf(manager.activeNotifications.single().notification.actions.single().actionIntent).savedIntent
        assertEquals(VpnNotifications.NO_REQUEST, sent.getLongExtra("request", -1))
        manager.cancelAll()
        notifications.showRecovery(null)
        assertNull(manager.activeNotifications.single().notification.actions)
    }

    @Test
    fun restoreIdentityRejectsReplacedExtrasAndPreviousProcesses() {
        val offer = RestoreOffer(5, 3)
        val intent = DoonaVpnService.restoreIntent(context, offer, 2)
        assertEquals(offer to 2L, DoonaVpnService.restoreRequest(intent))
        assertFalse(intent.filterEquals(DoonaVpnService.restoreIntent(context, RestoreOffer(5, 2), 2)))
        assertNull(DoonaVpnService.restoreRequest(Intent(intent).putExtra("request", 3L)))
        assertNull(DoonaVpnService.restoreRequest(Intent(intent).putExtra("target", 2L)))
        assertNull(DoonaVpnService.restoreRequest(Intent(intent).setIdentifier("another-process:5:3:2")))
    }

    @Test
    fun aRestoreThatRanTakesTheNotificationAway() {
        notifications.showRecovery(RestoreOffer(head = 3, target = 2))
        notifications.dismissUnusable()
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    @Config(qualifiers = "en")
    fun aForegroundStartRefusedAfterARestoreAsksTheUserToConnect() {
        notifications.showStartRefused()
        val shown = manager.activeNotifications.single().notification
        assertEquals(context.getString(R.string.vpn_start_blocked_title), shown.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(context.getString(R.string.vpn_failure_foreground_refused), shown.extras.getString(Notification.EXTRA_TEXT))
    }
}
