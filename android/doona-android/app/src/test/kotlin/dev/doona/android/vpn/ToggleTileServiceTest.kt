package dev.doona.android.vpn

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.app.FakeEngineApplication
import dev.doona.android.data.settings.LanguageSettings
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.feature.activity.readMainNodeName
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = FakeEngineApplication::class)
class ToggleTileServiceTest {
    private val service = Robolectric.buildService(ToggleTileService::class.java).get()
    private val container = (service.application as FakeEngineApplication).container
    private val engine = container.engine as FakeEngine

    /** The node 活動's outbound card names for the honk the app reads. */
    private val mainNode = checkNotNull(readMainNodeName(container.nativeApi))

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
