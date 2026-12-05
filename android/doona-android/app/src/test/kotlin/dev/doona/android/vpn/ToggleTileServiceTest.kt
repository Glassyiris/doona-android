package dev.doona.android.vpn

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.app.FakeEngineApplication
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.SettingsHonk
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
    private val api = container.nativeApi as SettingsHonk

    @Test
    fun globalNodeComesFromHonkAndARefusedReadFallsBackToRunning() {
        val path = HonkFixtures.MODE_PATH
        api.now("GET", path, 200, """{"mode":"global","writable":true,"target":{"kind":"node","id":"n-home","name":"Home Relay","available":true}}""")
        engine.status.value = Status.Running(0)
        listen("Home Relay")
        api.now("GET", path, 503, "{}")
        listen(service.getString(R.string.vpn_status_running))
    }

    @Test
    fun ruleFallbackShowsTheResolvedLeafInsteadOfTheSelectedGroup() {
        val fixture = HonkFixtures.body("groups/rv-sample-g-Proxy")
        val group = dev.doona.android.honk.nativeJson.decodeFromString<dev.doona.android.honk.Group>(fixture)
        val id = checkNotNull(group.runtime.selection.tcp?.resolvedLeafNodeId)
        val nodes = dev.doona.android.honk.NativeCatalog(api).nodes()
        val expected = nodes.single { it.id == id }.name
        engine.status.value = Status.Running(0)
        listen(expected)
    }

    @Test
    fun nonRunningStatesShowTheirStatus() {
        for ((status, text) in listOf(Status.Starting to R.string.vpn_status_starting, Status.Stopping to R.string.vpn_status_stopping, Status.Stopped to R.string.vpn_status_stopped, Status.Failed(FailureReason.Revoked) to R.string.vpn_drop_revoked)) {
            engine.status.value = status
            listen(service.getString(text))
        }
    }

    private fun listen(expected: String) {
        service.onStartListening()
        try {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idle()
                if (service.qsTile.subtitle == expected) break
                Thread.sleep(5)
            } while (System.nanoTime() < deadline)
            assertEquals(expected, service.qsTile.subtitle)
        } finally {
            service.onStopListening()
        }
    }
}
