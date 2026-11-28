package dev.doona.android.vpn

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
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
import org.junit.Assert.assertNotEquals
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
        notifications.showDrop(Session(1, Status.Failed(FailureReason.CoreStopped)), settings) { true }
        val posted = manager.activeNotifications.single()
        assertNotEquals(VpnNotifications.ID, posted.id)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel(posted.notification.channelId).importance)
        assertEquals(context.getString(R.string.vpn_failure_core_stopped), posted.notification.extras.getString(Notification.EXTRA_TEXT))
        assertTrue(posted.notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
    }

    @Test
    fun explicitStopAndSupersededDropAreSilentButRevocationAlerts() = runBlocking {
        notifications.showDrop(Session(1, Status.Stopped), settings) { true }
        val revoked = Session(2, Status.Failed(FailureReason.Revoked))
        notifications.showDrop(revoked, settings) { false }
        assertTrue(manager.activeNotifications.isEmpty())
        notifications.showDrop(revoked, settings) { true }
        assertEquals(
            context.getString(R.string.vpn_drop_revoked),
            manager.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TEXT),
        )
    }

    @Test
    fun turningOffThePreferenceSuppressesUnexpectedDrops() = runBlocking {
        settings.setNotifyOnDrop(false)
        val failure = Session(1, Status.Failed(FailureReason.CoreStopped))
        notifications.showDrop(failure, settings) { true }
        assertTrue(manager.activeNotifications.isEmpty())

        settings.setNotifyOnDrop(true)
        notifications.showDrop(failure, settings) { true }
        assertEquals(context.getString(R.string.vpn_failed_title), manager.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun anUnreadablePreferenceDoesNotOptTheUserIn() = runBlocking {
        folder.root.resolve("settings.preferences_pb").writeBytes(ByteArray(8) { -1 })
        notifications.showDrop(Session(1, Status.Failed(FailureReason.CoreStopped)), settings) { true }
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
