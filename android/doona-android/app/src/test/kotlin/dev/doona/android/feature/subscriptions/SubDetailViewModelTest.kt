package dev.doona.android.feature.subscriptions

import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.localnetwork.LocalNetworkPrompt
import dev.doona.android.feature.model.RvSubFormat
import dev.doona.android.honk.HonkFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A subscription's page on honk's RV sample profile ([HonkFixtures.rvSample]) with its configuration file
 * (`config/rv-sample`): Harbor Cloud (`s1`) and Lantern Net as `'name': 'url'` entries.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SubDetailViewModelTest {
    private val honk = HonkFixtures.rvSample().apply {
        on("GET", "/api/v1/config", 200, HonkFixtures.body("config/rv-sample"))
        on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.detail(id: String = "s1") =
        SubDetailViewModel(honk, id, io = UnconfinedTestDispatcher(testScheduler)).also { vm ->
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        }

    @Test
    fun `the page shows honk's provider with the format and User-Agent honk reports`() = runTest {
        val vm = detail()
        val sub = vm.uiState.value.sub!!
        assertEquals(listOf("s1", "Harbor Cloud", "sub.harbor-cloud.example"), listOf(sub.id, sub.name, sub.host))
        assertEquals(listOf<Any?>("honk/0.1.0", RvSubFormat.Clash), listOf(sub.userAgent, sub.format))
        assertEquals(listOf(RvSubFormat.Links, RvSubFormat.Records, null, null), listOf("uri", "records", null, "toml").map(::rvSubFormat))
        assertFalse("honk offers no edit of its own: the entry is rewritten", vm.uiState.value.editable)
    }

    @Test
    fun `honk edits a subscription in its main file with only what changed, and the page takes the provider it answers`() = runTest {
        honk.on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/db-store"))
        honk.on("PATCH", "/api/v1/x-honk/providers/s1", 200, edited("s1", nodes = 32, cleared = false))
        val vm = detail()
        assertTrue(vm.uiState.value.editable)

        vm.rename("Harbor 2")
        vm.setUserAgent("clash.meta")
        honk.on("PATCH", "/api/v1/x-honk/providers/s1", 200, edited("s9", nodes = 0, cleared = true))
        vm.setUserAgent(null)
        honk.on("PATCH", "/api/v1/x-honk/providers/s9", 200, edited("s9", nodes = 0, cleared = false))
        vm.setInterval(6 * 3600)
        advanceUntilIdle()

        val patches = honk.calls.filter { it.method == "PATCH" }
        assertEquals(listOf("s1", "s1", "s1", "s9"), patches.map { it.path.substringAfterLast('/') })
        assertEquals(listOf("""{"name":"Harbor 2"}""", """{"user_agent":"clash.meta"}""", """{"user_agent":null}""", """{"update_interval":21600}"""), patches.map { it.body })
        assertTrue("the file is not rewritten", honk.calls.none { it.method == "PUT" })
        assertEquals(listOf<Any?>("s9", 0, false), vm.uiState.value.run { listOf(sub?.id, sub?.nodes, cleared) })
        assertNull(vm.uiState.value.sheet.failed)

        honk.on("PATCH", "/api/v1/x-honk/providers/s9", 409, HonkFixtures.body("errors/state-conflict"))
        vm.rename("Lantern Net")
        assertEquals(ErrorCode.DuplicateProviderName, vm.uiState.value.sheet.renameFailed)
    }

    @Test
    fun `a page restored before its first read waits for it, and leaves only if the provider is gone`() = runTest {
        val kept = SubDetailViewModel(honk, "s1", io = StandardTestDispatcher(testScheduler))
        val deleted = SubDetailViewModel(honk, "s404", io = StandardTestDispatcher(testScheduler))
        assertNull(kept.uiState.value.sub)
        assertFalse("no read yet: the page stays", deleted.uiState.value.gone)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { kept.uiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { deleted.uiState.collect {} }
        advanceUntilIdle()
        assertFalse(kept.uiState.value.gone)
        assertEquals("s1", kept.uiState.value.sub?.id)
        assertTrue("a provider deleted before the process died leaves once read", deleted.uiState.value.gone)
    }

    @Test
    fun `a rename rewrites the entry's tag, and the page follows the provider by its new name`() = runTest {
        val vm = detail()
        honk.on("GET", "/api/v1/providers", 200, providers { it.replace("\"Harbor Cloud\"", "\"Harbor 2\"") })
        vm.rename("Harbor 2")
        advanceUntilIdle()
        assertEquals(config { it.replace("'Harbor Cloud':", "'Harbor 2':") }.let(::content), put())
        assertEquals("Harbor 2", vm.uiState.value.sub?.name)
        assertEquals(RvSubDetailState(), vm.uiState.value.sheet)
    }

    @Test
    fun `a rename honk's reload rejects opens the sheet again on the name with why, and the next one goes through`() = runTest {
        val vm = detail()
        honk.on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-running").replace("\"running\"", "\"failed\""))
        vm.rename("Lantern Net")
        advanceUntilIdle()
        assertEquals(RvSubDetailState(RvSubSheet.Rename, "Lantern Net", renameFailed = ErrorCode.InvalidArgument), vm.uiState.value.sheet)
        assertEquals("Harbor Cloud", vm.uiState.value.sub?.name)

        vm.rename("Harbor\nCloud")
        assertEquals(RvSubDetailState(RvSubSheet.Rename, "Harbor\nCloud", renameFailed = ErrorCode.InvalidArgument), vm.uiState.value.sheet)
    }

    @Test
    fun `a rename honk refuses says why under the field and keeps the page's banner`() = runTest {
        honk.on("DELETE", "/api/v1/providers/s1", 503, BUSY)
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, BUSY)
        val vm = detail()
        vm.delete()
        vm.rename("Harbor 2")
        assertEquals(RvSubDetailState(RvSubSheet.Rename, "Harbor 2", renameFailed = ErrorCode.Busy, failed = RvSubDetailFailure.Delete(ErrorCode.Busy)), vm.uiState.value.sheet)
        assertEquals("Harbor Cloud", vm.uiState.value.sub?.name)
    }

    @Test
    fun `a User-Agent opens a block on the entry, and the default takes it out again`() = runTest {
        val vm = detail()
        vm.setUserAgent("clash.meta")
        advanceUntilIdle()
        val entry = "'Harbor Cloud': 'https://sub.harbor-cloud.example/sub'\n"
        val block = content(config()).replace(entry, "'Harbor Cloud': 'https://sub.harbor-cloud.example/sub' {\n        ua: 'clash.meta'\n    }\n")
        assertEquals(block, put())
        assertNull(vm.uiState.value.sheet.failed)

        honk.on("GET", "/api/v1/config", 200, config { block })
        vm.setUserAgent(null)
        advanceUntilIdle()
        assertEquals(content(config()), put())
        assertNull(vm.uiState.value.sheet.failed)
    }

    @Test
    fun `the route shown is the entry's, else the one honk applies, with honk's groups to choose from`() = runTest {
        val vm = detail()
        assertEquals(ROUTE_ROUTING, vm.uiState.value.route)
        assertEquals(listOf("Proxy", "Auto", "Streaming", "AI", "HK", "TW", "JP", "US"), vm.uiState.value.routeGroups)

        honk.on("GET", "/api/v1/providers", 200, """{"providers":[${lanProvider("group")}],"next_cursor":null}""")
        assertEquals("Proxy", detail().uiState.value.route)

        honk.on("GET", "/api/v1/groups", 503, BUSY)
        assertNull("a group honk names only by an id the page could not read is unknown", detail().uiState.value.route)

        honk.on("GET", "/api/v1/config", 200, config { it.replace(ENTRY, "$ENTRY {\n        route: 'My Group'\n    }") })
        assertEquals("My Group", detail().uiState.value.route)
    }

    @Test
    fun `the route can be set only on an entry in a file doona rewrites`() = runTest {
        assertTrue(detail().uiState.value.routeEditable)
        honk.on("GET", "/api/v1/config", 200, config { it.replace(ENTRY, "") })
        assertFalse(detail().uiState.value.routeEditable)
        honk.on("GET", "/api/v1/config", 200, HonkFixtures.body("config/rv-sample").replace("\"writable\": true", "\"writable\": false"))
        assertFalse(detail().uiState.value.routeEditable)
    }

    @Test
    fun `a route rewrites the entry, and the subscription is updated through it`() = runTest {
        val vm = detail()
        vm.setRoute(ROUTE_DIRECT)
        advanceUntilIdle()
        val block = content(config()).replace(ENTRY, "$ENTRY {\n        route: direct\n    }")
        assertEquals(block, put())
        assertEquals(1, refreshes())
        assertNull(vm.uiState.value.sheet.failed)

        honk.on("GET", "/api/v1/config", 200, config { block })
        vm.setRoute(ROUTE_ROUTING)
        advanceUntilIdle()
        assertEquals("按路由規則 is written out, as an entry without one takes assets.route", content(config()).replace(ENTRY, "$ENTRY {\n        route: routing\n    }"), put())
        assertTrue("honk's own edit has no route", honk.calls.none { it.method == "PATCH" })
    }

    @Test
    fun `a route honk refuses says why, and keeps the route to try again`() = runTest {
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, BUSY)
        val vm = detail()
        vm.setRoute("Proxy")
        advanceUntilIdle()
        assertEquals(RvSubDetailFailure.Route(ErrorCode.Busy, "Proxy"), vm.uiState.value.sheet.failed)
        assertEquals(ROUTE_ROUTING, vm.uiState.value.route)
        assertEquals(0, refreshes())
    }

    @Test
    fun `a User-Agent change follows the provider to the id honk gives it`() = runTest {
        val vm = detail()
        honk.on("GET", "/api/v1/providers", 200, providers { it.replace("\"id\": \"s1\"", "\"id\": \"s9\"").replaceFirst("\"honk/0.1.0\"", "\"clash.meta\"") })
        vm.setUserAgent("clash.meta")
        advanceUntilIdle()
        assertEquals("s9", vm.uiState.value.sub?.id)
        assertEquals("clash.meta", vm.uiState.value.sub?.userAgent)
        assertFalse(vm.uiState.value.gone)
    }

    @Test
    fun `an update or a User-Agent honk refuses says why, and the next try clears it`() = runTest {
        for ((status, code) in listOf(503 to ErrorCode.Busy, 409 to ErrorCode.Busy, 422 to ErrorCode.InvalidArgument)) {
            honk.on("POST", "/api/v1/providers/s1/refresh", status, BUSY)
            honk.on("PUT", "/api/v1/config/sources/source-main", status, BUSY)
            val vm = detail()
            vm.update()
            assertEquals(RvSubDetailFailure.Update(code), vm.uiState.value.sheet.failed)
            vm.setUserAgent("clash-verge/2.0")
            assertEquals(RvSubDetailFailure.UserAgent(code, "clash-verge/2.0"), vm.uiState.value.sheet.failed)
            assertEquals("honk/0.1.0", vm.uiState.value.sub?.userAgent)
            vm.setUserAgent(null)
            assertEquals(RvSubDetailFailure.UserAgent(code, null), vm.uiState.value.sheet.failed)

            var done = 0
            vm.update { done++ }
            assertEquals("a refusal is not done", 0, done)
            honk.on("POST", "/api/v1/providers/s1/refresh", 202, HonkFixtures.body("operations/provider-refresh-accepted"))
            honk.on("GET", "/api/v1/operations/op-refresh", 200, HonkFixtures.body("operations/provider-refresh-s1"))
            vm.update { done++ }
            advanceUntilIdle()
            assertNull(vm.uiState.value.sheet.failed)
            assertEquals("done once honk took it", 1, done)
        }
    }

    @Test
    fun `new nodes honk published while degraded are said applied, with the count read again`() = runTest {
        honk.on("POST", "/api/v1/providers/s1/refresh", 202, HonkFixtures.body("operations/provider-refresh-accepted"))
        honk.on("GET", "/api/v1/operations/op-refresh", 200, HonkFixtures.body("operations/provider-refresh-degraded"))
        val vm = detail()
        assertEquals(32, vm.uiState.value.sub?.nodes)
        honk.on("GET", "/api/v1/providers", 200, HonkFixtures.body("providers/rv-sample").replaceFirst("\"node_count\": 32", "\"node_count\": 7"))
        vm.update()
        advanceUntilIdle()
        assertEquals(RvSubDetailFailure.Update(ErrorCode.PublicationDegraded), vm.uiState.value.sheet.failed)
        assertEquals(7, vm.uiState.value.sub?.nodes)
    }

    @Test
    fun `an update whose fetch fails says why`() = runTest {
        honk.on("POST", "/api/v1/providers/s1/refresh", 202, HonkFixtures.body("operations/provider-refresh-accepted"))
        honk.on("GET", "/api/v1/operations/op-refresh", 200, HonkFixtures.body("operations/provider-refresh-failed"))
        val vm = detail()
        for ((stage, code) in listOf("parse_failed" to ErrorCode.ParseFailed, "asset_too_large" to ErrorCode.TooLarge)) {
            val error = """{"code":"fetch_failed","message":"The subscription could not be fetched.","details":{"stage":"$stage","node":null,"group_id":null}}"""
            val providers = HonkFixtures.body("providers/rv-sample").replaceFirst("\"ok\"", "\"stale\"").replaceFirst("\"last_error\": null", "\"last_error\": $error")
            honk.on("GET", "/api/v1/providers", 200, providers)
            vm.update()
            advanceUntilIdle()
            assertEquals(RvSubDetailFailure.Update(code), vm.uiState.value.sheet.failed)
            assertEquals(code, vm.uiState.value.sub?.lastFetchError)
        }
        honk.on("GET", "/api/v1/providers", 503, BUSY)
        vm.update()
        advanceUntilIdle()
        assertEquals(RvSubDetailFailure.Update(ErrorCode.FetchFailed), vm.uiState.value.sheet.failed)
        assertEquals(ErrorCode.Busy, vm.uiState.value.readError)
    }

    @Test
    fun `a delete honk refuses shows the banner and stays, and the next try leaves`() = runTest {
        honk.on("DELETE", "/api/v1/providers/s1", 503, BUSY)
        val vm = detail()
        vm.delete()
        assertEquals(RvSubDetailFailure.Delete(ErrorCode.Busy), vm.uiState.value.sheet.failed)
        assertFalse(vm.uiState.value.gone)

        honk.on("DELETE", "/api/v1/providers/s1", 202, HonkFixtures.body("operations/provider-delete-accepted"))
        honk.on("GET", "/api/v1/operations/op-delete", 200, HonkFixtures.body("operations/provider-delete-store-unavailable"))
        vm.delete()
        advanceUntilIdle()
        assertEquals(RvSubDetailFailure.Delete(ErrorCode.WriteFailed), vm.uiState.value.sheet.failed)

        honk.on("DELETE", "/api/v1/providers/s1", 200, HonkFixtures.body("providers/deleted"))
        vm.delete()
        assertNull(vm.uiState.value.sheet.failed)
        assertTrue(vm.uiState.value.gone)
        assertEquals("and is drawn as it was while it leaves", "Harbor Cloud", vm.uiState.value.sub?.name)
    }

    @Test
    fun `a missing delete operation leaves only when a new read finds no provider`() = runTest {
        honk.on("DELETE", "/api/v1/providers/s1", 202, HonkFixtures.body("operations/provider-delete-accepted"))
        honk.on("GET", "/api/v1/operations/op-delete", 404, """{"error":{"code":"resource_not_found","message":"The requested operation was not found."},"request_id":"r1"}""")
        val vm = detail()
        vm.delete()
        advanceUntilIdle()
        assertEquals(RvSubDetailFailure.Delete(ErrorCode.Unconfirmed), vm.uiState.value.sheet.failed)
        assertFalse(vm.uiState.value.gone)
        honk.on("GET", "/api/v1/providers", 200, """{"providers":[],"next_cursor":null}""")
        vm.delete()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.gone)
    }

    @Test
    fun `an update of a subscription fetched straight from the local network waits for access, and runs once`() = runTest {
        honk.on("GET", "/api/v1/providers/s1", 200, lanProvider("direct"))
        honk.on("POST", "/api/v1/providers/s1/refresh", 202, HonkFixtures.body("operations/provider-refresh-accepted"))
        honk.on("GET", "/api/v1/operations/op-refresh", 200, HonkFixtures.body("operations/provider-refresh-s1"))
        var granted = false
        val access = LocalNetworkAccess { granted }
        val vm = SubDetailViewModel(honk, "s1", io = UnconfinedTestDispatcher(testScheduler), localNetwork = access).also { vm ->
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        }
        vm.update()
        vm.update()
        assertEquals(LocalNetworkPrompt.Ask, access.prompt.value)
        assertTrue(vm.uiState.value.updating)
        access.requesting()
        granted = true
        access.answered(true)
        advanceUntilIdle()
        assertEquals("the second tap waited on the first", 1, refreshes())
        assertFalse(vm.uiState.value.updating)

        granted = false
        vm.update()
        access.requesting()
        access.answered(false)
        access.dismissed()
        advanceUntilIdle()
        assertEquals(RvSubDetailFailure.Update(ErrorCode.LocalNetwork), vm.uiState.value.sheet.failed)
        assertEquals("refused: honk is not asked", 1, refreshes())
    }

    @Test
    fun `a subscription fetched through a group is honk's to dial, with nothing asked`() = runTest {
        honk.on("GET", "/api/v1/providers/s1", 200, lanProvider("group"))
        honk.on("POST", "/api/v1/providers/s1/refresh", 202, HonkFixtures.body("operations/provider-refresh-accepted"))
        honk.on("GET", "/api/v1/operations/op-refresh", 200, HonkFixtures.body("operations/provider-refresh-s1"))
        val access = LocalNetworkAccess { false }
        val vm = SubDetailViewModel(honk, "s1", io = UnconfinedTestDispatcher(testScheduler), localNetwork = access)
        vm.update()
        advanceUntilIdle()
        assertNull(access.prompt.value)
        assertEquals(1, refreshes())
    }

    @Test
    fun `連結 copies the link honk gives, which stays out of the page's state, and nothing for a provider with none`() = runTest {
        val link = "https://sub.harbor-cloud.example/sub"
        val copied = mutableListOf<String>()
        val vm = detail()
        vm.copyLink(copied::add)
        detail("inline").copyLink(copied::add)
        assertEquals(listOf(link), copied)
        assertFalse(vm.uiState.value.toString().contains(link))
    }

    private fun refreshes() = honk.calls.count { it.method == "POST" && it.path == "/api/v1/providers/s1/refresh" }

    /** Harbor Cloud on a LAN address, fetched by [route]. */
    private fun lanProvider(route: String) = """{"id":"s1","name":"Harbor Cloud","kind":"subscription","url_redacted":"http://192.168.1.20/sub",""" +
        """"node_count":32,"updated_at":null,"expires_at":null,"traffic":null,"status":"ok","last_error":null,""" +
        """"download":{"route":"$route","group_id":${if (route == "group") "\"g-Proxy\"" else "null"}}}"""

    /** The text the last replacement of the configuration file sent. */
    private fun put(): String = Json.parseToJsonElement(honk.calls.last { it.method == "PUT" }.body!!).jsonObject.getValue("content").jsonPrimitive.content

    /** `config/rv-sample` with its file's text changed by [change]. */
    private fun config(change: (String) -> String = { it }): String {
        val body = HonkFixtures.body("config/rv-sample")
        return body.replace(Json.encodeToString(String.serializer(), content(body)), Json.encodeToString(String.serializer(), change(content(body))))
    }

    /** The main file's text in a `GET /config` [body]. */
    private fun content(body: String): String =
        Json.parseToJsonElement(body).jsonObject.getValue("sources").jsonArray[0].jsonObject.getValue("content").jsonPrimitive.content

    /** honk's answer to an edit of Harbor Cloud: the provider as [id] with [nodes] nodes, and whether honk [cleared] them. */
    private fun edited(id: String, nodes: Int, cleared: Boolean): String {
        val s1 = Json.parseToJsonElement(HonkFixtures.body("providers/rv-sample")).jsonObject.getValue("providers").jsonArray.first { it.jsonObject.getValue("id").jsonPrimitive.content == "s1" }.jsonObject
        val provider = JsonObject(s1 + mapOf("id" to JsonPrimitive(id), "node_count" to JsonPrimitive(nodes)))
        return JsonObject(mapOf("provider" to provider, "nodes_cleared" to JsonPrimitive(cleared))).toString()
    }

    /** The sample's providers with their JSON changed by [change]. */
    private fun providers(change: (String) -> String) = change(HonkFixtures.body("providers/rv-sample"))

    private companion object {
        /** Harbor Cloud's entry line as the sample declares it. */
        const val ENTRY = "'Harbor Cloud': 'https://sub.harbor-cloud.example/sub'"
        val BUSY = HonkFixtures.body("errors/temporarily-unavailable")
    }
}
