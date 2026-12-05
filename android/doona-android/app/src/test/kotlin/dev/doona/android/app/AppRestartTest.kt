package dev.doona.android.app

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.engine.Status
import dev.doona.android.vpn.active
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVpnService

/** 實驗室's 重開 App ends the process; what it starts decides whether the tunnel that went down with it comes back. */
@RunWith(AndroidJUnit4::class)
@Config(application = FakeEngineApplication::class)
class AppRestartTest {
    private val app = ApplicationProvider.getApplicationContext<DoonaApplication>()

    @Before
    fun setUp() {
        // ActivityScenario waits for the main looper to idle, and the connected marker's pulse asks for a frame for as
        // long as it shows: these tests run with animations off, as a user with them off sees no pulse.
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowVpnService.setPrepareResult(null)
    }

    @Test
    fun `a restart while connected opens the connect entry, which connects again`() {
        val intent = checkNotNull(restartIntent(app, connected = true))
        assertEquals(MainActivity.connectIntent(app).component, intent.component)
        assertEquals(MainActivity.ACTION_CONNECT, intent.action)
        assertTrue(intent.flags and RESTART_TASK == RESTART_TASK)

        ActivityScenario.launch<MainActivity>(intent).use {
            assertEquals(Status.Running(sinceEpochMs = 0), app.container.engine.status.value)
        }
    }

    @Test
    fun `reconnect after a restart does not write a new selection`() {
        val engine = app.container.engine
        val api = app.container.nativeApi as dev.doona.android.honk.SettingsHonk
        val before = api.calls.count { it.method == "PUT" && it.path.endsWith("/selection") }
        engine.connect()

        ActivityScenario.launch<MainActivity>(checkNotNull(restartIntent(app, engine.status.value.active))).use {
            assertEquals(Status.Running(sinceEpochMs = 0), engine.status.value)
            assertEquals(before, api.calls.count { call -> call.method == "PUT" && call.path.endsWith("/selection") })
        }
    }

    @Test
    fun `a restart while disconnected opens the launcher activity and leaves the VPN off`() {
        val intent = checkNotNull(restartIntent(app, connected = false))
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertNotEquals(MainActivity.ACTION_CONNECT, intent.action)
        assertTrue(intent.flags and RESTART_TASK == RESTART_TASK)

        ActivityScenario.launch<MainActivity>(intent).use {
            assertEquals(Status.Stopped, app.container.engine.status.value)
        }
    }

    private companion object {
        const val RESTART_TASK = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    }
}
