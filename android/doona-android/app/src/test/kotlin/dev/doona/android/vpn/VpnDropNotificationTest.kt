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
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeRevisions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private var opened: CoreOpenState? = CoreOpenState.Live
    private val api = FakeHonk()
    private val restore = ConfigRestore({ opened }, NativeRevisions(api), Dispatchers.IO)
    private val notifications = VpnNotifications(context, restore)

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

    @Test
    fun configurationFailureIsNeverSilencedAndOnlyHistoryOffersRestore() = runBlocking {
        settings.setNotifyOnDrop(false)
        val session = configFailure()
        for (state in listOf(null, CoreOpenState.Failed(session.startErrorJson!!))) {
            opened = state
            notifications.showDrop(session, settings) { true }
            assertNoRestore(posted())
            assertTrue(api.calls.isEmpty())
        }
        opened = CoreOpenState.Recovery("invalid_active_revision")
        api.on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list").replace("\"active\": 3", "\"active\": 1"))
        notifications.showDrop(session, settings) { true }
        assertNoRestore(posted())
        api.on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list"))
        notifications.showDrop(session, settings) { true }
        val notice = posted()
        val action = notice.actions.single()
        assertEquals(context.getString(R.string.rv_config_restore), action.title)
        assertEquals(notice.contentIntent, action.actionIntent)
        val intent = shadowOf(action.actionIntent).savedIntent
        assertEquals(7L, intent.getLongExtra("generation", -1))
        assertEquals(3L, intent.getLongExtra("expectedActive", -1))
        assertEquals(2L, intent.getLongExtra("targetRevision", -1))
        assertEquals(DoonaVpnService::class.java.name, intent.component?.className)
        assertTrue(action.actionIntent.isImmutable)
        assertTrue(notice.extras.getString(Notification.EXTRA_BIG_TEXT)!!.endsWith(context.getString(R.string.vpn_config_unusable_restore)))
    }

    private fun configFailure() = Session(
        7,
        Status.Failed(FailureReason.StartFailed),
        startErrorJson =
        """{"kind":"config_invalid","summary":"private-secret","diagnostics":[{"file":"rules.dae","line":7,"message":"private-secret"}]}""",
    )

    private fun posted() = manager.activeNotifications.single().notification

    private fun assertNoRestore(notice: Notification) {
        val text = notice.extras.getString(Notification.EXTRA_BIG_TEXT)
        assertEquals(context.getString(R.string.vpn_config_unusable_at, "rules.dae", 7), text)
        assertEquals(context.getString(R.string.vpn_config_unusable_title), notice.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(notice.actions.isNullOrEmpty())
    }

    @Test
    fun structuredKindsUseLocalizedReasonsAndNeverCopyFreeText() = runBlocking {
        settings.setNotifyOnDrop(true)
        api.on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list"))
        val cases = listOf(
            "unsupported_feature" to context.getString(R.string.vpn_config_unsupported_at, "global.tproxy_port"),
            "resource_budget" to context.getString(R.string.vpn_config_over_memory),
            "tunnel_io" to context.getString(R.string.vpn_failure_tunnel_io),
            "internal" to context.getString(R.string.vpn_failure_internal),
        )
        for ((kind, detail) in cases) {
            val config = kind == "unsupported_feature" || kind == "resource_budget"
            val session = configFailure().copy(startErrorJson = """{"kind":"$kind","setting":"global.tproxy_port","summary":"private-secret"}""")
            notifications.showDrop(session, settings) { true }
            val notice = posted()
            val text = if (config) context.getString(R.string.vpn_config_with_restore, detail, context.getString(R.string.vpn_config_unusable_restore)) else detail
            assertEquals(text, notice.extras.getString(Notification.EXTRA_BIG_TEXT))
            assertEquals(config, !notice.actions.isNullOrEmpty())
        }
        assertEquals(listOf(REVISIONS, REVISIONS), api.calls.map { it.path })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun restoreReconnectsOnlyAfterSuccessForTheSameGeneration() = runTest {
        val failed = configFailure()
        val reconnects = mutableListOf<Long>()
        val recovery = ConfigRestore({ CoreOpenState.Recovery("invalid_active_revision") }, NativeRevisions(api), StandardTestDispatcher(testScheduler))
        val activation = "$REVISIONS/2/activate"
        api.on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list"))
        api.on("POST", activation, 202, HonkFixtures.body("config-replace/queued"))
        val operation = "/api/v1/operations/op-config-01"
        api.on("GET", operation, 200, HonkFixtures.body("operations/reload-complete"))
        val target = checkNotNull(recovery.offer(null))
        var current = failed
        val pending = async(start = CoroutineStart.UNDISPATCHED) { recovery.restore(7, target, { current }, reconnects::add) }
        testScheduler.runCurrent()
        assertTrue(api.calls.any { it.path == activation })
        current = failed.copy(generation = 8)
        pending.await()
        assertTrue(reconnects.isEmpty())
        current = failed
        recovery.restore(7, target, { current }, reconnects::add)
        assertEquals(listOf(7L), reconnects)
        api.on("POST", activation, 422, "{}")
        recovery.restore(7, target, { current }, reconnects::add)
        api.on("POST", activation, 202, HonkFixtures.body("config-replace/queued"))
        api.on("GET", operation, 200, HonkFixtures.body("operations/reload-running").replace("\"running\"", "\"failed\""))
        recovery.restore(7, target, { current }, reconnects::add)
        assertEquals(listOf(7L), reconnects)
        assertFalse(api.calls.any { it.path == "/api/v1/runtime" })
    }

    @Test
    fun standbyEditRejectsTheOldNotificationWithoutActivatingAnyRevision() = runTest {
        val failed = configFailure()
        val list = HonkFixtures.body("revisions/list")
        api.on("GET", REVISIONS, 200, list)
        val target = checkNotNull(restore.offer(3))
        api.on("GET", REVISIONS, 200, list.replace("\"active\": 3", "\"active\": 4"))
        restore.restore(failed.generation, target, { failed }) { error("stale notification reconnected") }
        assertTrue(api.calls.none { it.method == "POST" })
        assertEquals(null, restore.offer(3))
    }

    @Test
    fun prunedRestoreTargetIsNotReplacedByAnotherOlderRevision() = runTest {
        val failed = configFailure()
        val list = HonkFixtures.body("revisions/list")
        api.on("GET", REVISIONS, 200, list)
        val target = checkNotNull(restore.offer(null))
        api.on("GET", REVISIONS, 200, list.replace("\"revision\": 2", "\"revision\": 1"))
        restore.restore(failed.generation, target, { failed }) { error("pruned target reconnected") }
        assertTrue(api.calls.none { it.method == "POST" })
    }

    private companion object {
        const val REVISIONS = "/api/v1/x-honk/config/revisions"
    }
}
