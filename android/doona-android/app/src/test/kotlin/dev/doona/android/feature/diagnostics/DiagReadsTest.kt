package dev.doona.android.feature.diagnostics

import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.Status
import dev.doona.android.engine.fake.FakeInstalledApps
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.localnetwork.LocalNetworkAccess
import dev.doona.android.feature.localnetwork.LocalNetworkPrompt
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.settings.RvLogLevel
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeEvent
import dev.doona.android.honk.NativeResponse
import dev.doona.android.honk.NativeStream
import dev.doona.android.honk.NativeStreamItem
import dev.doona.android.report.ExitCause
import dev.doona.android.report.VpnDeath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DiagReadsTest {
    /** DNS 統計 follows honk's cursor from the newest page and stops at its bound, keeping honk's count of what it retains. */
    @Test
    fun theStatisticsReadAtMostTheirPagesOfTheLog() {
        val api = FakeHonk().apply {
            on("GET", "/api/v1/dns/log?limit=200", 200, page("c1", "a.example."))
            on("GET", "/api/v1/dns/log?limit=200&cursor=c1", 200, page("c2", "b.example."))
            on("GET", "/api/v1/dns/log?limit=200&cursor=c2", 200, page(null, "c.example."))
        }
        val two = api.dnsLogPages(2)
        assertEquals(listOf("a.example.", "b.example."), two.records.map { it.name })
        assertEquals(RETAINED, two.retained)
        assertEquals(listOf("a.example.", "b.example.", "c.example."), api.dnsLogPages(5).records.map { it.name })
        assertEquals(5, api.calls.size)
    }

    @Test
    fun refreshingTheLogKeepsTheOldestLoadedRecordWhenPagesShift() {
        val path = "/api/v1/dns/log?limit=200"
        val api = FakeHonk().apply {
            on("GET", path, 200, page("c1", "a.example."))
            on("GET", "$path&cursor=c1", 200, page("c2", "b.example."))
        }
        val loaded = listOf(api.dnsLog(), api.dnsLog("c1"))
        api.on("GET", path, 200, page("c3", "new.example."))
        api.on("GET", "$path&cursor=c3", 200, page("c1", "a.example."))
        val refreshed = api.refreshDnsLog(loaded)
        assertEquals(listOf("new.example.", "a.example.", "b.example."), refreshed.flatMap { p -> p.records.map { it.name } })
        assertEquals("c2", refreshed.last().next)
    }

    /** 流量記錄 follows honk's cursor to the last page; a trace step lists the fields of its `data`, and a null time is none. */
    @Test
    fun theFlowsReadEveryPageAndListTheirStepsData() {
        val api = FakeHonk().apply {
            on("GET", FLOWS, 200, flows("c1", "f1"))
            on("GET", "$FLOWS&cursor=c1", 200, flows(null, "f2"))
        }
        val flows = api.flows().flows
        assertEquals(listOf("f1", "f2"), flows.map { it.id })
        val step = flows.first().steps.single()
        assertEquals(listOf(RvLabel.Text("outbound") to RvLabel.Text("proxy")), step.facts.map { it.label to it.value })
        assertEquals(null, step.atEpochMs)
        assertEquals(100L, step.elapsedUs)
    }

    /** A flow's chain holds node ids, shown by name; honk's `fallback: outbound` is the fallback, not text to show. */
    @Test
    fun aFlowNamesItsNodeAndItsFallbackRule() {
        val flow = """{"id":"f","network":"tcp","state":"active","outbound":"proxy","chain":["proxy","n-1"],"rule_expression":"fallback: proxy"}"""
        val node = """{"id":"n-1","name":"Tokyo 01","protocol":"trojan","subscription_tag":null,"group_ids":[],"health":[]}"""
        val api = FakeHonk().apply {
            on("GET", "/api/v1/flows/a", 200, flow)
            on("GET", "/api/v1/nodes", 200, """{"nodes":[$node],"next_cursor":null}""")
        }
        val read = api.flow("a", FakeInstalledApps())
        assertEquals("Tokyo 01" to true, read.out?.node to read.rest)
    }

    /** `flow.gap` says why in words; neighbours for one reason are one row, the newest, with how many it stands for. */
    @Test
    fun lostFlowRecordsAreWordedAndCollapsed() {
        fun gap(reason: String, dropped: Int) =
            rvEvent(NativeEvent("c", "flow.gap", """{"observed_at":"$AT_TEXT","resource_id":null,"reason":"$reason","dropped_records":"$dropped"}"""))!!
        val shown = rvCollapsed(listOf(gap("evicted", 128), gap("evicted", 126), gap("buffer_overflow", 120), gap("evicted", 100)))
        assertEquals(listOf(2, 1, 1), shown.map { it.repeats })
        assertEquals(RvLabel.Format(R.string.rv_diag_event_flow_gap_evicted, listOf("128")), shown.first().summary)
        assertEquals(RvLabel.Format(R.string.rv_diag_event_flow_gap_summary, listOf("other", "1")), gap("other", 1).summary)
    }

    /** An empty DNS log says whether honk records queries at all. */
    @Test
    fun anEmptyLogSaysWhenHonkRecordsNothing() {
        val api = FakeHonk().apply {
            on("GET", "/api/v1/dns/log?limit=200", 200, """{"observed_at":"$AT_TEXT","total":0,"next_cursor":null,"records":[]}""")
            on("GET", "/api/v1/runtime/settings", 200, """{"recording":{"dns_log":{"mode":"off","active":false}}}""")
        }
        assertEquals(true, api.dnsLogHead().unrecorded)
        api.on("GET", "/api/v1/runtime/settings", 200, """{"recording":{"dns_log":{"mode":"auto","active":true}}}""")
        assertEquals(false, api.dnsLogHead().unrecorded)
        api.on("GET", "/api/v1/dns/log?limit=200", 404, """{"error":{"code":"capability_not_supported","message":"DNS recording is disabled"}}""")
        assertEquals(true, api.dnsLogHead().unrecorded)
    }

    /** A flow's page names the app that owns its uid (`input.uid`); an owner no one app has keeps the process honk saw. */
    @Test
    fun aFlowIsItsOwnersApp() {
        fun flow(uid: Long?) = """{"id":"f","network":"tcp","state":"active","pname":"chrome_child","input":{"uid":$uid}}"""
        val api = FakeHonk().apply {
            on("GET", "/api/v1/flows/a", 200, flow(10_042))
            on("GET", "/api/v1/flows/b", 200, flow(1_000))
        }
        val apps = FakeInstalledApps()
        assertEquals("Chrome" to "com.android.chrome", api.flow("a", apps).let { it.app to it.packageName })
        assertEquals("chrome_child", api.flow("b", apps).app)
    }

    /** 總覽 reads the datapath summary of honk's `GET /runtime` example, and its configuration's number from 版本紀錄. */
    @Test
    fun theOverviewReadsTheDatapathSummary() {
        val api = FakeHonk().apply {
            on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-example"))
            on("GET", "/api/v1/version", 200, HonkFixtures.body("version/build"))
            on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))
            on("GET", "/api/v1/x-honk/config/revisions", 200, HonkFixtures.body("revisions/list"))
        }
        val overview = api.overview()
        assertEquals(listOf(RvLabel.Text("ebpf"), RvLabel.Text("active")), listOf(overview.datapathKind, overview.datapathState))
        assertEquals(3L, overview.configRevision)
        assertEquals(listOf<Long?>(null, null, null), listOf(overview.preAcceptCapacityDrops, overview.postAcceptBudgetAborts, overview.tunWritePressureDrops))
    }

    /** 總覽 decodes `GET /api/v1/datapath` `x-honk.tcp_admission` and `tun_write_pressure_drops` as decimal `UInt64` strings. */
    @Test
    fun theOverviewDecodesDatapathAdmissionAndTunPressureDrops() {
        val api = FakeHonk().apply {
            on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-example"))
            on("GET", "/api/v1/version", 200, HonkFixtures.body("version/build"))
            on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))
            on("GET", "/api/v1/x-honk/config/revisions", 200, HonkFixtures.body("revisions/list"))
            on("GET", "/api/v1/datapath", 200, HonkFixtures.body("datapath/userspace"))
        }
        val overview = api.overview()
        assertEquals(12L, overview.preAcceptCapacityDrops)
        assertEquals(0L, overview.postAcceptBudgetAborts)
        assertEquals(7L, overview.tunWritePressureDrops)

        api.on(
            "GET",
            "/api/v1/datapath",
            200,
            """{"observed_at":"$AT_TEXT","kind":"userspace","state":"active","visibility":"full","errors":[],"x-honk":{"tun_write_pressure_drops":"18446744073709551615"}}""",
        )
        assertEquals(Long.MAX_VALUE, api.overview().tunWritePressureDrops)
    }

    /** An older page honk cannot give now can be asked for again; only a cursor honk dropped (410) means starting over. */
    @Test
    fun anExpiredCursorIsNotFoundAndAnyOtherFailureIsBusy() {
        val expired = """{"error":{"code":"snapshot_expired","message":"m"}}"""
        val api = FakeHonk().apply {
            on("GET", "/api/v1/dns/log?limit=200&cursor=c1", 410, expired)
            on("GET", "/api/v1/dns/log?limit=200&cursor=c2", 503, """{"error":{"code":"unavailable","message":"m"}}""")
        }
        assertEquals(ErrorCode.NotFound, runCatching { api.dnsLog("c1") }.exceptionOrNull()?.errorCode())
        assertEquals(ErrorCode.Busy, runCatching { api.dnsLog("c2") }.exceptionOrNull()?.errorCode())
    }

    /**
     * A diagnostic page read again: a passing failure keeps what it showed, with the code for its note; NotFound (expired
     * included) leaves the failure page, as does any failure before a first answer.
     */
    @Test
    fun aPassingFailureKeepsWhatThePageShowedAndNotFoundOrNothingReadDoesNot() {
        fun failed(code: ErrorCode) = Result.failure<String>(EngineException(code))
        val shown = diagAnswer(null, Result.success("records"))
        assertEquals(Result.success("records") to null, shown)
        val busy = diagAnswer(shown, failed(ErrorCode.Busy))
        assertEquals(Result.success("records") to ErrorCode.Busy, busy)
        assertEquals(Result.success("records") to ErrorCode.ReadFailed, diagAnswer(busy, failed(ErrorCode.ReadFailed)))
        assertEquals(Result.success("records") to ErrorCode.Internal, diagAnswer(shown, failed(ErrorCode.Internal)))
        val gone = diagAnswer(busy, failed(ErrorCode.NotFound))
        assertEquals(ErrorCode.NotFound to null, gone.first.exceptionOrNull()?.errorCode() to gone.second)
        val nothing = diagAnswer(diagAnswer(null, failed(ErrorCode.Busy)), failed(ErrorCode.Busy))
        assertEquals(ErrorCode.Busy to null, nothing.first.exceptionOrNull()?.errorCode() to nothing.second)
    }

    /** 日誌檢視 takes honk's `log` events and 事件 every kind but 運作狀態更新, in honk's shapes, named by what honk reads, not by ids; the gap is a row of each. */
    @Test
    fun theStreamsEventsAreRecordsAndEvents() {
        fun event(name: String, data: String) = NativeEvent("c", name, """{"instance_id":"i","observed_at":"$AT_TEXT",$data}""")
        val log = NativeEvent("c", "log", """{"ts":"$AT_TEXT","level":"warn","target":"honk_core::dns","message":"m","fields":{"n":1}}""")
        val record = rvLogRecord(log)!!
        assertEquals(listOf(AT, RvLevel.Warn, "honk_core::dns", "m", """{"n":1}"""), listOf(record.atEpochMs, record.level, record.target, record.message, record.fields.toString()))
        assertEquals(null, rvLogRecord(event("stream.ready", """"x":0""")))
        assertEquals(true, rvLogRecord(null)?.gap)
        val lookup = object : EventLookup {
            override fun operationKind(id: String) = "provider_refresh".takeIf { id == "op1" }

            override fun activeRevision() = 12L

            override fun flowTarget(id: String) = "github.com:443".takeIf { id == "f1" }
        }
        val flow = rvEvent(event("flow.updated", """"resource_id":"f1","revision":6"""), lookup)!!
        assertEquals(Triple(RvLabel.Res(R.string.rv_diag_event_flow_updated), RvLabel.Text("github.com:443"), AT), Triple(flow.kind, flow.summary, flow.atEpochMs))
        val refresh = rvEvent(event("operation.updated", """"resource_id":"op1","status":"succeeded""""), lookup)!!
        assertEquals(RvLabel.Res(R.string.rv_diag_event_operation_succeeded) to RvLabel.Res(R.string.rv_diag_operation_provider_refresh), refresh.kind to refresh.summary)
        assertEquals(RvLabel.Res(R.string.rv_diag_operation), rvEvent(event("operation.updated", """"resource_id":"gone","status":"failed""""), lookup)?.summary)
        val generation = rvEvent(event("generation.changed", """"previous_generation_id":"i:11","generation_id":"i:12""""), lookup)?.summary
        assertEquals(RvLabel.Format(R.string.rv_diag_event_revision, listOf("12")), generation)
        assertEquals(RvLabel.Text(RV_NO_VALUE), rvEvent(event("flow.updated", """"resource_id":"f2","revision":1"""), lookup)?.summary)
        assertEquals(null, rvEvent(event("runtime.updated", """"href":"/api/v1/runtime"""")))
        assertEquals(RvLabel.Res(R.string.rv_diag_events_lost_from_the_disconnection), rvEvent(null)?.summary)
        assertEquals(RvLabel.Res(R.string.rv_diag_event_engine_connected), rvEvent(event("stream.ready", """"x":0"""))?.summary)
        assertEquals("/api/v1/logs?level=debug", logsPath(RvLevel.Debug))
    }

    @Test(timeout = 5_000)
    fun aStreamResumesAndPromptsOnlyForLocalPermissionDenial() = runTest {
        val active = CopyOnWriteArrayList<String?>()
        val passive = CopyOnWriteArrayList<String?>()
        val passiveOpened = CountDownLatch(1)
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse = error("unary")

            override fun stream(path: String, lastEventId: String?): NativeStream {
                if (path == PASSIVE_EVENTS_PATH) {
                    passive += lastEventId
                    passiveOpened.countDown()
                    return blockingStream()
                }
                assertEquals(ACTIVE_EVENTS_PATH, path)
                active += lastEventId
                val n = active.size
                val sockets = if (n == 1) {
                    listOf(socketError("s1", "8.8.8.8", "permission_denied"), socketError("s2", "192.168.1.2", "network_unreachable"))
                } else {
                    listOf(socketError("s3", "fd00::1", "permission_denied"))
                }
                return blockingStream(listOf(streamEvent(lastEventId ?: "r$n", "stream.ready")) + sockets + streamEvent("e$n", "flow.updated"))
            }
        }
        val death = VpnDeath(1, ExitCause.ForceStopped)
        val tunnel = MutableStateFlow<Status>(Status.Running(0))
        val access = LocalNetworkAccess { false }
        val stream = DiagStreams(api, backgroundScope, MutableStateFlow(RvLogLevel.Info), tunnel, access, flowOf(death)).events
        stream.shown()
        stream.uiState.first { it.items.size == 3 }
        assertEquals(null, access.prompt.value)
        stream.hidden()
        testScheduler.runCurrent()
        assertTrue(passiveOpened.await(2, TimeUnit.SECONDS))
        stream.shown()
        val items = stream.uiState.first { it.items.size == 4 }.items
        assertEquals(LocalNetworkPrompt.Ask, access.prompt.value)
        tunnel.value = Status.Stopped
        access.prompt.first { it == null }
        stream.hidden()
        assertEquals(listOf(null, "e1"), active)
        assertEquals(listOf<String?>(null), passive)
        val flow = RvLabel.Res(R.string.rv_diag_event_flow_updated)
        val drop = RvLabel.Res(R.string.vpn_failed_title)
        assertEquals(listOf(flow, flow, RvLabel.Res(R.string.rv_diag_event_stream_ready), drop), items.map { it.kind })
        assertEquals(RvLabel.Res(R.string.vpn_drop_force_stopped) to 1L, items.last().let { it.summary to it.atEpochMs })
    }

    @Test(timeout = 5_000)
    fun backgroundTunnelOnPreGrantAndroid17OpensPassiveSocketErrorStreamOnly() = runTest {
        val opened = CopyOnWriteArrayList<String>()
        val unary = CopyOnWriteArrayList<String>()
        val streamOpened = CountDownLatch(1)
        val streamClosed = CountDownLatch(1)
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
                unary += path
                return NativeResponse(200, "{}")
            }

            override fun stream(path: String, lastEventId: String?): NativeStream {
                opened += path
                streamOpened.countDown()
                return blockingStream(onClose = streamClosed::countDown)
            }
        }
        val tunnel = MutableStateFlow<Status>(Status.Running(0))
        val ungranted = LocalNetworkAccess { false }
        DiagStreams(api, backgroundScope, MutableStateFlow(RvLogLevel.Info), tunnel, ungranted, flowOf(null))
        testScheduler.runCurrent()
        assertTrue(streamOpened.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(PASSIVE_EVENTS_PATH), opened)
        assertTrue(unary.none { it.startsWith("/api/v1/flows") })

        ungranted.answered(true)
        testScheduler.runCurrent()
        assertTrue(streamClosed.await(2, TimeUnit.SECONDS))

        val grantedOpened = CopyOnWriteArrayList<String>()
        val grantedApi = object : NativeApi by api {
            override fun stream(path: String, lastEventId: String?): NativeStream {
                grantedOpened += path
                return api.stream(path, lastEventId)
            }
        }
        DiagStreams(grantedApi, backgroundScope, MutableStateFlow(RvLogLevel.Info), tunnel, LocalNetworkAccess { true }, flowOf(null))
        advanceUntilIdle()
        assertTrue(grantedOpened.isEmpty())
    }

    private fun blockingStream(items: List<NativeStreamItem> = emptyList(), onClose: () -> Unit = {}): NativeStream {
        val queue = ArrayDeque(items)
        val closed = CountDownLatch(1)
        return object : NativeStream {
            override fun next(): NativeStreamItem? = queue.removeFirstOrNull() ?: run {
                closed.await()
                null
            }

            override fun close() {
                closed.countDown()
                onClose()
            }
        }
    }

    private fun streamEvent(id: String, name: String) = NativeEvent(id, name, """{"instance_id":"i","observed_at":"$AT_TEXT","resource_id":"f1","revision":1}""")

    private fun socketError(id: String, ip: String, error: String) =
        NativeEvent(id, "x-honk.socket_error", """{"instance_id":"i","observed_at":"$AT_TEXT","dialed_ip":"$ip","os_error":"$error"}""")

    private fun flows(next: String?, id: String): String {
        val step = """{"seq":1,"stage":"route","observed_at":null,"elapsed_us":100,"generation_id":"g","evidence":"observed","data":{"outbound":"proxy"}}"""
        val flow = """{"id":"$id","network":"tcp","state":"active","trace":{"status":"complete","steps":[$step]}}"""
        return """{"coverage":{},"flows":[$flow],"next_cursor":${next?.let { "\"$it\"" } ?: "null"}}"""
    }

    private fun page(next: String?, name: String): String {
        val record = """{"id":"$name","observed_at":"2026-08-15T09:59:59Z","question":{"name":"$name","type":"A"},"status":"NOERROR",""" +
            """"cached":false,"route":{"source":"dns.routing","rule":null},"elapsed_ms":38,"answers":[]}"""
        return """{"observed_at":"2026-08-15T10:00:00Z","total":$RETAINED,"next_cursor":${next?.let { "\"$it\"" } ?: "null"},"records":[$record]}"""
    }

    private companion object {
        const val RETAINED = 600
        const val FLOWS = "/api/v1/flows?limit=1000&detail=full"
        const val AT_TEXT = "2026-08-15T10:00:00.000Z"
        const val AT = 1_786_788_000_000L
    }
}
