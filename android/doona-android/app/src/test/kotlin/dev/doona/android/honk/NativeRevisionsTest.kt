package dev.doona.android.honk

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "zh-rTW")
class NativeRevisionsTest {

    private val honk = FakeHonk().apply {
        on("GET", "/api/v1/x-honk/config/revisions", 200, HonkFixtures.body("revisions/list"))
        on("POST", "/api/v1/x-honk/config/revisions/2/activate", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        on("GET", "/api/v1/config", 200, HonkFixtures.body("config/editable"))
    }

    @Test
    fun theOfferGoesFromTheActiveRevisionToTheNewestOlderOne() {
        assertEquals(RestoreOffer(head = 3, target = 2), NativeRevisions(honk).restoreOffer())
        honk.on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list").replace("\"active\": 3", "\"active\": 1"))
        assertNull(NativeRevisions(honk).restoreOffer())
    }

    @Test
    fun restoringActivatesTheOfferedTarget() = runTest {
        assertEquals(RestoreOutcome.Restored, NativeRevisions(honk).restore(RestoreOffer(head = 3, target = 2)))
        val post = honk.calls.single { it.method == "POST" }
        assertEquals("$REVISIONS/2/activate", post.path)
        assertEquals("{}", post.body)
        assertEquals("GET /api/v1/operations/op-config-01", honk.calls.last().let { "${it.method} ${it.path}" })
    }

    /** honk answering the activation of each revision in [answers] with its status. */
    private fun activations(vararg answers: Pair<Long, Int>) = FakeHonk().apply {
        on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
        for ((revision, status) in answers) {
            on("POST", "$REVISIONS/$revision/activate", status, if (status == 202) HonkFixtures.body("config-replace/queued") else ADMISSION_REFUSED)
        }
    }

    @Test
    fun aRefusedTargetMovesToTheNextOlderRevision() = runTest {
        val honk = activations(2L to 422, 1L to 202)
        assertEquals(RestoreOutcome.Restored, NativeRevisions(honk).restore(RestoreOffer(head = 3, target = 2)))
        assertEquals(listOf("$REVISIONS/2/activate", "$REVISIONS/1/activate"), honk.calls.filter { it.method == "POST" }.map { it.path })
    }

    @Test
    fun withEveryOlderRevisionRefusedNothingIsRestored() = runTest {
        val honk = activations(2L to 422, 1L to 422)
        assertEquals(RestoreOutcome.Refused, NativeRevisions(honk).restore(RestoreOffer(head = 3, target = 2)))
        assertEquals(2, honk.calls.count { it.method == "POST" })
    }

    @Test
    fun aHeadChangedAfterRefusalPreventsTheOlderFallback() = runTest {
        val answers = activations(2L to 422, 1L to 202)
        val changing = object : NativeApi by answers {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse =
                answers.call(method, path, body, headers).also {
                    if (method == "POST") answers.on("GET", REVISIONS, 200, HonkFixtures.body("revisions/list").replace("\"active\": 3", "\"active\": 4"))
                }
        }
        assertEquals(RestoreOutcome.Moved, NativeRevisions(changing).restore(RestoreOffer(3, 2)))
        assertEquals(listOf("$REVISIONS/2/activate"), answers.calls.filter { it.method == "POST" }.map { it.path })
    }

    @Test
    fun anOfferWhoseHeadMovedActivatesNothing() = runTest {
        assertEquals(RestoreOutcome.Moved, NativeRevisions(honk).restore(RestoreOffer(head = 2, target = 1)))
        assertTrue(honk.calls.none { it.method == "POST" })
    }

    @Test
    fun anActivationHonkRejectsIsRefused() = runTest {
        honk.on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-running").replace("\"running\"", "\"failed\""))
        val code = try {
            NativeRevisions(honk).activate(2)
            null
        } catch (error: EngineException) {
            error.code
        }
        assertEquals(ErrorCode.InvalidArgument, code)
    }

    @Test
    fun aFailedReloadNamesTheSourceAndLineInTheNotification() {
        honk.on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-reload-failed"))
        val failure = NativeRevisions(honk).lastFailure()
        assertEquals(ConfigFailure("config.dae", 1), failure)
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("目前設定無法使用", context.configUnusableTitle())
        assertEquals("config.dae 第 1 行有錯誤。", context.configUnusableText(failure))
        assertEquals("目前的設定有錯誤。", context.configUnusableText(ConfigFailure(null, 1)))
    }

    @Test
    fun beforeTheFirstReloadSourcesAreUsableAndThereIsNoFailure() {
        val runtime = nativeJson.parseToJsonElement(HonkFixtures.body("runtime/runtime-example")).jsonObject
        honk.on("GET", "/api/v1/runtime", 200, JsonObject(runtime + ("last_reload" to JsonNull)).toString())
        assertFalse(NativeRouting(honk).sourcesRejected())
        assertNull(NativeRevisions(honk).lastFailure())
    }

    @Test
    fun aSucceededReloadIsNoFailure() {
        honk.on("GET", "/api/v1/runtime", 200, HonkFixtures.body("runtime/runtime-example"))
        assertNull(NativeRevisions(honk).lastFailure())
    }

    @Test
    fun eachStartFailureKindGetsItsOwnTextWithoutHonksFreeText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun text(json: String) = context.startFailureText(json)
        assertEquals(
            "rules.dae 第 7 行有錯誤。",
            text(
                """{"kind":"config_invalid","revision":4,"summary":"/data/secret","diagnostics":[""" +
                    """{"code":"E1","category":"syntax","message":"bad","file":"rules.dae","line":7,"column":3,"hint":null},""" +
                    """{"code":"E2","category":"syntax","message":"bad","file":"other.dae","line":9,"column":1,"hint":null}]}""",
            ),
        )
        assertEquals("目前的設定有錯誤。", text("""{"kind":"config_invalid","revision":null,"summary":"x","diagnostics":[]}"""))
        assertEquals("設定檔使用了 honk 不支援的 tproxy_port。", text("""{"kind":"unsupported_feature","summary":"x","setting":"tproxy_port"}"""))
        assertEquals("設定檔使用了 honk 不支援的功能。", text("""{"kind":"unsupported_feature","summary":"x","setting":null}"""))
        assertEquals(
            "設定檔需要的記憶體超過 VPN 可用的上限。",
            text("""{"kind":"resource_budget","summary":"x","requested_bytes":50331648,"limit_bytes":33554432}"""),
        )
        assertEquals("honk 無法使用 TUN 裝置。請重新連線。", text("""{"kind":"tunnel_io","summary":"x","os_errno":5}"""))
        assertEquals("honk 發生內部錯誤。請重新連線。", text("""{"kind":"internal","summary":"x"}"""))
    }

    @Test
    fun anUnknownOrUnreadableStartFailureGetsTheGenericText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val generic = "目前的設定有錯誤。"
        listOf("""{"kind":"later_kind","summary":"x"}""", """{"summary":"x"}""", "[]", "not json", "").forEach {
            assertEquals(it, generic, context.startFailureText(it))
        }
    }

    private companion object {
        const val REVISIONS = "/api/v1/x-honk/config/revisions"
        const val ADMISSION_REFUSED = """{"error":{"code":"unsupported_value","message":"Revision failed embedded admission"}}"""
    }
}
