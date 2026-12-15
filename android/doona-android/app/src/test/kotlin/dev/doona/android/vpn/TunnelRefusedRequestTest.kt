package dev.doona.android.vpn

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.engine.PerApp
import dev.doona.android.report.AppEvents
import dev.doona.android.report.VpnStopCause
import dev.doona.android.report.safeAppEventText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A connect or disconnect the controller drops leaves one event line with the status and generation it saw. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TunnelRefusedRequestTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val core = FakeCore()
    private val controller = TunnelController(
        core,
        CoreOpener(core, { folder.root }, Dispatchers.IO, testHonkFiles()),
        { PerApp() },
        scope,
        killProcess = { error("unexpected watchdog") },
        endDebugCapture = {},
        expireDebugCapture = { null },
    )

    @Before
    fun clearEvents() = AppEvents.clear()

    @After
    fun tearDown() = scope.cancel()

    private fun refusals() = AppEvents.snapshot().map { it.text }.filter { "refused" in it }

    @Test
    fun aDisconnectWithNothingToStopWritesOneLine() {
        controller.stop()
        assertEquals(listOf("disconnect refused cause=InApp status=Stopped generation=0"), refusals())
    }

    @Test
    fun aDisconnectForAnOlderRequestWritesOneLineWithItsCause() {
        assertNotNull(controller.requestStart())
        controller.stop(VpnStopCause.Notification, expectedRequest = 99)
        assertEquals(listOf("disconnect refused cause=Notification status=Starting generation=1"), refusals())
    }

    @Test
    fun aConnectWhileStartingWritesOneLine() {
        assertNotNull(controller.requestStart())
        assertNull(controller.requestStart())
        assertEquals(listOf("connect refused status=Starting generation=1"), refusals())
    }

    @Test
    fun everyRefusalLineSurvivesTheReportScrubber() {
        controller.stop(VpnStopCause.QuickTile)
        assertNotNull(controller.requestStart())
        assertNull(controller.requestStart())
        val lines = refusals()
        assertEquals(2, lines.size)
        assertEquals(lines, lines.map(::safeAppEventText))
        val ignored = "service start ignored requested=7"
        assertEquals(ignored, safeAppEventText(ignored))
    }
}
