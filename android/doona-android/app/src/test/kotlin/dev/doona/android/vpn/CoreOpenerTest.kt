package dev.doona.android.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class CoreOpenerTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun concurrentManagementAndVpnOpenSharePreparationAndResult() = runBlocking {
        val core = FakeCore()
        val seeds = AtomicInteger()
        val opener = testOpener(core, folder.root, Dispatchers.IO, { seeds.incrementAndGet() }) { true }
        val api = OpenedNativeApi(opener, core)
        (0..7).map { n ->
            async(Dispatchers.IO) {
                if (n % 2 == 0) assertEquals(CoreOpenState.Live, opener.ensureOpen()) else assertEquals(404, api.call("GET", "/missing", null).status)
            }
        }.awaitAll()
        assertEquals(1, seeds.get())
        assertEquals(listOf(4 to """["192.0.2.53:53"]"""), core.opens)
    }

    @Test
    fun failedFirstImportRetriesAndRecoveryStillServesApi() = runBlocking {
        val core = FakeCore().apply { openError = IllegalStateException("private/path") }
        val opener = testOpener(core, folder.root, Dispatchers.IO) { throw IOException("settings") }
        assertEquals(CoreOpenState.Failed(INTERNAL_FAILURE), opener.ensureOpen())
        core.openError = null
        core.opened = """{"mode":"recovery","error":{"code":"invalid_active_revision"}}"""
        assertEquals(CoreOpenState.Recovery("invalid_active_revision"), opener.ensureOpen())
        assertEquals(200, OpenedNativeApi(opener, core).call("GET", "/api/v1/runtime", null).status)
        assertEquals(listOf(2, 2), core.opens.map { it.first })
    }

    @Test
    fun linkageErrorPermanentlyDisablesNativeCalls() = runBlocking {
        val core = FakeCore().apply { openError = UnsatisfiedLinkError() }
        val opener = testOpener(core, folder.root, Dispatchers.IO)
        assertTrue(opener.ensureOpen() is CoreOpenState.Failed)
        core.openError = null
        assertTrue(opener.ensureOpen() is CoreOpenState.Failed)
        assertEquals(1, core.opens.size)
    }
}
