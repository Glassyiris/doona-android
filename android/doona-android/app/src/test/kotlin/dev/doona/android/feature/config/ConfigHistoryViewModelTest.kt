package dev.doona.android.feature.config

import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.fake.RvSampleConfig
import dev.doona.android.honk.PolicyHonkFixtures
import dev.doona.android.honk.revisionNameAccepted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 版本紀錄, a revision's page and 設定檔 over honk's configuration db and accepted files. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConfigHistoryViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val honk = PolicyHonkFixtures.configTree()

    @Test
    fun theHistoryIsHonksRevisionsNewestFirstWithTheirOrigins() {
        val vm = ConfigHistoryViewModel(honk, now = { RvSampleConfig.NOW }, reads = Dispatchers.Unconfined)
        vm.retry()
        val history = checkNotNull(vm.uiState.value.value)
        assertEquals(RvSampleConfig.HEAD.toLong(), history.headRev)
        assertEquals((RvSampleConfig.HEAD.toLong() downTo 1).toList(), history.revisions.map { it.rev })
        assertEquals(RvSampleConfig.appliedTimes, history.revisions.map { it.appliedAtEpochMs })
        assertEquals(RvRevisionOrigin.Restore, history.revisions[1].origin)
        assertEquals(RvRevisionOrigin.Import, history.revisions.last().origin)
    }

    @Test
    fun anExportHandsHonksInlinedFilesToThePicker() {
        val vm = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined)
        vm.export()
        assertEquals(honk.call("GET", "/api/v1/x-honk/config/export", null, emptyMap()).body, vm.exported.value)
        assertNull(vm.exportNotice.value.value)
        val out = java.io.ByteArrayOutputStream()
        vm.exportHandled { out }
        assertEquals(honk.call("GET", "/api/v1/x-honk/config/export", null, emptyMap()).body, out.toString("UTF-8"))
        assertNull(vm.exported.value)
        assertEquals(RvExportNotice(false, emptyList()), vm.exportNotice.value.value)
        vm.export()
        vm.exportHandled(null)
        assertEquals(ConfigRead<RvExportNotice>(), vm.exportNotice.value)
    }

    @Test
    fun aProviderThatFailsOnCloseDoesNotCompleteTheExport() {
        val vm = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined)
        vm.retry()
        vm.export()
        vm.exportHandled {
            object : java.io.ByteArrayOutputStream() {
                override fun close() = throw java.io.IOException()
            }
        }
        assertEquals(ErrorCode.WriteFailed, vm.exportNotice.value.failure)
        assertNull(vm.uiState.value.failure)
        assertEquals(RvSampleConfig.HEAD.toLong(), vm.uiState.value.value?.headRev)
        assertNull(vm.exported.value)
    }

    @Test
    fun aRevisionWithoutSourceTextCanStillBeRestored() = runTest {
        val path = "/api/v1/x-honk/config/revisions"
        val rows = honk.call("GET", path, null).body.replace(Regex("""("(?:active|revision|parent)"\s*:\s*)(\d+)""")) { it.groupValues[1] + (2147483640L + it.groupValues[2].toLong()) }
        honk.on("GET", path, 200, rows)
        val history = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined).also { it.retry() }
        val selected = checkNotNull(history.uiState.value.value).revisions[1].rev
        honk.on("POST", "$path/2147483648/activate", 202, dev.doona.android.honk.HonkFixtures.body("config-replace/queued"))
        val vm = ConfigRevisionViewModel(honk, selected, reads = UnconfinedTestDispatcher(testScheduler))
        val view = checkNotNull(vm.uiState.value.value)
        assertEquals(RvRevisionOrigin.Restore, view.revision.origin)
        assertNull(view.files)
        assertEquals(2147483649L, view.headRev)
        vm.restore()
        advanceUntilIdle()
        assertTrue(vm.restored.value)
        assertEquals("$path/2147483648/activate", honk.calls.last { it.method == "POST" }.path)
    }

    @Test
    fun fileModeCanExportButTemporaryUnavailabilityIsAReadFailure() {
        val path = "/api/v1/x-honk/config/revisions"
        honk.on("GET", path, 404, """{"error":{"code":"capability_not_supported","message":"Configuration sources are unavailable","details":null},"request_id":"r1"}""")
        val vm = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined).also { it.retry() }
        val history = checkNotNull(vm.uiState.value.value)
        assertNull(history.headRev)
        assertTrue(history.revisions.isEmpty())
        vm.export()
        assertEquals(RvSampleConfig.exported, vm.exported.value)
        honk.on("GET", path, 503, dev.doona.android.honk.HonkFixtures.body("errors/temporarily-unavailable"))
        vm.retry()
        assertEquals(ErrorCode.Busy, vm.uiState.value.failure)
    }

    @Test
    fun aRevisionHonkNoLongerHoldsIsNotFound() {
        assertEquals(ErrorCode.NotFound, ConfigRevisionViewModel(honk, 42, reads = Dispatchers.Unconfined).uiState.value.failure)
    }

    @Test
    fun theOverviewListsHonksFilesUnderTheEntryAndSkipsNothing() {
        val vm = ConfigOverviewViewModel(honk, now = { RvSampleConfig.NOW }, reads = Dispatchers.Unconfined)
        vm.retry()
        val state = checkNotNull(vm.uiState.value.value)
        assertEquals(RvSampleConfig.HEAD.toLong(), state.rev)
        assertEquals(listOf("config.dae", "nodes.dae", "nodes/office.dae", "rules/cn.dae", "rules/lan.dae", "dns.dae"), state.files.map { it.path })
        assertEquals(listOf(null, "config.dae", "nodes.dae", "config.dae", "config.dae", "config.dae"), state.files.map { it.parent })
        assertTrue(state.canCreate)
        assertEquals(RvSampleConfig.appliedTimes.first(), state.appliedAtEpochMs)
        assertEquals(emptyList<RvSkipped>(), state.skipped)
    }

    @Test
    fun theOverviewKeepsOmissionsInTheirFilesAndIgnoresNormalizations() {
        val content = "dns {\n routing {\n request {\n# first\rsecond\nsub(x) -> reject\r\nunknown(x) -> reject\nsip(bad) -> reject\nsip(192.0.2.17/24) -> reject\n }\n }\n}"
        val sha256 = "3cdac8bdc59f08338c62c05ff02a41b3cd892bb3ab9eb6dda22cdcac9673f867"
        val source = """{"id":"source-1","kind":"main","path":"dns.dae","content":${kotlinx.serialization.json.JsonPrimitive(content)},"bytes":${content.length},"line_count":11,"content_sha256":"$sha256","loaded_at":"2026-11-22T08:24:00Z","writable":true}"""
        for (firstLine in listOf(5, null)) {
            val diagnostics = listOf("unsupported-dns-condition", "invalid-dns-rule", "invalid-dns-network", "dns-network-host-bits").mapIndexed { index, code ->
                val line = if (index == 0) firstLine else 5 + index
                val message = if (index == 3) "DNS network host bits are truncated to the network prefix" else "invalid or unsupported DNS condition; whole rule omitted"
                """{"level":"warning","source_id":"source-1","line":$line,"column":${line?.let { 1 }},"span":null,"code":"$code","message":"$message"}"""
            } + listOf(
                "invalid-node-entry" to "node entry could not be parsed; ignored",
                "unknown-statement" to "unknown scalar statement ignored",
                "legacy-config-warning" to "honk could not parse this filter; ignored",
                "legacy-config-warning" to "duration is unsupported by honk; using fallback 0s",
            ).map { (code, message) -> """{"level":"warning","source_id":"source-1","line":null,"span":null,"code":"$code","message":"$message"}""" }
            honk.on("GET", "/api/v1/config", 200, """{"generation_id":"generation-1","revision":"1","sources":[$source],"diagnostics":[${diagnostics.joinToString()}],"secrets_redacted":false}""")
            val vm = ConfigOverviewViewModel(honk, now = { RvSampleConfig.NOW }, reads = Dispatchers.Unconfined)
            vm.retry()
            val skipped = checkNotNull(vm.uiState.value.value).skipped
            assertEquals(listOf(firstLine, 6, 7, null, null, null), skipped.map { it.line })
            assertEquals(
                listOf(RvSkipReason.DnsCondition, RvSkipReason.InvalidDnsRule, RvSkipReason.InvalidDnsRule, RvSkipReason.InvalidEntry, RvSkipReason.UnknownStatement, RvSkipReason.GroupFilter),
                skipped.flatMap { it.reasons },
            )
            // A record honk places in a file keeps that file without a line; only a line opens it there.
            assertEquals(List(6) { "dns.dae" }, skipped.map { it.source })
            assertEquals(if (firstLine == null) "" else "sub(x) -> reject", skipped.first().text)
        }
    }

    @Test
    fun aRevisionShowsWhatRestoringItChangesAndIsNamedOnlyWithANameHonkTakes() = runTest {
        val vm = ConfigRevisionViewModel(honk, 8, reads = UnconfinedTestDispatcher(testScheduler))
        val view = checkNotNull(vm.uiState.value.value)
        assertTrue(view.canRename)
        val file = checkNotNull(view.files).single()
        assertEquals("config.dae", file.source)
        val changed = file.hunks.flatten().filter { it.kind != dev.doona.android.designsystem.rv.RvDiffKind.Same }
        assertEquals(listOf("    filter: name(keyword: 'JP')", "    filter: name(keyword: 'US')"), changed.map { it.text })
        honk.on("PATCH", "/api/v1/x-honk/config/revisions/8", 200, "{}")
        vm.rename("回家前")
        vm.rename(null)
        advanceUntilIdle()
        assertEquals(listOf("""{"name":"回家前"}""", """{"name":null}"""), honk.calls.filter { it.method == "PATCH" }.map { it.body })
        assertNull(vm.renameFailure.value)
        assertTrue(revisionNameAccepted("回".repeat(128)))
        assertTrue(!revisionNameAccepted("回".repeat(129)) && !revisionNameAccepted("a\u0085b") && !revisionNameAccepted(""))
    }

    @Test
    fun anArchiveHonkKeepsFromTheAppSaysSoAndExportsNothingElse() {
        val vm = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined)
        vm.export(ExportKind.Archive)
        assertEquals(RvSampleConfig.exported, vm.exported.value)
        vm.exportHandled(null)
        honk.on("GET", "/api/v1/x-honk/config/export?kind=archive", 403, """{"error":{"code":"permission_denied","message":"Permission denied."},"request_id":"r1"}""")
        vm.export(ExportKind.Archive)
        assertEquals(ErrorCode.SecretInContent, vm.exportNotice.value.failure)
        assertNull(vm.exported.value)
        assertEquals(listOf("/api/v1/x-honk/config/export?kind=archive", "/api/v1/x-honk/config/export?kind=archive"), honk.calls.filter { "export" in it.path }.map { it.path })
    }

    @Test
    fun aNewFileWaitsForHonksReloadAndAFileNoIncludeLoadsIsRefused() = runTest {
        val vm = ConfigOverviewViewModel(honk, reads = UnconfinedTestDispatcher(testScheduler))
        vm.retry()
        vm.createFile("rules/new.dae")
        advanceUntilIdle()
        assertEquals("""{"path":"rules/new.dae","content":""}""", honk.calls.single { it.method == "POST" && it.path == "/api/v1/config/sources" }.body)
        assertTrue(honk.calls.any { it.path == "/api/v1/operations/op-config-01" })
        assertNull(vm.writeFailure.value)
        honk.on("POST", "/api/v1/config/sources", 422, """{"error":{"code":"unsupported_value","message":"Source is not included.","details":null},"request_id":"r1"}""")
        vm.createFile("other/new.dae")
        advanceUntilIdle()
        assertEquals(ErrorCode.InvalidArgument, vm.writeFailure.value)
    }

    @Test
    fun anUnreadablePickedFileLeavesTheConfigurationUntouched() {
        val vm = ConfigOverviewViewModel(honk, reads = Dispatchers.Unconfined)
        vm.import(null)
        assertEquals(RvConfigImport.Failed(null), vm.imported.value)
        assertTrue(honk.calls.none { it.method != "GET" })
    }

    /**
     * A read again that fails for a passing reason (503) keeps the list read before, with the failure for the page's note;
     * one honk answers with NotFound leaves nothing, so the page is the failure page, as is any failure before a first read.
     */
    @Test
    fun aPassingReadFailureKeepsTheListAndNotFoundOrNothingReadLeavesTheFailurePage() {
        val path = "/api/v1/x-honk/config/revisions"
        val vm = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined).also { it.retry() }
        val read = checkNotNull(vm.uiState.value.value)
        honk.on("GET", path, 503, dev.doona.android.honk.HonkFixtures.body("errors/temporarily-unavailable"))
        vm.retry()
        assertEquals(ConfigRead(read, ErrorCode.Busy), vm.uiState.value)
        honk.on("GET", path, 404, NOT_FOUND)
        vm.retry()
        assertEquals(ConfigRead<RvHistory>(failure = ErrorCode.NotFound), vm.uiState.value)
        honk.on("GET", path, 503, dev.doona.android.honk.HonkFixtures.body("errors/temporarily-unavailable"))
        val fresh = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined).also { it.retry() }
        assertEquals(ConfigRead<RvHistory>(failure = ErrorCode.Busy), fresh.uiState.value)
    }

    /** 設定檔 and a revision's page read the same way: a passing failure keeps the page, NotFound takes it away. */
    @Test
    fun theOverviewAndARevisionKeepTheirPageOnlyOverAPassingFailure() {
        val config = "/api/v1/config"
        val overview = ConfigOverviewViewModel(honk, reads = Dispatchers.Unconfined).also { it.retry() }
        val revision = ConfigRevisionViewModel(honk, RvSampleConfig.HEAD.toLong(), reads = Dispatchers.Unconfined)
        val read = checkNotNull(overview.uiState.value.value)
        val view = checkNotNull(revision.uiState.value.value)
        honk.on("GET", config, 503, dev.doona.android.honk.HonkFixtures.body("errors/temporarily-unavailable"))
        honk.on("GET", "/api/v1/x-honk/config/revisions", 500, """{"error":{"code":"internal","message":"m","details":null},"request_id":"r1"}""")
        overview.retry()
        revision.retry()
        assertEquals(ConfigRead(read, ErrorCode.Busy), overview.uiState.value)
        assertEquals(ConfigRead(view, ErrorCode.Internal), revision.uiState.value)
        honk.on("GET", config, 404, NOT_FOUND)
        honk.on("GET", "/api/v1/x-honk/config/revisions", 404, NOT_FOUND)
        overview.retry()
        revision.retry()
        assertEquals(ConfigRead<RvConfigState>(failure = ErrorCode.NotFound), overview.uiState.value)
        assertEquals(ConfigRead<RvRevisionView>(failure = ErrorCode.NotFound), revision.uiState.value)
    }

    /**
     * A revision's 還原 that failed and its page's read that failed keep their own failure: the restore's for 還原失敗 and
     * its action, the read's for the note and 重試, so a read failing after 還原's 重試 is not 還原失敗.
     */
    @Test
    fun aFailedRestoreAndAFailedReadOfARevisionKeepTheirOwnFailure() {
        val path = "/api/v1/x-honk/config/revisions"
        val vm = ConfigRevisionViewModel(honk, 8, reads = Dispatchers.Unconfined)
        val view = checkNotNull(vm.uiState.value.value)
        honk.on("POST", "$path/8/activate", 503, dev.doona.android.honk.HonkFixtures.body("errors/temporarily-unavailable"))
        vm.restore()
        assertEquals(ErrorCode.Busy, vm.restoreFailure.value)
        assertEquals(ConfigRead(view), vm.uiState.value)
        vm.restoreSeen()
        honk.on("GET", path, 503, dev.doona.android.honk.HonkFixtures.body("errors/temporarily-unavailable"))
        vm.retry()
        assertNull(vm.restoreFailure.value)
        assertEquals(ConfigRead(view, ErrorCode.Busy), vm.uiState.value)
    }

    /** A rename honk took whose read again failed is the read's failure, over the page read before, not the rename's. */
    @Test
    fun aRenameThatLandedAndARereadThatFailedIsAReadFailure() {
        val path = "/api/v1/x-honk/config/revisions"
        val history = ConfigHistoryViewModel(honk, reads = Dispatchers.Unconfined).also { it.retry() }
        val revision = ConfigRevisionViewModel(honk, 8, reads = Dispatchers.Unconfined)
        val list = checkNotNull(history.uiState.value.value)
        val view = checkNotNull(revision.uiState.value.value)
        honk.on("PATCH", "$path/8", 200, "{}")
        honk.on("GET", path, 503, dev.doona.android.honk.HonkFixtures.body("errors/temporarily-unavailable"))
        history.rename(8, "回家前")
        revision.rename("回家前")
        assertNull(history.renameFailure.value)
        assertNull(revision.renameFailure.value)
        assertEquals(ConfigRead(list, ErrorCode.Busy), history.uiState.value)
        assertEquals(ConfigRead(view, ErrorCode.Busy), revision.uiState.value)
    }

    private companion object {
        const val NOT_FOUND = """{"error":{"code":"resource_not_found","message":"m","details":null},"request_id":"r1"}"""
    }
}
