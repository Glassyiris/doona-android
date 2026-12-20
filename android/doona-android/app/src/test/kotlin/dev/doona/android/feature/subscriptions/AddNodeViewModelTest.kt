package dev.doona.android.feature.subscriptions

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.designsystem.rv.RvPlace
import dev.doona.android.engine.ErrorCode
import dev.doona.android.honk.HonkNodeLinkPreview
import dev.doona.android.honk.HonkSkippedLink
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import dev.doona.android.honk.Node
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
import java.util.Base64

@OptIn(ExperimentalCoroutinesApi::class)
class AddNodeViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.model(honk: InlineHonk = honk(), clipboard: ClipboardLinks = HeldClipboard(), io: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)) =
        AddNodeViewModel(honk, clipboard, this + UnconfinedTestDispatcher(testScheduler), io).also { vm ->
            vm.load()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        }

    private fun honk() = InlineHonk { name -> REGIONS.entries.firstOrNull { name.startsWith(it.key) }?.value }

    private val AddNodeViewModel.sheet get() = uiState.value.sheet!!

    @Test
    fun opensEmptyWithTheClipboardRowWhenItMayHoldText() = runTest {
        val vm = model(clipboard = HeldClipboard(TOKYO))
        vm.open()
        assertEquals(RvAddNodeSheet(clipboard = true), vm.sheet.copy(groups = emptyList()))
        vm.paste()
        assertEquals(TOKYO, vm.sheet.text)
        assertTrue(vm.sheet.clipboard)
        assertEquals(RvAddNodeCheck.One("東京 03"), vm.sheet.check)
    }

    @Test
    fun pasteAddsALineAndAnEmptiedClipboardDisablesIt() = runTest {
        val clipboard = HeldClipboard("hello")
        val vm = model(clipboard = clipboard)
        vm.open()
        vm.edit(TOKYO)
        vm.paste()
        assertEquals("$TOKYO\nhello", vm.sheet.text)
        clipboard.clip = null
        vm.paste()
        assertEquals("$TOKYO\nhello", vm.sheet.text)
        assertFalse(vm.sheet.clipboard)
        clipboard.clip = "again"
        vm.refreshClipboard()
        assertTrue(vm.sheet.clipboard)
    }

    @Test
    fun oneLinkIsNamedByWhatItCarriesWithoutAskingHonk() = runTest {
        val honk = honk()
        val vm = model(honk)
        vm.open()
        vm.edit(TOKYO)
        assertEquals(RvAddNodeCheck.One("東京 03"), vm.sheet.check)
        assertTrue(honk.links.isEmpty())
    }

    @Test
    fun aLineThatIsNoLinkIsRefused() = runTest {
        val vm = model()
        vm.open()
        vm.edit("203.0.113.24:443")
        assertEquals(RvAddNodeCheck.Refused(RvSkipped(notLink = listOf(1))), vm.sheet.check)
        assertFalse(vm.sheet.check.addable)
    }

    @Test
    fun severalLinesGiveTheCountAndTheLinesSkipped() = runTest {
        val vm = model()
        vm.open()
        vm.edit("$TOKYO\n\n$SINGAPORE\nftp://x.example/a\n203.0.113.24:443\n$TOKYO")
        // ftp:// may be a link honk reads; only honk can say. The second 東京 03 would take a name in use.
        assertEquals(RvAddNodeCheck.Many(3, RvSkipped(notLink = listOf(5), duplicate = listOf(6))), vm.sheet.check)
    }

    @Test
    fun addsListsTheNodesAndNamesTheGroupsThatTookThem() = runTest {
        val honk = honk()
        val vm = model(honk)
        vm.open()
        vm.edit("$TOKYO\n$SINGAPORE\nnot a link")
        vm.add()
        assertEquals(listOf(TOKYO, SINGAPORE), honk.links)
        val state = vm.uiState.value
        assertNull(state.sheet)
        assertEquals(listOf("東京 03", "新加坡 05"), state.nodes.map { it.name })
        assertEquals(listOf(RvPlace.JP, RvPlace.SG), state.nodes.map { it.place })
        assertEquals(listOf("VLESS", "Trojan"), state.nodes.map { it.protocol })
        assertTrue(state.nodes.all { it.subscription.isEmpty() })
        // honk's groups by their names, in honk's order; the sample has no Singapore group.
        assertEquals(RvAddedNodes(2, listOf("Proxy", "Auto", "Streaming", "AI", "JP"), RvSkipped()), state.added)
        assertTrue(honk.writes.isEmpty())
    }

    @Test
    fun theSheetListsHonksGroupsAsTheFilesHoldThem() = runTest {
        val vm = model()
        vm.open()
        val picks = vm.sheet.groups
        assertEquals(listOf("Proxy", "Auto", "Streaming", "AI", "HK", "TW", "JP", "US"), picks.map { it.name })
        // Proxy and Auto have no filter, so they take every node; US is in a file honk cannot write.
        assertEquals(listOf("Proxy", "Auto"), picks.filter { it.every }.map { it.name })
        assertEquals(listOf("US"), picks.filterNot { it.writable }.map { it.name })
        vm.pick("Auto")
        vm.pick("US")
        assertTrue(vm.sheet.groups.none { it.chosen })
        vm.pick("HK")
        vm.pick("TW")
        vm.pick("TW")
        assertEquals(listOf("HK"), vm.sheet.groups.filter { it.chosen }.map { it.name })
    }

    @Test
    fun chosenGroupsTakeTheNodesTheyLackInOneWriteAFile() = runTest {
        val honk = honk()
        val vm = model(honk)
        vm.open()
        vm.edit("$TOKYO\n$SINGAPORE")
        listOf("HK", "TW", "AI", "JP").forEach(vm::pick)
        vm.add()
        advanceUntilIdle()
        // AI's filter took both nodes and JP's took 東京 03 already: only what each group lacks is written, and
        // source-main, which holds AI, not at all.
        assertEquals(listOf("source-regions"), honk.writes.map { it.first })
        val written = honk.writes.single().second
        assertEquals(2, written.lines().count { "filter: name('東京 03')" in it })
        assertEquals(3, written.lines().count { "filter: name('新加坡 05')" in it })
        assertEquals("        filter: name('新加坡 05')", written.lines()[written.lines().indexOf("    JP {") + 2])
        assertNull(vm.uiState.value.added?.failed)
        assertEquals(2, vm.uiState.value.added?.count)
    }

    @Test
    fun aConfirmedBatchFinishesAndJoinsGroupsAfterTheViewModelIsCleared() = runTest {
        val honk = honk()
        val store = ViewModelStore()
        val api = object : NativeApi by honk {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
                val reply = honk.call(method, path, body, headers)
                if (method == "POST" && path == "/api/v1/nodes" && honk.links.size == 1) store.clear()
                return reply
            }
        }
        val io = StandardTestDispatcher(testScheduler)
        val factory = viewModelFactory { initializer { AddNodeViewModel(api, HeldClipboard(), this@runTest, io) } }
        val vm = ViewModelProvider.create(store, factory)[AddNodeViewModel::class]
        vm.load()
        vm.open()
        runCurrent()
        vm.edit("$TOKYO\n$SINGAPORE")
        vm.pick("HK")
        vm.add()
        advanceUntilIdle()

        assertEquals(listOf(TOKYO, SINGAPORE), honk.links)
        val (source, content) = honk.writes.single()
        assertEquals("source-regions", source)
        val hk = content.substringAfter("    HK {\n").substringBefore("    }")
        assertTrue("filter: name('東京 03')" in hk)
        assertTrue("filter: name('新加坡 05')" in hk)
    }

    @Test
    fun aRefusedGroupWriteSaysWhyOnTheBannerWithTheNodesIn() = runTest {
        val honk = honk()
        val groups = honk.sample.call("GET", "/api/v1/groups", null).body
        var attempts = 0
        honk.writeStatus = {
            attempts++
            honk.sample.on("GET", "/api/v1/groups", 503, "{}")
            503
        }
        val vm = model(honk)
        vm.open()
        vm.edit(TOKYO)
        vm.pick("HK")
        vm.add()
        advanceUntilIdle()
        val state = vm.uiState.value
        assertNull(state.sheet)
        assertEquals(ErrorCode.Busy, state.added?.failed)
        assertEquals(listOf("東京 03"), state.nodes.map { it.name })
        assertEquals(setOf(state.nodes.single().id), state.added?.unconfirmed)
        honk.sample.on("GET", "/api/v1/groups", 200, groups)
        vm.confirmGroups()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.added!!.unconfirmed.isEmpty())
        assertEquals(ErrorCode.Busy, vm.uiState.value.added?.failed)
        assertEquals(listOf(TOKYO), honk.links)
        assertEquals(1, attempts)
    }

    @Test
    fun aPartialAddListsWhatItAddedAndTheLinesHonkRefused() = runTest {
        val honk = honk().apply { refused += SINGAPORE }
        val vm = model(honk)
        vm.open()
        vm.edit("$TOKYO\n$SINGAPORE\nnot a link")
        assertEquals(RvAddNodeCheck.Many(2, RvSkipped(notLink = listOf(3))), vm.sheet.check)
        vm.add()
        val state = vm.uiState.value
        assertNull(state.sheet)
        assertEquals(listOf("東京 03"), state.nodes.map { it.name })
        // Line 3 was skipped as the sheet said before 新增; only line 2, refused by honk, is news.
        assertEquals(RvSkipped(other = listOf(2)), state.added?.skipped)
        assertEquals(1, state.added?.count)
    }

    @Test
    fun anAddThatTakesNothingKeepsTheSheetAndSaysWhy() = runTest {
        val honk = honk().apply { refused += TOKYO }
        val vm = model(honk)
        vm.open()
        vm.edit(TOKYO)
        vm.add()
        assertEquals(RvAddNodeCheck.Refused(RvSkipped(other = listOf(1))), vm.sheet.check)
        assertFalse(vm.sheet.adding)
        assertNull(vm.uiState.value.added)
    }

    @Test
    fun aFailedAddKeepsTheSheetWithHonksReason() = runTest {
        val honk = honk()
        val vm = model(honk)
        vm.open()
        vm.edit(TOKYO)
        honk.addStatus = 500
        vm.add()
        assertEquals(RvAddNodeCheck.Failed(ErrorCode.Internal, sent = 1), vm.sheet.check)
        assertEquals(1 to RvSkipped(), addNodeTally(vm.sheet.check))
        assertTrue(vm.uiState.value.nodes.isEmpty())
        honk.addStatus = null
        vm.add()
        assertEquals(1, vm.uiState.value.added?.count)
    }

    @Test
    fun theCountIsWhatAnAddSendsAndScannedLinksAreTheNextLines() = runTest {
        val vm = model()
        vm.open()
        assertNull(addNodeTally(vm.sheet.check))
        vm.scanned(TOKYO)
        assertEquals(1 to RvSkipped(), addNodeTally(vm.sheet.check))
        vm.edit("$TOKYO\n203.0.113.24:443\n")
        assertEquals(1 to RvSkipped(notLink = listOf(2)), addNodeTally(vm.sheet.check))
        vm.scanned("vless://b831381d-6324-4d53-ad4f-8cda48b30811@192.0.2.61:443#other")
        assertEquals(2 to RvSkipped(notLink = listOf(2)), addNodeTally(vm.sheet.check))
    }

    @Test
    fun aScannedSubscriptionClosesTheSheetAndAnyOtherCodeStaysSaid() = runTest {
        val vm = model()
        vm.open()
        assertNull(vm.scanned("WIFI:S:home;;"))
        assertEquals(RvScanProblem.NotLink, vm.sheet.scanProblem)
        assertEquals("", vm.sheet.text)
        assertEquals(IncomingImport.Subscription("https://example.com/sub"), vm.scanned("https://example.com/sub"))
        assertNull(vm.uiState.value.sheet)
    }

    @Test
    fun aNameInUseIsADuplicate() = runTest {
        val vm = model()
        vm.open()
        vm.edit(TOKYO)
        vm.add()
        vm.open()
        assertNull(vm.uiState.value.added)
        vm.edit(TOKYO)
        assertEquals(RvAddNodeCheck.Refused(RvSkipped(duplicate = listOf(1))), vm.sheet.check)
    }

    @Test
    fun deletesAfterTheQuestion() = runTest {
        val vm = model()
        vm.open()
        vm.edit(TOKYO)
        vm.add()
        val id = vm.uiState.value.nodes.single().id
        vm.delete(id)
        assertEquals(id, vm.uiState.value.deletingId)
        vm.confirmDelete(id)
        assertNull(vm.uiState.value.deletingId)
        assertTrue(vm.uiState.value.nodes.isEmpty())
        assertNull(vm.uiState.value.deleteFailed)
    }

    @Test
    fun aChainSendsItsHopsByNameEntryFirstAndOffersDelete() = runTest {
        val honk = honk()
        val vm = model(honk)
        assertTrue(vm.uiState.value.canManage)
        val (exit, entry) = vm.uiState.value.hopNodes.take(2)
        vm.open()
        vm.tab(chain = true)
        vm.nameChain(exit.name)
        assertTrue("a node's name is taken", vm.sheet.nameTaken)
        vm.nameChain(" 經日本 ")
        vm.hop(entry.id)
        assertFalse("one hop is no chain", vm.sheet.chainReady)
        vm.hop(exit.id)
        vm.add()
        assertEquals(listOf(listOf(entry.name, exit.name)), honk.chains)
        assertEquals(listOf("經日本"), vm.uiState.value.nodes.map { it.name })
        assertEquals(listOf(entry.name, exit.name), vm.uiState.value.nodes.single().hops)
    }

    @Test
    fun aMissingHopLeavesTheChainOpenWithoutSendingAShorterChain() = runTest {
        val honk = honk()
        val vm = model(honk)
        val (entry, missing, exit, alternate) = vm.uiState.value.hopNodes.take(4)
        vm.open()
        vm.tab(chain = true)
        vm.nameChain("Chain")
        listOf(entry, missing, exit).forEach { vm.hop(it.id) }

        val path = "/api/v1/nodes"
        val page = Json.parseToJsonElement(honk.sample.call("GET", path, null).body).jsonObject
        val remaining = page.getValue("nodes").jsonArray.filterNot { it.jsonObject.getValue("id").jsonPrimitive.content == missing.id }
        honk.sample.on("GET", path, 200, JsonObject(page + ("nodes" to JsonArray(remaining))).toString())
        vm.load()
        vm.add()

        assertTrue(honk.chains.isEmpty())
        assertEquals(listOf(entry.id, exit.id), vm.sheet.hops)
        assertFalse(vm.sheet.adding)
        vm.hop(alternate.id)
        vm.add()
        assertEquals(listOf(listOf(entry.name, exit.name, alternate.name)), honk.chains)
    }

    @Test
    fun aRefusedDeleteKeepsTheNodeWithTheBannerAndRetries() = runTest {
        val honk = honk()
        val vm = model(honk)
        vm.open()
        vm.edit(TOKYO)
        vm.add()
        val id = vm.uiState.value.nodes.single().id
        honk.deleteStatus = 500
        vm.confirmDelete(id)
        assertEquals(RvNodeDeleteFailed(id, "東京 03", ErrorCode.Internal), vm.uiState.value.deleteFailed)
        assertEquals(1, vm.uiState.value.nodes.size)
        honk.deleteStatus = null
        vm.confirmDelete(id)
        assertNull(vm.uiState.value.deleteFailed)
        assertTrue(vm.uiState.value.nodes.isEmpty())
    }

    @Test
    fun linesKeepTheirNumberAndAreTrimmed() {
        assertEquals(listOf(AddNodeLine(1, "a"), AddNodeLine(3, "ss://b")), addNodeLines(" a \n\n ss://b \n "))
        val text = (1..250).joinToString("\n\n") { "ss://h$it" }
        assertEquals(ADD_NODE_LINES, addNodeLines(text).size)
        assertEquals(50, addNodeUnread(text))
        assertEquals(0, addNodeUnread("ss://a\n\n\n"))
    }

    @Test
    fun everyCodeHonksPreviewGivesHasAReason() {
        val codes = listOf(
            "config-parse",
            "unknown-protocol",
            "invalid-config-value",
            "removed-vless-mode",
            "unsupported-vless-parameter",
            "duplicate-vless-parameter",
            "unsupported-wireguard-peers",
        )
        assertEquals(codes.size, codes.mapNotNull(::previewReason).toSet().size)
        assertNull(previewReason("unsupported_scheme"))
    }

    @Test
    fun aNamedLinkUsesItsFragmentOrHost() {
        assertEquals("東京 03", AddNodeLine(1, TOKYO).name)
        assertEquals("203.0.113.40", AddNodeLine(1, "trojan://pass@203.0.113.40:443?sni=a.example").name)
        assertEquals("203.0.113.40", AddNodeLine(1, "trojan://pass@203.0.113.40:443#%20").name)
        assertEquals("edge.example", AddNodeLine(1, "socks5://edge.example").name)
        assertEquals("A", AddNodeLine(1, "trojan://a@one.example#A->trojan://secret@two.example").name)
        assertNull(AddNodeLine(1, "ssr://encodedCredentials").name)
        assertEquals("x".repeat(64), AddNodeLine(1, "ss://a@h:1#" + "x".repeat(80)).name)
    }

    @Test
    fun encodedCredentialsNeverBecomeThePreviewOrStoredNodeName() = runTest {
        val honk = honk()
        honk.add("node-1", TOKYO)
        val vm = model(honk, io = StandardTestDispatcher(testScheduler))
        val payload = """{"id":"00000000-0000-4000-8000-000000000001","add":"edge.example","port":443}"""
        val vmess = "vmess://" + Base64.getEncoder().encodeToString(payload.toByteArray())
        vm.open()
        vm.edit(vmess)
        assertFalse(vm.sheet.check.addable)
        vm.add()
        advanceUntilIdle()
        assertEquals(RvAddNodeCheck.One("node-2"), vm.sheet.check)
        vm.edit("$vmess\n$vmess\n${SINGAPORE.substringBefore('#')}#node-2")
        assertEquals(RvAddNodeCheck.Many(2, RvSkipped(duplicate = listOf(2))), vm.sheet.check)
        vm.add()
        advanceUntilIdle()
        assertEquals(1, honk.links.count { it == vmess })
        assertEquals(listOf("node-1", "node-3", "node-2"), vm.uiState.value.nodes.map { it.name })
    }

    @Test
    fun linesPastTheCapAreCountedAsNotRead() = runTest {
        val vm = model()
        vm.open()
        vm.edit((List(ADD_NODE_LINES) { "not a link" } + TOKYO + SINGAPORE).joinToString("\n"))
        // Every line read is no link, and the two links past the cap are never sent.
        assertEquals(RvAddNodeCheck.Refused(RvSkipped(notLink = (1..ADD_NODE_LINES).toList(), unread = 2)), vm.sheet.check)
        vm.edit((listOf(TOKYO, SINGAPORE) + List(ADD_NODE_LINES) { "not a link" }).joinToString("\n"))
        assertEquals(RvAddNodeCheck.Many(2, RvSkipped(notLink = (3..ADD_NODE_LINES).toList(), unread = 2)), vm.sheet.check)
    }

    @Test
    fun aSharedBatchAddsOnlyTheFirstTwoHundredAndReportsUnreadLinks() = runTest {
        val honk = honk()
        val vm = model(honk)
        val links = (1..201).map { "${TOKYO.substringBefore('#')}#node-$it" }
        val incoming = classifyIncoming(links.joinToString("\n", prefix = "Shared nodes:\n")) as IncomingImport.Nodes
        vm.open(incoming.text)
        assertEquals(RvAddNodeCheck.Many(200, RvSkipped(unread = 1)), vm.sheet.check)
        vm.add()
        // The sheet closes, so the banner is what says the line past the cap was never read.
        val state = vm.uiState.value
        assertNull(state.sheet)
        assertEquals(links.take(200), honk.links)
        assertEquals(200, state.added?.count)
        assertEquals(RvSkipped(unread = 1), state.added?.skipped)
    }

    @Test
    fun anAddsLateResultLeavesASheetOpenedSince() = runTest {
        val vm = model(io = StandardTestDispatcher(testScheduler))
        runCurrent()
        vm.open()
        vm.edit(TOKYO)
        vm.add()
        assertTrue(vm.sheet.adding)
        vm.edit("typed while adding")
        assertEquals(TOKYO, vm.sheet.text)
        vm.close()
        vm.open()
        vm.edit(SINGAPORE)
        runCurrent()
        // The first add's nodes are in and its banner shows, but the new sheet stays as the user left it.
        val state = vm.uiState.value
        assertEquals(SINGAPORE, state.sheet?.text)
        assertFalse(state.sheet!!.adding)
        assertEquals(RvAddNodeCheck.One("新加坡 05"), state.sheet.check)
        assertEquals(1, state.added?.count)
        assertEquals(listOf("東京 03"), state.nodes.map { it.name })
    }

    @Test
    fun anAddsLateFailureLeavesASheetOpenedSince() = runTest {
        val honk = honk()
        val vm = model(honk, io = StandardTestDispatcher(testScheduler))
        runCurrent()
        vm.open()
        vm.edit(TOKYO)
        vm.add()
        vm.close()
        vm.open()
        honk.addStatus = 500
        runCurrent()
        assertEquals(RvAddNodeSheet(), vm.sheet.copy(groups = emptyList()))
        assertNull(vm.uiState.value.added)
    }

    @Test
    fun linkPreviewCarriesSkippedFieldName() {
        val preview = HonkNodeLinkPreview(
            importable = emptyList(),
            skipped = listOf(HonkSkippedLink(line = 2, code = "invalid-config-value", field = "nodes.tls")),
            importableCount = 0,
            skippedCount = 1,
            warningsTruncated = false,
        )
        val mapped = rvLinkPreview(preview)
        assertEquals(2, mapped.line)
        assertEquals("invalid-config-value", mapped.code)
        assertEquals("nodes.tls", mapped.field)
    }

    @Test
    fun inlineNodesExcludeBuiltinsAndOtherSources() {
        fun node(id: String, provider: String?) = Node(id, id, "vless", subscriptionTag = null, providerId = provider, groupIds = emptyList(), health = emptyList())
        val nodes = listOf(node("a", null), node("b", "inline"), node("c", "s1"), node("d", "f1"))
        assertEquals(listOf("b"), inlineNodes(nodes).map { it.id })
    }

    private companion object {
        const val TOKYO = "vless://b831381d-6324-4d53-ad4f-8cda48b30811@203.0.113.24:443?security=reality&type=tcp#%E6%9D%B1%E4%BA%AC%2003"
        const val SINGAPORE = "trojan://sample-pass@203.0.113.40:443?sni=sg.example.net#%E6%96%B0%E5%8A%A0%E5%9D%A1%2005"
        val REGIONS = mapOf("東京" to "JP", "新加坡" to "SG")
    }
}
