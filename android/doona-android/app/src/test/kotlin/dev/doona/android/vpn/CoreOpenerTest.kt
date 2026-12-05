package dev.doona.android.vpn

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.geo.GeoAssets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.Executors

/** What the opener writes and hands honk's `open`, once per process (plan D2, D3, D4, D10). */
@RunWith(AndroidJUnit4::class)
class CoreOpenerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val core = FakeCore()

    private fun opener(files: HonkFiles = testHonkFiles(), performanceMode: suspend () -> Boolean = { false }) =
        CoreOpener(core, { folder.root }, Dispatchers.IO, files, performanceMode)

    @Test
    fun `honk opens on its data and crash directories with initial dae beside its store`() {
        val opener = opener()
        assertNull(opener.state.value)
        assertEquals(CoreState.Ready, runBlocking { opener.open() })
        val data = folder.root.canonicalFile.resolve("honk")
        assertEquals(listOf(FakeCore.Open(data.path, folder.root.canonicalFile.resolve("crash").path, data.resolve("initial.dae").path, 2)), core.opens)
        assertEquals(CoreState.Ready, opener.state.value)
    }

    @Test
    fun `initial dae is the head with the data directory in it and then the template, with no temporary file left`() {
        runBlocking { opener().open() }
        val data = folder.root.canonicalFile.resolve("honk")
        assertEquals("global { data_dir: '${data.path}' }\nrouting { fallback: direct }", data.resolve("initial.dae").readText())
        assertEquals(listOf("initial.dae"), data.list()!!.toList())
    }

    @Test
    fun `each open writes initial dae again`() {
        val data = folder.root.canonicalFile.resolve("honk").apply { mkdirs() }
        data.resolve("initial.dae").writeText("left by an older build")
        data.resolve("initial.dae.tmp").writeText("cut short")
        runBlocking { opener().open() }
        assertEquals("global { data_dir: '${data.path}' }\nrouting { fallback: direct }", data.resolve("initial.dae").readText())
        assertFalse(data.resolve("initial.dae.tmp").exists())
    }

    @Test
    fun `a complete unmarked geo pair survives opening an upgraded app`() {
        val data = folder.root.resolve("honk").apply { mkdirs() }
        for (name in listOf("geoip.dat", "geosite.dat")) data.resolve(name).writeText("online-$name")
        val geo = GeoAssets { path ->
            check(path == "geo/pins.json")
            ("""{"release_date":"2026-12-01","files":{"geoip.dat":{"size_bytes":1,"sha256":"${"0".repeat(64)}"},"geosite.dat":{"size_bytes":1,"sha256":"${"1".repeat(64)}"}}}""").byteInputStream()
        }
        assertEquals(CoreState.Ready, runBlocking { opener(HonkFiles(geo, head = { "" }, template = { "" })).open() })
        for (name in listOf("geoip.dat", "geosite.dat")) assertEquals("online-$name", data.resolve(name).readText())
        assertFalse(data.resolve(".geo-seed-marker").exists())
    }

    @Test
    fun `performance mode gives honk four worker threads and an unreadable one two`() {
        runBlocking { opener { true }.open() }
        assertEquals(4, core.opens.single().workerThreads)
        core.opens.clear()
        runBlocking { CoreOpener(core, { folder.root }, Dispatchers.IO, testHonkFiles()) { throw IOException("corrupt") }.open() }
        assertEquals(2, core.opens.single().workerThreads)
    }

    @Test
    fun `honk opens once and a later call returns the first outcome`() {
        val opener = opener()
        runBlocking {
            opener.open()
            core.openError = """{"kind":"internal"}"""
            assertEquals(CoreState.Ready, opener.open())
        }
        assertEquals(1, core.opens.size)
    }

    @Test
    fun `honk's refusal fails the open with its JSON and a missing library fails it with none`() {
        core.openError = """{"kind":"config_invalid","message":"bad"}"""
        assertEquals(CoreState.Failed("""{"kind":"config_invalid","diagnostics":[]}"""), runBlocking { opener().open() })
        core.openError = null
        core.openThrows = UnsatisfiedLinkError("open")
        val opener = opener()
        assertEquals(CoreState.Failed(null, incompatible = true), runBlocking { opener.open() })
        core.openThrows = null
        assertEquals(CoreState.Failed(null, incompatible = true), runBlocking { opener.open() })
    }

    @Test
    fun aTransientFailureCanOpenAgainButAnApiLinkageErrorDisablesTheCore() = runBlocking {
        val opener = opener()
        core.openThrows = IOException("unavailable")
        assertEquals(CoreState.Failed(null), opener.open())
        core.openThrows = null
        var calls = 0
        val api = OpenedNativeApi(opener) {
            calls++
            throw UnsatisfiedLinkError("missing api")
        }
        repeat(2) { assertThrows(IllegalStateException::class.java) { api.call("GET", "/api/v1/config", null) } }
        assertEquals(1, calls)
        assertEquals(2, core.opens.size)
        assertEquals(CoreState.Failed(null, incompatible = true), opener.state.value)
    }

    @Test
    fun `honk in recovery opens as recovery and a refresh after the restore makes it ready`() {
        core.state = HonkState.RECOVERY
        val opener = opener()
        assertEquals(CoreState.Recovery, runBlocking { opener.open() })
        runBlocking { opener.refresh() }
        assertEquals(CoreState.Recovery, opener.state.value)
        core.state = HonkState.STANDBY
        runBlocking { opener.refresh() }
        assertEquals(CoreState.Ready, opener.state.value)
    }

    @Test
    fun `the data directory is asked for on the IO dispatcher`() {
        var ioThread: Thread? = null
        val io = Executors.newSingleThreadExecutor { Thread(it).also { thread -> ioThread = thread } }
        try {
            var askedOn: Thread? = null
            val opener = CoreOpener(core, { folder.root.also { askedOn = Thread.currentThread() } }, io.asCoroutineDispatcher(), testHonkFiles())
            runBlocking { opener.open() }
            assertSame(ioThread, askedOn)
        } finally {
            io.shutdown()
        }
    }
}
