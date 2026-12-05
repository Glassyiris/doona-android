package dev.doona.android.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.honk.NativeApi
import dev.doona.android.testing.runBlockingWithMainLooper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AppLogLevelTest {
    @Test
    fun cancellationIsNotReturnedAsAFailedLogLevelWrite() {
        val cancelled = CancellationException("cancelled")
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): Nothing = throw cancelled
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val container = AppContainer(app, { error("no VPN needed") }, { error("no app query needed") }, { api }, Dispatchers.Unconfined)
        val thrown = assertThrows(CancellationException::class.java) { runBlockingWithMainLooper { container.logLevels.set(RvLogLevel.Debug) } }
        assertSame(cancelled, thrown.cause ?: thrown)
        assertEquals(RvLogLevel.Info, container.logLevels.level.value)
    }
}
