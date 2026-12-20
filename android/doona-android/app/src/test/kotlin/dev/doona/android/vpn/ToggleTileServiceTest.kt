package dev.doona.android.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Looper
import android.service.quicksettings.Tile
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.app.FakeEngineApplication
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.feature.activity.readMainOutbound
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(AndroidJUnit4::class)
@Config(application = FakeEngineApplication::class)
class ToggleTileServiceTest {
    private val service = Robolectric.buildService(ToggleTileService::class.java).get()
    private val container get() = (service.application as FakeEngineApplication).container
    private val engine get() = container.engine as FakeEngine

    /** The node 活動's outbound card names for the honk the app reads. */
    private val mainNode by lazy { checkNotNull(readMainOutbound(container.nativeApi).node) }

    @Test
    fun runningShowsTheNodeHonkUses() = withListening {
        engine.status.value = Status.Running(0)
        assertSubtitle(mainNode)
    }

    @Test
    @Config(sdk = [31], qualifiers = "en")
    fun languageUpdatesTheVisibleTileWithoutAStatusChange() = withListening {
        engine.status.value = Status.Starting
        assertSubtitle("Connecting…")
        LanguageSettings.setLanguageTags(service, "zh-TW")
        assertSubtitle("連線中…")
        engine.status.value = Status.Running(0)
        assertSubtitle(mainNode)
        LanguageSettings.setLanguageTags(service, "")
        engine.status.value = Status.Starting
        assertSubtitle("Connecting…")
    }

    @Test
    fun nonRunningStatesShowTheirStatus() = withListening {
        val cases = listOf(
            Status.Starting to R.string.vpn_status_starting,
            Status.Stopping to R.string.vpn_status_stopping,
            Status.Stopped to R.string.vpn_status_stopped,
            Status.Failed(FailureReason.StartFailed) to R.string.vpn_status_failed,
            Status.Failed(FailureReason.Revoked) to R.string.vpn_drop_revoked,
        )
        for ((status, text) in cases) {
            engine.status.value = status
            assertSubtitle(service.getString(text))
        }
    }

    @Test
    @Config(application = TestVpnApplication::class, shadows = [NeverPrepareVpn::class])
    fun tappingDuringRevocationDoesNotPrepareVpnAndTheTileIsUnavailable() {
        val app = service.application as TestVpnApplication
        val controller = (app.container.engine as ServiceEngine).controller
        val host = FakeHost()
        val finishTakeover = CompletableDeferred<Unit>()
        try {
            controller.start(host, checkNotNull(controller.requestStart()))
            runBlocking { withTimeout(5_000) { controller.status.first { it is Status.Running } } }
            controller.revoke(host) {
                finishTakeover.await()
                true
            }

            withListening {
                service.onClick()
                assertSubtitle(service.getString(R.string.vpn_status_stopping))
                assertEquals(Tile.STATE_UNAVAILABLE, service.qsTile.state)
            }
        } finally {
            finishTakeover.complete(Unit)
            runBlocking { app.scope.coroutineContext.job.cancelAndJoin() }
        }
    }

    private inline fun withListening(block: () -> Unit) {
        service.onStartListening()
        try {
            block()
        } finally {
            service.onStopListening()
        }
    }

    private fun assertSubtitle(expected: String) {
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(expected, service.qsTile.subtitle)
    }
}

@Implements(android.service.quicksettings.TileService::class)
class LockedTile {
    lateinit var afterUnlock: Runnable

    @Implementation
    fun isLocked() = true

    @Implementation
    fun unlockAndRun(action: Runnable) {
        afterUnlock = action
    }
}

@Implements(VpnService::class)
class NeverPrepareVpn {
    companion object {
        @JvmStatic
        @Implementation
        fun prepare(context: Context): Intent? = error("A stopping VPN must not request consent")
    }
}
