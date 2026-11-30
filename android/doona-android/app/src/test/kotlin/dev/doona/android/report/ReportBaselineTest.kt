package dev.doona.android.report

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

@OptIn(ExperimentalCoroutinesApi::class)
class ReportBaselineTest : ExportFixture() {
    // The fixture is 25050034's output. Its core and settings came from doona-core; they are honk's now, read in
    // ReportExportTest, so the baseline holds for every other part.
    @Test
    fun `default ZIP entries match 25050034 without looking up IPs`() = runTest {
        val fake = fixtureEngine()
        val names = listOf("1795300140000.txt", "1795300150000.txt")
        crashDir.mkdirs()
        crashDir.resolve(names[0]).writeText(
            "source: core\natEpochMs: 1795300140000\nversion: 0.1.0 debug aarch64-android\nthread: doona-core\n" +
                "location: src/api.rs:42:7\nmessage: panic in doonacore::api\n\nbacktrace:\n0 libdoonacore.so 0x1f2e\n",
        )
        crashDir.resolve(names[1]).writeText(crashText("java.lang.IllegalStateException", null, true, app.crashVersion, 1_795_300_150_000))
        var addressReads = 0
        AppEvents.record(AppEventLevel.Info, "updateSubscription: ok after 1840 ms", 1_795_300_190_000)
        AppEvents.record(AppEventLevel.Warn, "init failed: IOException", 1_795_300_191_000)
        val reports = export(fake, ownAddresses = {
            addressReads++
            listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 84)))
        })
        val actual = entries(reports.build()!!.file)
        val files = listOf(ReportExport.REPORT_ENTRY) + names.map { ReportExport.CRASH_DIR + it }
        assertEquals(files.toSet(), actual.keys)
        for (name in files) {
            val original = requireNotNull(javaClass.getResource("/report/25050034/$name")).readText()
            val contents = actual.getValue(name)
            if (name == ReportExport.REPORT_ENTRY) {
                assertEquals(withoutCoreParts(Json.parseToJsonElement(original).jsonObject), withoutCoreParts(Json.parseToJsonElement(contents).jsonObject))
            } else {
                assertEquals(name, original, contents)
            }
        }
        assertEquals("default address lookups", 0, addressReads)
    }

    private fun withoutCoreParts(report: JsonObject) = JsonObject(report - "core" - "settings")
}
