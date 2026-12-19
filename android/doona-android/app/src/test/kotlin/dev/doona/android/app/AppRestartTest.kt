package dev.doona.android.app

import android.Manifest
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.vpn.launchIntent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val intent = restartIntent(app, connected = true)
        assertEquals(MainActivity.connectIntent(app).component, intent.component)
        assertEquals(MainActivity.ACTION_CONNECT, intent.action)
        assertTrue(intent.flags and RESTART_TASK == RESTART_TASK)

        ActivityScenario.launch<MainActivity>(intent).use {
            assertEquals(Status.Running(sinceEpochMs = 0), app.container.engine.status.value)
        }
    }

    @Test
    fun `a restart while disconnected opens the launcher activity and leaves the VPN off`() {
        val intent = restartIntent(app, connected = false)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertNotEquals(MainActivity.ACTION_CONNECT, intent.action)
        assertTrue(intent.flags and RESTART_TASK == RESTART_TASK)

        ActivityScenario.launch<MainActivity>(intent).use {
            assertEquals(Status.Stopped, app.container.engine.status.value)
        }
    }

    @Test
    fun `the launch intent names the app's own launcher activity and asks no package manager, which may rank another launcher first`() {
        val context = object : ContextWrapper(app) {
            override fun getPackageManager(): PackageManager = throw AssertionError("the launcher activity is not looked up")
        }

        val intent = launchIntent(context)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(Intent.CATEGORY_LAUNCHER in intent.categories)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `prepareRestart disconnects an active engine and clears the session mark`() = runTest {
        val engine = FakeEngine()
        engine.connect()
        assertTrue(engine.status.value is Status.Running)
        var cleared = 0
        val wasConnected = prepareRestart(engine, { cleared++ })
        assertTrue(wasConnected)
        assertEquals(Status.Stopped, engine.status.value)
        assertEquals(1, cleared)

        val wasDisconnected = prepareRestart(engine, { cleared++ })
        assertFalse(wasDisconnected)
        assertEquals(2, cleared)
    }

    private companion object {
        const val RESTART_TASK = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    }
}
