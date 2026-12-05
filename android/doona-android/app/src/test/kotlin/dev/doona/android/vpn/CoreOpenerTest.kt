package dev.doona.android.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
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
    fun symlinkedAncestorUsesOneCanonicalDirectoryForSeedConfigAndCore() = runBlocking {
        val parent = folder.newFolder("user")
        val alias = Files.createSymbolicLink(folder.root.resolve("data").toPath(), parent.toPath()).toFile()
        val expected = parent.resolve("no_backup").canonicalFile
        val core = object : FakeCore() {
            override fun open(dataDir: String, initialConfigPath: String, workerThreads: Int, fallbackDnsJson: String): String {
                assertEquals(expected.path, dataDir)
                assertEquals(expected.resolve("initial.dae").path, initialConfigPath)
                assertTrue("data_dir: '${expected.path}'" in File(initialConfigPath).readText())
                return super.open(dataDir, initialConfigPath, workerThreads, fallbackDnsJson)
            }
        }
        val opener = testOpener(core, alias.resolve("no_backup"), Dispatchers.IO, seed = { dir ->
            assertEquals(expected, dir)
            assertTrue(dir.isDirectory)
        })
        assertEquals(CoreOpenState.Live, opener.ensureOpen())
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
        assertEquals(CoreOpenState.Failed(INTERNAL_FAILURE, incompatible = true), opener.ensureOpen())
        core.openError = null
        assertTrue(opener.ensureOpen() is CoreOpenState.Failed)
        assertEquals(1, core.opens.size)
    }

    @Test
    fun managementLinkageErrorDisablesFutureCallsAndThrowsAnExceptionNotAnError() {
        val core = object : FakeCore() {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): Nothing {
                requests += path
                throw UnsatisfiedLinkError("private path")
            }
        }
        val opener = testOpener(core, folder.root, Dispatchers.IO)
        val api = OpenedNativeApi(opener, core)
        repeat(2) { assertEquals(INTERNAL_FAILURE, assertThrows(IllegalStateException::class.java) { api.call("GET", "/catalog", null) }.message) }
        assertEquals(CoreOpenState.Failed(INTERNAL_FAILURE, incompatible = true), opener.state.value)
        assertEquals(listOf("/catalog"), core.requests)
    }
}
