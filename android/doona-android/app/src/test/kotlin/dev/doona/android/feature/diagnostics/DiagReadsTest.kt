package dev.doona.android.feature.diagnostics

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.fake.FakeInstalledApps
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.honk.FakeHonk
import dev.doona.android.honk.HonkFixtures
import org.junit.Assert.assertEquals
import org.junit.Test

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

    /** 總覽 reads the datapath summary of honk's `GET /runtime` example. */
    @Test
    fun theOverviewReadsTheDatapathSummary() {
        val api = FakeHonk().apply {
            on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-example"))
            on("GET", "/api/v1/version", 200, HonkFixtures.body("version/build"))
            on("GET", "/api/v1/capabilities", 200, HonkFixtures.body("capabilities/available"))
        }
        val overview = api.overview()
        assertEquals(listOf(RvLabel.Text("ebpf"), RvLabel.Text("active")), listOf(overview.datapathKind, overview.datapathState))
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
    }
}
