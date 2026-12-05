package dev.doona.android.vpn

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.network.BootstrapDns
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
// A plain application: DoonaApplication would open an engine of its own.
@Config(application = Application::class)
class ServiceEngineTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val core = FakeCore()
    private val requested = CopyOnWriteArrayList<Long>()
    private val honk = FakeHonk().apply {
        on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list"))
        on("POST", "$REVISIONS/2/activate", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-sample"))
    }

    /** Each 設定無法使用 for honk opened in recovery: whether it offered the restore. */
    private val recoveries = CopyOnWriteArrayList<Boolean>()

    /** Sends a requested start to the service; the system may find none or refuse it. */
    @Volatile
    private var dispatch: (Long) -> Boolean = { requested.add(it) }
    private val perAppFile by lazy { folder.root.resolve("per_app.preferences_pb") }
    private val perAppStore by lazy { PerAppSettings.store(scope) { perAppFile } }

    /** Fails the next read of the per-app policy, as a disk error would. */
    @Volatile
    private var failNextRead = false

    /** Released for each per-app policy the store hands the engine, before the engine decodes it. */
    private val perAppReads = Semaphore(0)

    /** Runs once the store has written, then the writer reaches a cancellation point, as when its caller leaves meanwhile. */
    @Volatile
    private var afterWrite: (() -> Unit)? = null

    private val engine by lazy {
        val opener = CoreOpener(core, { folder.root }, Dispatchers.IO, testHonkFiles())
        val store = object : DataStore<Preferences> by perAppStore {
            override val data = flow {
                if (failNextRead) {
                    failNextRead = false
                    throw IOException("read")
                }
                emitAll(perAppStore.data.onEach { perAppReads.release() })
            }

            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                val written = perAppStore.updateData(transform)
                afterWrite?.let { hook ->
                    afterWrite = null
                    hook()
                    yield()
                }
                return written
            }
        }
        val perAppSettings = PerAppSettings(store)
        val controller = TunnelController(core, opener, { perAppSettings.perApp.first() }, scope, killProcess = {}, endDebugCapture = {}, expireDebugCapture = { null })
        ServiceEngine(
            core,
            opener,
            controller,
            perAppSettings,
            MutableStateFlow(NetworkState()),
            { dispatch(it) },
            { honk },
            { recoveries += it },
            Dispatchers.IO,
            scope,
            perAppRetryMs = 50,
            healthIntervalMs = 50,
        )
    }

    @After
    fun tearDown() = scope.cancel()

    private fun <T> eventually(read: () -> T, want: T) = runBlocking { withTimeout(5_000) { while (read() != want) delay(10) } }

    /** Connects with the service taking the start at once; the controller runs. */
    private suspend fun connected(): Long {
        engine.connect()
        val generation = requested.last()
        assertTrue(engine.controller.start(StartHost(installed = setOf("a")), generation))
        withTimeout(5_000) { engine.status.first { it.ended || it is Status.Running } }
        return generation
    }

    @Test
    fun aSecondTapBeforeTheServiceRunsDisconnects() = runBlocking {
        scope.launch(Dispatchers.IO.limitedParallelism(1)) { engine.controller.run() }
        engine.connect()
        assertEquals(Status.Starting, engine.status.value)
        engine.connect()
        assertEquals(1, requested.size)
        engine.disconnect()
        // The service's start intent arrives after the disconnect.
        assertFalse(engine.controller.start(NoHost, requested.single()))
        withTimeout(5_000) { engine.status.first { it == Status.Stopped } }
        Unit
    }

    @Test
    fun aStartWithNoServiceToTakeItEnds() = runBlocking {
        scope.launch(Dispatchers.IO.limitedParallelism(1)) { engine.controller.run() }
        dispatch = { false }
        engine.connect()
        withTimeout(5_000) { engine.status.first { it == Status.Stopped } }
        Unit
    }

    @Test
    fun aStartTheSystemRefusesEnds() = runBlocking {
        scope.launch(Dispatchers.IO.limitedParallelism(1)) { engine.controller.run() }
        dispatch = { throw SecurityException("refused") }
        assertThrows(SecurityException::class.java) { engine.connect() }
        withTimeout(5_000) { engine.status.first { it == Status.Stopped } }
        Unit
    }

    @Test
    fun aMissingLibraryFailsTheEngineInsteadOfCrashingIt() = runBlocking {
        // The JVM has no libdoonacore.so, as when packaging dropped it.
        val engine = ServiceEngine.create(ApplicationProvider.getApplicationContext(), { honk }, endDebugCapture = {}, expireDebugCapture = { null })
        withTimeout(5_000) { engine.ready.first { it } }
        assertEquals(Status.Failed(FailureReason.StartFailed), engine.status.value)
    }

    @Test
    fun honkOpenedInRecoveryOffersTheRestoreOnlyWithAnEarlierRevision() = runBlocking {
        core.state = HonkState.RECOVERY
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        withTimeout(5_000) { engine.ready.first { it } }
        assertEquals(listOf(true), recoveries)
        assertEquals(Status.Stopped, engine.status.value)
        assertTrue("recovery activates nothing by itself", honk.calls.none { it.method == "POST" })

        honk.on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list").replace("\"active\": 3", "\"active\": 1"))
        assertFalse(engine.restorable())
    }

    @Test
    fun aRestoreAtColdStartWithTheVpnOffDoesNotConnect() = runBlocking {
        core.state = HonkState.RECOVERY
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        withTimeout(5_000) { engine.ready.first { it } }
        core.state = HonkState.STANDBY
        engine.restorePrevious(VpnNotifications.NO_SESSION)
        eventually({ honk.calls.any { it.path == "$REVISIONS/2/activate" } }, true)
        delay(200)
        assertTrue(requested.isEmpty())
        assertEquals(Status.Stopped, engine.status.value)
    }

    @Test
    fun aRestoreReconnectsTheStartHonkRefusedWhileItIsTheLatest() = runBlocking {
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        core.startError = REFUSAL
        val failed = connected()
        assertEquals(REFUSAL, engine.controller.session.value.startError)
        core.startError = null
        engine.restorePrevious(failed)
        eventually({ requested.size }, 2)
    }

    @Test
    fun aRestoreForASessionTheUserReplacedDoesNotConnect() = runBlocking {
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        core.startError = REFUSAL
        val failed = connected()
        engine.connect()
        engine.disconnect()
        withTimeout(5_000) { engine.status.first { it == Status.Stopped } }
        engine.restorePrevious(failed)
        eventually({ honk.calls.any { it.path == "$REVISIONS/2/activate" } }, true)
        delay(200)
        assertEquals(2, requested.size)
        assertEquals(Status.Stopped, engine.status.value)
    }

    @Test
    fun aRestoreRunsOnlyWhenAsked() = runBlocking {
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        core.startError = REFUSAL
        connected()
        delay(200)
        assertTrue(honk.calls.none { it.method == "POST" })
    }

    @Test
    fun honkFoundFailedWhileRunningStopsTheSession() = runBlocking {
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        connected()
        core.state = HonkState.FAILED
        assertEquals(Status.Failed(FailureReason.CoreStopped), withTimeout(5_000) { engine.status.first { it is Status.Failed } })
        assertEquals(listOf("start", "stop"), core.events)
    }

    @Test
    fun trafficShowsHonksRatesWhileRunningAndNothingWithoutThem() = runBlocking {
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        val watcher = launch(Dispatchers.IO) { engine.traffic.collect {} }
        assertEquals(null, engine.traffic.value)
        connected()
        assertEquals(Traffic(47_617, 1_981_209), withTimeout(5_000) { engine.traffic.first { it != null } })
        val body = HonkFixtures.body("runtime/runtime-sample")
        honk.on("GET", "/api/v1/runtime", 200, body.replace("\"upload_bytes_per_second\": \"47617\"", "\"upload_bytes_per_second\": null"))
        withTimeout(5_000) { engine.traffic.first { it == null } }
        watcher.cancel()
    }

    @Test
    fun aSaveShowsThePolicyThatRepairedTheFile() = runBlocking {
        perAppFile.writeBytes(ByteArray(0))
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        assertTrue("the settings read the damaged file", perAppReads.tryAcquire(5, TimeUnit.SECONDS))
        val saved = PerApp(AppPolicy.OnlyListed, setOf("a"))
        assertTrue(engine.setPerApp(saved).isSuccess)
        assertEquals(saved, engine.settings.value.perApp)
    }

    @Test
    fun aSaveTheCallerLeavesAfterTheWriteIsStillShownAndRebuilt() = runBlocking {
        engine.connect()
        val requestedStart = requested.single()
        // The controller does not run: a session that took a host is all a rebuild needs to be requested.
        assertTrue(engine.controller.start(NoHost, requestedStart))
        val saved = PerApp(AppPolicy.OnlyListed, setOf("a"))
        val caller = launch(Dispatchers.IO, start = CoroutineStart.LAZY) { engine.setPerApp(saved) }
        afterWrite = { caller.cancel() }
        caller.start()
        caller.join()

        assertEquals(saved, PerAppSettings(perAppStore).perApp.first())
        withTimeout(5_000) { engine.settings.first { it.perApp == saved } }
        val rebuild = withTimeout(5_000) { engine.controller.session.first { it.generation > requestedStart } }
        assertEquals("the rebuild was requested", requestedStart + 1, rebuild.generation)
    }

    @Test
    fun aSaveWaitsForTheRebuildItAsksFor() = runBlocking {
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        engine.connect()
        assertTrue(engine.controller.start(StartHost(installed = setOf("a")), requested.single()))
        withTimeout(5_000) { engine.status.first { it is Status.Running } }
        val before = engine.controller.session.value.generation

        assertTrue(engine.setPerApp(PerApp(AppPolicy.OnlyListed, setOf("a"))).isSuccess)
        // The tunnel was Running before the save too, so only a newer session that is Running shows the save waited for it.
        val after = engine.controller.session.value
        assertTrue("the save rebuilt the session: generation ${after.generation} after $before", after.generation > before)
        assertTrue("the rebuilt tunnel is up when the save returns, not still ${after.status}", after.status is Status.Running)
    }

    @Test
    fun aSaveWithNoTunnelToRebuildSucceedsAtOnce() = runBlocking {
        assertTrue(engine.setPerApp(PerApp(AppPolicy.ExceptListed, setOf("a"))).isSuccess)
    }

    @Test
    fun thePolicyIsLoadedOnceItHasBeenRead() = runBlocking {
        val stored = PerApp(AppPolicy.OnlyListed, setOf("a"))
        PerAppSettings(perAppStore).update { stored }
        assertFalse("before the engine reads it", engine.perAppLoaded.value)
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        withTimeout(5_000) { engine.perAppLoaded.first { it } }
        assertEquals(stored, engine.settings.value.perApp)
    }

    @Test
    fun anUnreadablePolicyIsLoadedToo() = runBlocking {
        // A save has to be possible then: it is what repairs the file.
        perAppFile.writeBytes(ByteArray(0))
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        withTimeout(5_000) { engine.perAppLoaded.first { it } }
        assertEquals(PerApp(), engine.settings.value.perApp)
    }

    @Test
    fun aSaveLoadsThePolicyToo() = runBlocking {
        assertFalse(engine.perAppLoaded.value)
        assertTrue(engine.setPerApp(PerApp(AppPolicy.ExceptListed)).isSuccess)
        assertTrue(engine.perAppLoaded.value)
    }

    @Test
    fun theSettingsFollowThePolicyAgainAfterAFailedRead() = runBlocking {
        val stored = PerApp(AppPolicy.OnlyListed, setOf("a"))
        PerAppSettings(perAppStore).update { stored }
        failNextRead = true
        engine.launch(Dispatchers.IO.limitedParallelism(1))
        withTimeout(5_000) { engine.settings.first { it.perApp == stored } }
        Unit
    }

    /** A host that builds a tun for any routing; [installed] are the packages the device has. */
    internal class StartHost(private val installed: Set<String>) : TunHost {
        override val selfPackage = "dev.doona.android"

        override fun installed(packages: Set<String>) = packages intersect installed

        override fun bootstrapDns() = BootstrapDns(null, emptyList())

        override val protector = SocketProtector { true }

        override fun establish(routing: AppRouting, mtu: Int): Tun = object : Tun {
            override val fd = 3

            override fun close() = Unit
        }
    }

    private object NoHost : TunHost {
        override val selfPackage = "dev.doona.android"

        override fun installed(packages: Set<String>) = error("unused")

        override fun bootstrapDns() = error("unused")

        override val protector get() = error("unused")

        override fun establish(routing: AppRouting, mtu: Int) = error("unused")
    }

    private companion object {
        const val REVISIONS = "/api/v1/x-honk/config/revisions"
        const val REFUSAL = """{"kind":"config_invalid","message":"bad"}"""
    }
}
