package dev.doona.android.feature.onboarding

import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.feature.subscriptions.ImportState
import dev.doona.android.feature.subscriptions.rvSubscription
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.ProviderKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FirstRunGateTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val imports = MutableStateFlow(ImportState())

    /** [engine]'s first run over a honk that lists [providers] (a fixture) and holds [nodes] (honk-shaped node bodies). */
    private fun TestScope.firstRun(engine: FakeEngine, nodes: String = "", providers: String = "providers/empty") = FirstRunViewModel(
        engine,
        honk(providers, nodes),
        imports,
        UnconfinedTestDispatcher(testScheduler),
    )

    private fun honk(providers: String, nodes: String = "") = FakeHonk().apply {
        on("GET", "/api/v1/providers", 200, HonkFixtures.body(providers))
        on("GET", "/api/v1/nodes", 200, """{"nodes":[$nodes],"next_cursor":null}""")
    }

    @Test
    fun `the welcome page does not show before the engine is ready, not even in the first frame`() = runTest {
        val engine = FakeEngine(subscriptions = emptyList()).apply { ready.value = false }
        val vm = firstRun(engine, listOf("direct", "block").joinToString { """{"id":"$it","name":"$it","protocol":"$it","subscription_tag":null,"provider_id":null,"group_ids":[],"health":[]}""" })
        assertEquals("the first value, before anyone collects", false, vm.welcome.value)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.welcome.collect { seen += it } }
        engine.ready.value = true
        assertEquals(listOf(false, true), seen)
    }

    @Test
    fun `honk's subscriptions decide, not the engine's`() = runTest {
        val saved = firstRun(FakeEngine(subscriptions = emptyList()), providers = "providers/list")
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { saved.welcome.collect {} }
        assertEquals(false, saved.welcome.value)

        val none = firstRun(FakeEngine())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { none.welcome.collect {} }
        assertEquals("the engine's subscriptions are not read", true, none.welcome.value)
    }

    @Test
    fun `the first subscription an import adds to honk ends the first run`() = runTest {
        val honk = honk("providers/empty")
        val vm = FirstRunViewModel(FakeEngine(subscriptions = emptyList()), honk, imports, UnconfinedTestDispatcher(testScheduler))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.welcome.collect {} }
        assertEquals(true, vm.welcome.value)
        honk.on("GET", "/api/v1/providers", 200, HonkFixtures.body("providers/list"))
        imports.value = ImportState(added = rvSubscription(NativeCatalog(honk).providers().single { it.kind == ProviderKind.Subscription }))
        assertEquals(false, vm.welcome.value)
    }

    @Test
    fun `coming back after the last subscription was removed brings the welcome page`() = runTest {
        val honk = honk("providers/list")
        val vm = FirstRunViewModel(FakeEngine(subscriptions = emptyList()), honk, imports, UnconfinedTestDispatcher(testScheduler))
        val activity = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.welcome.collect {} }
        assertEquals(false, vm.welcome.value)
        activity.cancel()
        honk.on("GET", "/api/v1/providers", 200, HonkFixtures.body("providers/empty"))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.welcome.collect {} }
        assertEquals("活動 collects again and reads honk", true, vm.welcome.value)
    }

    @Test
    fun `a failed honk read shows no welcome page`() = runTest {
        val vm = FirstRunViewModel(FakeEngine(subscriptions = emptyList()), FakeHonk(), imports, UnconfinedTestDispatcher(testScheduler))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.welcome.collect {} }
        assertEquals(false, vm.welcome.value)
    }

    @Test
    fun `nodes written into the configuration keep 活動 with no subscription`() = runTest {
        val static = """{"id":"n-1","name":"home","protocol":"vless","subscription_tag":null,"provider_id":"inline","group_ids":[],"health":[]}"""
        val vm = firstRun(FakeEngine(subscriptions = emptyList()), static)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.welcome.collect {} }
        assertEquals(false, vm.welcome.value)
    }

    @Test
    fun `no node known yet, or nodes there, means no welcome page`() {
        assertEquals(false, showsWelcome(ready = true, subscriptions = 0, anyNode = null, status = Status.Stopped))
        assertEquals(false, showsWelcome(ready = true, subscriptions = 0, anyNode = true, status = Status.Stopped))
    }

    @Test
    fun `a running tunnel keeps 活動 after the last subscription is removed`() {
        assertEquals(false, showsWelcome(ready = true, subscriptions = 0, anyNode = false, status = Status.Running(0)))
        assertEquals(false, showsWelcome(ready = true, subscriptions = 0, anyNode = false, status = Status.Starting))
        assertEquals(false, showsWelcome(ready = true, subscriptions = 0, anyNode = false, status = Status.Stopping))
        assertEquals(true, showsWelcome(ready = true, subscriptions = 0, anyNode = false, status = Status.Stopped))
        assertEquals(true, showsWelcome(ready = true, subscriptions = 0, anyNode = false, status = Status.Failed(FailureReason.StartFailed)))
        assertEquals(false, showsWelcome(ready = false, subscriptions = 0, anyNode = false, status = Status.Stopped))
    }
}
