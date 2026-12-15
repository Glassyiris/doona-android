package dev.doona.android.feature.settings

import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeEngine
import dev.doona.android.feature.model.RvGeoKind
import dev.doona.android.feature.model.RvGeoOrigin
import dev.doona.android.feature.model.RvGeoUpdate
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeSettings
import dev.doona.android.honk.SettingsHonk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId

private const val SETTINGS = "/api/v1/runtime/settings"
private const val MIRROR = "https://mirror.example/geoip.dat"
private const val UNAVAILABLE = """{"error":{"code":"temporarily_unavailable","message":"honk is starting."},"request_id":"r3"}"""

/** GeoIP/GeoSite's page over honk's contract examples: what it reads, what its edits send and what it refuses. */
@OptIn(ExperimentalCoroutinesApi::class)
class GeoDataViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.vm(honk: SettingsHonk): GeoDataViewModel {
        val io = UnconfinedTestDispatcher(testScheduler)
        val vm = GeoDataViewModel(FakeEngine(Status.Running(0)), NativeSettings(honk) { ZoneId.of("UTC") }, io)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        return vm
    }

    private fun running() = SettingsHonk.running().on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))

    private fun GeoDataViewModel.typed(url: String, kind: RvGeoKind = RvGeoKind.GeoIp) {
        adding(GeoAdding(kind, url))
        add()
    }

    @Test
    fun thePageReadsTheFilesAndTheSourcesAndItsDraftStartsAsHonksLists() = runTest {
        val state = vm(running()).uiState.value
        val sources = checkNotNull(state.sources)

        assertEquals(2, state.details?.files?.size)
        assertEquals(RvGeoOrigin.Default, sources.origin)
        assertEquals(4, sources.max)
        assertEquals(GeoLists(sources.geoip, sources.geosite), state.draft)
        assertFalse(state.changed)
        assertTrue(state.connected)
    }

    @Test
    fun anAddressGoesToTheEndOfItsListInTheDraftAndSaveSendsOnlyTheListThatChanged() = runTest {
        val honk = running()
        val vm = vm(honk)

        vm.typed(" $MIRROR ")

        val added = vm.uiState.value
        assertEquals(MIRROR, added.draft?.geoip?.last())
        assertEquals(added.sources?.geosite, added.draft?.geosite)
        assertNull(added.adding)
        assertTrue(added.changed)

        vm.save()

        val expected = """{"geodata":{"geoip":{"urls":["https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/release/geoip.dat","https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat","$MIRROR"]}}}"""
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(honk.calls.single { it.method == "PATCH" }.body!!))
        assertTrue(vm.uiState.value.saved)
    }

    @Test
    fun nothingIsEditedOrSentAgainWhileASaveIsInFlight() = runTest {
        val honk = running()
        val io = StandardTestDispatcher(testScheduler)
        val vm = GeoDataViewModel(FakeEngine(Status.Running(0)), NativeSettings(honk) { ZoneId.of("UTC") }, io)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        vm.typed(MIRROR)
        val edited = vm.uiState.value.draft

        vm.save()
        assertTrue(vm.uiState.value.writing)
        vm.save()
        vm.reset()
        vm.typed("https://other.example/geoip.dat")
        vm.remove(RvGeoKind.GeoIp, MIRROR)
        assertEquals(edited, vm.uiState.value.draft)
        assertNull(vm.uiState.value.adding)

        advanceUntilIdle()

        assertFalse(vm.uiState.value.writing)
        assertEquals(1, honk.calls.count { it.method == "PATCH" })
        val urls = checkNotNull(edited).geoip.joinToString(",") { "\"$it\"" }
        assertEquals(Json.parseToJsonElement("""{"geodata":{"geoip":{"urls":[$urls]}}}"""), Json.parseToJsonElement(honk.calls.single { it.method == "PATCH" }.body!!))
    }

    @Test
    fun whatASaveSentStaysTheDraftAndHonksListsWhenTheReadAfterItFails() = runTest {
        val honk = running().on("GET", SETTINGS, 503, UNAVAILABLE)
        val vm = vm(honk)
        val before = checkNotNull(vm.uiState.value.sources)
        vm.typed(MIRROR)

        vm.save()

        val state = vm.uiState.value
        assertEquals(before.geoip + MIRROR, state.draft?.geoip)
        assertEquals(before.geoip + MIRROR, state.sources?.geoip)
        assertEquals(RvGeoOrigin.Custom, state.sources?.origin)
        assertFalse(state.changed)
        assertEquals(ErrorCode.Busy, state.readFailure)
        assertTrue(state.saved)
    }

    @Test
    fun aListCanBeEmptiedInTheDraftButAnEmptyDraftIsNotSaved() = runTest {
        val honk = running()
        val vm = vm(honk)
        val geoip = checkNotNull(vm.uiState.value.draft).geoip

        geoip.forEach { vm.remove(RvGeoKind.GeoIp, it) }
        vm.save()

        assertEquals(emptyList<String>(), vm.uiState.value.draft?.geoip)
        assertTrue(vm.uiState.value.changed)
        assertFalse(vm.uiState.value.canSave)
        assertTrue(honk.calls.none { it.method == "PATCH" })

        vm.typed(MIRROR)
        assertTrue(vm.uiState.value.canSave)
    }

    @Test
    fun resetSendsNullAndSaysTheNewSourcesWaitForTheNextUpdate() = runTest {
        val honk = running()
        val vm = vm(honk)

        vm.reset()

        assertEquals(Json.parseToJsonElement("""{"geodata":null}"""), Json.parseToJsonElement(honk.calls.single { it.method == "PATCH" }.body!!))
        assertTrue(vm.uiState.value.saved)
    }

    @Test
    fun anAddressTheSchemaRefusesChangesNothing() = runTest {
        val vm = vm(running())

        vm.typed("ftp://mirror.example/geoip.dat")

        assertFalse(vm.uiState.value.changed)
        assertEquals(GeoAdding(RvGeoKind.GeoIp, "ftp://mirror.example/geoip.dat"), vm.uiState.value.adding)
    }

    @Test
    fun honksRefusalStaysOnThePageWithItsWordsAndKeepsTheDraft() = runTest {
        val honk = running().now("PATCH", SETTINGS, 400, """{"error":{"code":"invalid_request","message":"geodata.geoip.urls[2] is not reachable."},"request_id":"r1"}""")
        val vm = vm(honk)
        vm.typed(MIRROR)

        vm.save()

        val state = vm.uiState.value
        assertEquals(GeoDataFailure.Save(ErrorCode.InvalidArgument, "geodata.geoip.urls[2] is not reachable."), state.failure)
        assertTrue(state.changed)
        assertFalse(state.saved)
    }

    @Test
    fun aConflictReadsHonksListsAgainButKeepsTheListsTheUserEdited() = runTest {
        val honk = running().now("PATCH", SETTINGS, 409, """{"error":{"code":"state_conflict","message":"A group is gone."},"request_id":"r2"}""")
        val vm = vm(honk)
        val before = checkNotNull(vm.uiState.value.sources)
        vm.typed(MIRROR)
        // honk's GeoSite list moved meanwhile: the list nobody edited follows it, the edited GeoIP list stays.
        val moved = "https://honk-new.example/geosite.dat"
        honk.now("GET", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS.replace("https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat", moved))

        vm.save()

        val state = vm.uiState.value
        assertEquals(GeoDataFailure.Save(ErrorCode.Conflict, null), state.failure)
        assertEquals(before.geoip + MIRROR, state.draft?.geoip)
        assertEquals(state.sources?.geosite, state.draft?.geosite)
        assertTrue(moved in state.draft?.geosite.orEmpty())
        assertTrue(state.changed)
        assertFalse(state.writing)
    }

    @Test
    fun nothingIsEditedBetweenAResetsAnswerAndTheReadAfterIt() = runTest {
        val honk = running()
        val vm = vm(honk)
        val settingsReads = { honk.calls.count { it.method == "GET" && it.path == SETTINGS } }
        val before = settingsReads()
        var armed = false
        // Every state seen after the reset began and before the read after it reaches honk tries to add an address.
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect { if (armed && settingsReads() == before) vm.typed(MIRROR) }
        }

        armed = true
        vm.reset()

        val state = vm.uiState.value
        assertFalse(state.writing)
        assertFalse(state.changed)
        assertTrue(MIRROR !in state.draft?.geoip.orEmpty())
    }

    @Test
    fun honkNotTakingTheRequestNowIsNotAnotherChangeBeingApplied() = runTest {
        val vm = vm(running().now("PATCH", SETTINGS, 503, UNAVAILABLE))
        vm.typed(MIRROR)

        vm.save()

        assertEquals(GeoDataFailure.Save(ErrorCode.Busy, null, unavailable = true), vm.uiState.value.failure)
        assertTrue(vm.uiState.value.changed)
    }

    @Test
    fun anUpdateThatRunsIsFollowedAndNotAskedForAgain() = runTest {
        val running = SettingsHonk.GEODATA.replace("\"updating\": false", "\"updating\": true")
        val honk = running().now("GET", "/api/v1/geodata", 200, running).on("GET", "/api/v1/geodata", 200, running).on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
        val vm = vm(honk)

        assertEquals(RvGeoUpdate.Updating, vm.uiState.value.update)
        assertTrue(vm.uiState.value.updating)
        vm.update()
        advanceUntilIdle()

        assertEquals(RvGeoUpdate.Latest, vm.uiState.value.update)
        assertFalse(vm.uiState.value.updating)
        assertTrue(honk.calls.none { it.method == "POST" })
    }

    @Test
    fun aListNobodyEditedFollowsHonkAndAnEditedOneStaysWhereverAReadLands() = runTest {
        val honk = running()
        val vm = vm(honk)
        val before = checkNotNull(vm.uiState.value.sources)
        vm.typed(MIRROR)
        // honk's own lists change while the page is open: the GeoSite list moved, the GeoIP one is the one being edited.
        val moved = "https://honk-new.example/geosite.dat"
        honk.now("GET", SETTINGS, 200, SettingsHonk.RUNTIME_SETTINGS.replace("https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat", moved))

        vm.retry()

        val state = vm.uiState.value
        assertEquals(before.geoip + MIRROR, state.draft?.geoip)
        assertEquals(state.sources?.geosite, state.draft?.geosite)
        assertTrue(moved in state.draft?.geosite.orEmpty())
        assertEquals(before.geoip, state.sources?.geoip)
        assertTrue(state.changed)

        vm.save()

        val sent = Json.parseToJsonElement(honk.calls.single { it.method == "PATCH" }.body!!).toString()
        assertTrue("geoip" in sent)
        assertFalse("geosite" in sent)
    }

    @Test
    fun openingOnAnUpdateThatEndsMeanwhileSendsNoUpdateRequest() = runTest {
        val running = SettingsHonk.GEODATA.replace("\"updating\": false", "\"updating\": true")
        // The first read sees an update; by the page's follow it is over.
        val honk = running().now("GET", "/api/v1/geodata", 200, running).on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
        val vm = vm(honk)
        advanceUntilIdle()

        assertTrue(honk.calls.none { it.method == "POST" })
        assertFalse(vm.uiState.value.updating)
    }

    @Test
    fun aFollowThatEndsEnablesTheUpdateAgainEvenWhenTheReadAfterItFails() = runTest {
        val running = SettingsHonk.GEODATA.replace("\"updating\": false", "\"updating\": true")
        val honk = running().now("GET", "/api/v1/geodata", 200, running).on("GET", "/api/v1/geodata", 200, running)
            .on("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA).on("GET", "/api/v1/geodata", 503, UNAVAILABLE)
        val vm = vm(honk)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(RvGeoUpdate.Latest, state.update)
        assertEquals(ErrorCode.Busy, state.readFailure)
        assertFalse(state.updating)
    }

    @Test
    fun aFollowThatTimesOutWhileHonkStillUpdatesWatchesAgain() = runTest {
        val updating = SettingsHonk.GEODATA.replace("\"updating\": false", "\"updating\": true")
        val honk = running().now("GET", "/api/v1/geodata", 200, updating)
        val vm = vm(honk)

        // The follow gives up after ten minutes, and honk still updates.
        advanceTimeBy(10 * 60_000L + 5_000L)
        assertEquals(RvGeoUpdate.Updating, vm.uiState.value.update)
        val reads = honk.calls.count { it.path == "/api/v1/geodata" }
        advanceTimeBy(5_000L)
        assertTrue(honk.calls.count { it.path == "/api/v1/geodata" } > reads)

        honk.now("GET", "/api/v1/geodata", 200, SettingsHonk.GEODATA)
        advanceTimeBy(5_000L)

        assertEquals(RvGeoUpdate.Latest, vm.uiState.value.update)
        assertFalse(vm.uiState.value.updating)
        assertTrue(honk.calls.none { it.method == "POST" })
    }

    @Test
    fun aResetWhoseReadFailsShowsTheReadFailureAndNoSavedNotice() = runTest {
        val honk = running()
        val vm = vm(honk)
        honk.now("GET", SETTINGS, 503, UNAVAILABLE)

        vm.reset()

        val state = vm.uiState.value
        assertEquals(ErrorCode.Busy, state.readFailure)
        assertFalse(state.saved)
        assertNull(state.failure)
        assertFalse(state.writing)
    }

    @Test
    fun anAddressIsAddedWithItsSchemeInLowerCase() {
        assertEquals("https://Mirror.example/Geoip.dat", geoAddress("  HTTPS://Mirror.example/Geoip.dat "))
        assertEquals("mirror.example/geoip.dat", geoAddress("mirror.example/geoip.dat"))
        assertEquals(GeoUrlProblem.Duplicate, geoUrlProblem(geoAddress("HTTPS://a.example/geoip.dat"), listOf("https://a.example/geoip.dat"), 4))
    }

    @Test
    fun anAddressTypedWithAnUpperCaseSchemeIsStoredWithALowerCaseOne() = runTest {
        val vm = vm(running())

        vm.typed("HTTPS://mirror.example/geoip.dat")

        assertEquals("https://mirror.example/geoip.dat", vm.uiState.value.draft?.geoip?.last())
    }

    @Test
    fun anUnclosedIpv6BracketIsASyntaxProblem() {
        assertEquals(GeoUrlProblem.Scheme, geoUrlProblem("https://[2001:db8::1/geoip.dat", emptyList(), 4))
        assertNull(geoUrlProblem("https://[2001:db8::1]:8443/geoip.dat", emptyList(), 4))
    }

    @Test
    fun anAddressIsRefusedWhereHonksSchemaOrLimitWouldRefuseIt() {
        val listed = listOf("https://a.example/geoip.dat")
        assertNull(geoUrlProblem("https://b.example/geoip.dat", listed, 4))
        assertNull(geoUrlProblem("http://b.example:8080/g.dat?x=1", listed, 4))
        assertNull(geoUrlProblem("https://b.example/g@.dat", listed, 4))
        assertEquals(GeoUrlProblem.Scheme, geoUrlProblem("ftp://b.example/g.dat", listed, 4))
        assertEquals(GeoUrlProblem.Scheme, geoUrlProblem("https://", listed, 4))
        assertEquals(GeoUrlProblem.Scheme, geoUrlProblem("https://b.example/a b", listed, 4))
        assertEquals(GeoUrlProblem.Userinfo, geoUrlProblem("https://user:pw@b.example/g.dat", listed, 4))
        assertEquals(GeoUrlProblem.Fragment, geoUrlProblem("https://b.example/g.dat#x", listed, 4))
        assertEquals(GeoUrlProblem.TooLong, geoUrlProblem("https://b.example/" + "a".repeat(GEO_URL_MAX_CHARS), listed, 4))
        assertEquals(GeoUrlProblem.Duplicate, geoUrlProblem("https://a.example/geoip.dat", listed, 4))
        assertEquals(GeoUrlProblem.Full, geoUrlProblem("https://b.example/g.dat", listOf("https://1.example/", "https://2.example/"), 2))
    }
}
